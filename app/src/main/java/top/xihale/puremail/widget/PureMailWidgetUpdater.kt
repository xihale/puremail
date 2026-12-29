package top.xihale.puremail.widget

import android.app.LocaleManager
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.text.format.DateFormat
import android.util.Log
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.feature.mailboxes.mailboxDisplayName
import top.xihale.puremail.util.LocalizedDateFormatters
import top.xihale.puremail.util.runSuspendCatching
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

@Serializable
enum class WidgetLoadStatus {
    OK,
    LOAD_ERROR,
    SCOPE_UNAVAILABLE,
}

@Serializable
enum class WidgetScopeType {
    UNIFIED,
    MAILBOX,
}

@Serializable
data class WidgetScopeConfig(
    val scopeType: WidgetScopeType = WidgetScopeType.UNIFIED,
    val accountId: String? = null,
    val mailboxId: String? = null,
    val customTitle: String = "",
) {
    companion object {
        val Unified = WidgetScopeConfig(scopeType = WidgetScopeType.UNIFIED)
    }
}

@Serializable
data class WidgetThreadItem(
    val threadId: String,
    val mailboxId: String,
    val sender: String,
    val subject: String,
    val timestampLabel: String,
    val isUnread: Boolean,
)

@Serializable
data class PureMailWidgetSnapshot(
    val isLocked: Boolean = false,
    val hasAccounts: Boolean = false,
    val unreadCount: Int = 0,
    val threads: List<WidgetThreadItem> = emptyList(),
    val useDynamicColor: Boolean = false,
    val pureDark: Boolean = false,
    val isSyncing: Boolean = false,
    val syncStartedAtEpochMillis: Long = 0L,
    val loadStatus: WidgetLoadStatus = WidgetLoadStatus.OK,
    val offlineNoticeAtEpochMillis: Long = 0L,
    val localeTag: String = "",
    val scopeType: WidgetScopeType = WidgetScopeType.UNIFIED,
    val accountId: String? = null,
    val mailboxId: String? = null,
    val displayTitle: String = "",
    val accountSubtitle: String = "",
    val appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
    val isInboxScope: Boolean = true,
) {
    fun isEffectivelySyncing(nowEpochMillis: Long = System.currentTimeMillis()): Boolean {
        if (!isSyncing) return false
        if (syncStartedAtEpochMillis <= 0L) return false
        val elapsedMillis = nowEpochMillis - syncStartedAtEpochMillis
        return elapsedMillis in 0L..PureMailWidgetUpdater.SYNC_STATE_EXPIRY_MS
    }

    fun hasActiveOfflineNotice(nowEpochMillis: Long = System.currentTimeMillis()): Boolean {
        if (isLocked || loadStatus != WidgetLoadStatus.OK) return false
        if (offlineNoticeAtEpochMillis <= 0L) return false
        val elapsedMillis = nowEpochMillis - offlineNoticeAtEpochMillis
        return elapsedMillis in 0L..PureMailWidgetUpdater.OFFLINE_NOTICE_EXPIRY_MS
    }

    internal fun matchesScopeConfig(
        scopeConfig: WidgetScopeConfig,
        appWidgetId: Int,
    ): Boolean {
        if (this.appWidgetId != appWidgetId) return false
        if (this.scopeType != scopeConfig.scopeType) return false
        if (scopeConfig.scopeType == WidgetScopeType.MAILBOX && !isLocked && loadStatus != WidgetLoadStatus.SCOPE_UNAVAILABLE) {
            if (this.mailboxId != scopeConfig.mailboxId) return false
        }
        return true
    }
}

/**
 * Coordinates snapshot loading and Glance AppWidget state pushes so active widget sessions
 * refresh immediately after background syncs or manual refresh taps.
 */
object PureMailWidgetUpdater {
    private const val TAG = "PureMailWidgetUpdater"
    const val MAX_WIDGET_THREADS = 5
    const val SYNC_STATE_EXPIRY_MS = 90_000L
    const val OFFLINE_NOTICE_EXPIRY_MS = 60_000L
    private const val SETTINGS_LOAD_TIMEOUT_MS = 2_000L

    val KEY_SNAPSHOT_JSON = stringPreferencesKey("puremail_widget_snapshot_json")
    val KEY_REVISION = intPreferencesKey("puremail_widget_revision")
    val KEY_SCOPE_TYPE = stringPreferencesKey("puremail_widget_scope_type")
    val KEY_SCOPE_ACCOUNT_ID = stringPreferencesKey("puremail_widget_scope_account_id")
    val KEY_SCOPE_MAILBOX_ID = stringPreferencesKey("puremail_widget_scope_mailbox_id")
    val KEY_SCOPE_TITLE = stringPreferencesKey("puremail_widget_scope_title")

    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    fun encodeSnapshot(snapshot: PureMailWidgetSnapshot): String = json.encodeToString(snapshot)

    fun decodeSnapshot(raw: String?): PureMailWidgetSnapshot? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString<PureMailWidgetSnapshot>(raw) }.getOrNull()
    }

    fun readScopeConfig(prefs: Preferences): WidgetScopeConfig {
        val rawType = prefs[KEY_SCOPE_TYPE]
        val scopeType =
            runCatching { rawType?.let(WidgetScopeType::valueOf) }.getOrNull()
                ?: WidgetScopeType.UNIFIED
        val accountId = prefs[KEY_SCOPE_ACCOUNT_ID]?.takeIf { it.isNotBlank() }
        val mailboxId = prefs[KEY_SCOPE_MAILBOX_ID]?.takeIf { it.isNotBlank() }
        val customTitle = prefs[KEY_SCOPE_TITLE].orEmpty().trim()
        return if (scopeType == WidgetScopeType.MAILBOX && mailboxId != null) {
            WidgetScopeConfig(
                scopeType = WidgetScopeType.MAILBOX,
                accountId = accountId,
                mailboxId = mailboxId,
                customTitle = customTitle,
            )
        } else {
            WidgetScopeConfig(
                scopeType = WidgetScopeType.UNIFIED,
                accountId = null,
                mailboxId = null,
                customTitle = customTitle,
            )
        }
    }

    fun writeScopeConfig(
        prefs: MutablePreferences,
        config: WidgetScopeConfig,
    ) {
        val normalizedType =
            if (config.scopeType == WidgetScopeType.MAILBOX && !config.mailboxId.isNullOrBlank()) {
                WidgetScopeType.MAILBOX
            } else {
                WidgetScopeType.UNIFIED
            }
        prefs[KEY_SCOPE_TYPE] = normalizedType.name
        if (normalizedType == WidgetScopeType.MAILBOX) {
            config.accountId?.takeIf { it.isNotBlank() }?.let { prefs[KEY_SCOPE_ACCOUNT_ID] = it }
                ?: prefs.remove(KEY_SCOPE_ACCOUNT_ID)
            config.mailboxId?.takeIf { it.isNotBlank() }?.let { prefs[KEY_SCOPE_MAILBOX_ID] = it }
                ?: prefs.remove(KEY_SCOPE_MAILBOX_ID)
        } else {
            prefs.remove(KEY_SCOPE_ACCOUNT_ID)
            prefs.remove(KEY_SCOPE_MAILBOX_ID)
        }
        val trimmedTitle = config.customTitle.trim()
        if (trimmedTitle.isNotEmpty()) {
            prefs[KEY_SCOPE_TITLE] = trimmedTitle
        } else {
            prefs.remove(KEY_SCOPE_TITLE)
        }
    }

    fun formatDefaultScopeTitle(
        account: Account,
        mailbox: Mailbox,
        mailboxName: String,
        scopedTitleFormat: (accountLabel: String, folderLabel: String) -> String = { acc, folder ->
            "$acc · $folder"
        },
    ): String {
        val accountLabel = account.displayName.trim().ifEmpty { account.email.trim() }
        return if (accountLabel.isNotEmpty()) {
            scopedTitleFormat(accountLabel, mailboxName)
        } else {
            mailboxName
        }
    }

    fun resolveActiveLocale(context: Context): Locale {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val appLocales = context.getSystemService(LocaleManager::class.java)?.applicationLocales
            if (appLocales != null && !appLocales.isEmpty) {
                appLocales.get(0)?.let { return it }
            }
        }
        val configLocales = context.resources.configuration.locales
        return if (!configLocales.isEmpty) configLocales.get(0) else Locale.getDefault()
    }

    internal fun localizedContextForLocale(
        context: Context,
        locale: Locale,
    ): Context {
        val currentLocales = context.resources.configuration.locales
        val current = if (!currentLocales.isEmpty) currentLocales.get(0) else null
        if (current == locale) return context
        val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
        return context.createConfigurationContext(config)
    }

    internal fun localizedContextForTag(
        context: Context,
        localeTag: String,
    ): Context {
        if (localeTag.isBlank()) return context
        val locale = Locale.forLanguageTag(localeTag)
        if (locale.language.isBlank()) return context
        return localizedContextForLocale(context, locale)
    }

    suspend fun loadWidgetSnapshot(
        context: Context,
        scopeConfig: WidgetScopeConfig = WidgetScopeConfig.Unified,
        appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
    ): PureMailWidgetSnapshot {
        val appContext = context.applicationContext
        val activeLocale = resolveActiveLocale(appContext)
        val app =
            appContext as? PureMailApp
                ?: return PureMailWidgetSnapshot(
                    isLocked = true,
                    localeTag = activeLocale.toLanguageTag(),
                    appWidgetId = appWidgetId,
                )
        val container = app.container

        val settingsLoaded =
            withTimeoutOrNull(SETTINGS_LOAD_TIMEOUT_MS) {
                container.settingsRepository.isLoaded.first { it }
            } == true
        val settings = container.settingsRepository.settings.value
        val localizedContext = localizedContextForLocale(appContext, activeLocale)
        val localizedResources = localizedContext.resources
        val is24Hour =
            when (settings.timeFormat) {
                TimeFormatPreference.H24 -> true
                TimeFormatPreference.H12 -> false
                TimeFormatPreference.SYSTEM -> DateFormat.is24HourFormat(appContext)
            }

        return buildWidgetSnapshot(
            settingsLoaded = settingsLoaded,
            settings = settings,
            isBooted = container.mailRepository.isBooted.value,
            bootRepository = { container.mailRepository.boot(prefetchUi = false) },
            readAccounts = { container.mailRepository.accounts.value },
            readMailboxes = { container.mailRepository.mailboxes.value },
            listThreads = { scope, limit ->
                container.mailRepository
                    .listThreads(
                        scope = scope,
                        limit = limit,
                    ).threads
            },
            is24Hour = is24Hour,
            yesterdayLabel = localizedContext.getString(R.string.widget_time_yesterday),
            unknownSender = localizedContext.getString(R.string.widget_unknown_sender),
            noSubject = localizedContext.getString(R.string.widget_no_subject),
            nowInstant = Instant.now(),
            zoneId = ZoneId.systemDefault(),
            locale = activeLocale,
            scopeConfig = scopeConfig,
            appWidgetId = appWidgetId,
            unifiedTitle = localizedContext.getString(R.string.widget_config_all_inboxes_title),
            mailboxNameResolver = { mailbox -> mailboxDisplayName(mailbox, localizedResources) },
            scopedTitleFormatter = { accountLabel, folderLabel ->
                localizedContext.getString(R.string.widget_scoped_title_format, accountLabel, folderLabel)
            },
        )
    }

    internal suspend fun buildWidgetSnapshot(
        settingsLoaded: Boolean,
        settings: UserSettings,
        isBooted: Boolean,
        bootRepository: suspend () -> Unit,
        readAccounts: () -> List<Account>,
        readMailboxes: () -> List<Mailbox>,
        listInboxThreads: suspend (Int) -> List<ThreadSummary>,
        is24Hour: Boolean,
        yesterdayLabel: String,
        unknownSender: String,
        noSubject: String,
        nowInstant: Instant = Instant.now(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        onError: (String, Throwable) -> Unit = { message, err -> Log.w(TAG, message, err) },
    ): PureMailWidgetSnapshot =
        buildWidgetSnapshot(
            settingsLoaded = settingsLoaded,
            settings = settings,
            isBooted = isBooted,
            bootRepository = bootRepository,
            readAccounts = readAccounts,
            readMailboxes = readMailboxes,
            listThreads = { _, limit -> listInboxThreads(limit) },
            is24Hour = is24Hour,
            yesterdayLabel = yesterdayLabel,
            unknownSender = unknownSender,
            noSubject = noSubject,
            nowInstant = nowInstant,
            zoneId = zoneId,
            locale = locale,
            scopeConfig = WidgetScopeConfig.Unified,
            appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID,
            unifiedTitle = "",
            mailboxNameResolver = { it.name },
            onError = onError,
        )

    internal suspend fun buildWidgetSnapshot(
        settingsLoaded: Boolean,
        settings: UserSettings,
        isBooted: Boolean,
        bootRepository: suspend () -> Unit,
        readAccounts: () -> List<Account>,
        readMailboxes: () -> List<Mailbox>,
        listThreads: suspend (ThreadScope, Int) -> List<ThreadSummary>,
        is24Hour: Boolean,
        yesterdayLabel: String,
        unknownSender: String,
        noSubject: String,
        nowInstant: Instant = Instant.now(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        scopeConfig: WidgetScopeConfig = WidgetScopeConfig.Unified,
        appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
        unifiedTitle: String = "",
        mailboxNameResolver: (Mailbox) -> String = { it.name },
        scopedTitleFormatter: (accountLabel: String, folderLabel: String) -> String = { acc, folder ->
            "$acc · $folder"
        },
        onError: (String, Throwable) -> Unit = { message, err -> Log.w(TAG, message, err) },
    ): PureMailWidgetSnapshot {
        val localeTag = locale.toLanguageTag()

        // Fail closed if settings have not finished loading or App Lock is enabled.
        resolveLockedSnapshotOrNull(
            settingsLoaded = settingsLoaded,
            settings = settings,
            localeTag = localeTag,
            appWidgetId = appWidgetId,
        )?.let {
            return it
        }

        val customTitle = scopeConfig.customTitle.trim()

        if (!isBooted) {
            val bootResult = runSuspendCatching { bootRepository() }
            if (bootResult.isFailure) {
                bootResult.exceptionOrNull()?.let { err ->
                    onError("Failed to boot MailRepository for widget", err)
                }
                return PureMailWidgetSnapshot(
                    isLocked = false,
                    hasAccounts = true,
                    unreadCount = 0,
                    threads = emptyList(),
                    useDynamicColor = settings.dynamicColor,
                    pureDark = settings.pureDark,
                    loadStatus = WidgetLoadStatus.LOAD_ERROR,
                    localeTag = localeTag,
                    scopeType = scopeConfig.scopeType,
                    accountId = scopeConfig.accountId,
                    mailboxId = scopeConfig.mailboxId,
                    displayTitle = customTitle.ifEmpty { unifiedTitle },
                    appWidgetId = appWidgetId,
                    isInboxScope = scopeConfig.scopeType == WidgetScopeType.UNIFIED,
                )
            }
        }

        val accounts = readAccounts()
        if (accounts.isEmpty()) {
            return if (scopeConfig.scopeType == WidgetScopeType.MAILBOX) {
                PureMailWidgetSnapshot(
                    isLocked = false,
                    hasAccounts = false,
                    unreadCount = 0,
                    threads = emptyList(),
                    useDynamicColor = settings.dynamicColor,
                    pureDark = settings.pureDark,
                    loadStatus = WidgetLoadStatus.SCOPE_UNAVAILABLE,
                    localeTag = localeTag,
                    scopeType = WidgetScopeType.MAILBOX,
                    accountId = null,
                    mailboxId = null,
                    displayTitle = customTitle,
                    accountSubtitle = "",
                    appWidgetId = appWidgetId,
                )
            } else {
                PureMailWidgetSnapshot(
                    isLocked = false,
                    hasAccounts = false,
                    unreadCount = 0,
                    threads = emptyList(),
                    useDynamicColor = settings.dynamicColor,
                    pureDark = settings.pureDark,
                    loadStatus = WidgetLoadStatus.OK,
                    localeTag = localeTag,
                    scopeType = WidgetScopeType.UNIFIED,
                    displayTitle = customTitle.ifEmpty { unifiedTitle },
                    appWidgetId = appWidgetId,
                )
            }
        }

        val mailboxes = readMailboxes()
        val resolvedScope: ThreadScope
        val unreadCount: Int
        val resolvedAccountId: String?
        val resolvedMailboxId: String?
        val resolvedDisplayTitle: String
        val resolvedAccountSubtitle: String
        val resolvedIsInboxScope: Boolean

        if (scopeConfig.scopeType == WidgetScopeType.MAILBOX) {
            val targetMailbox =
                scopeConfig.mailboxId?.let { targetId ->
                    mailboxes.firstOrNull { it.id == targetId }
                }
            val targetAccount =
                targetMailbox?.let { mb ->
                    accounts.firstOrNull { it.id == mb.accountId }
                }
            if (targetMailbox == null || targetAccount == null) {
                return PureMailWidgetSnapshot(
                    isLocked = false,
                    hasAccounts = true,
                    unreadCount = 0,
                    threads = emptyList(),
                    useDynamicColor = settings.dynamicColor,
                    pureDark = settings.pureDark,
                    loadStatus = WidgetLoadStatus.SCOPE_UNAVAILABLE,
                    localeTag = localeTag,
                    scopeType = WidgetScopeType.MAILBOX,
                    accountId = null,
                    mailboxId = null,
                    displayTitle = customTitle,
                    accountSubtitle = "",
                    appWidgetId = appWidgetId,
                    isInboxScope = false,
                )
            }
            resolvedScope = ThreadScope.Mailbox(targetMailbox.id)
            unreadCount = targetMailbox.unreadCount.coerceAtLeast(0)
            resolvedAccountId = targetAccount.id
            resolvedMailboxId = targetMailbox.id
            val folderName = mailboxNameResolver(targetMailbox)
            resolvedDisplayTitle =
                customTitle.ifEmpty {
                    formatDefaultScopeTitle(
                        account = targetAccount,
                        mailbox = targetMailbox,
                        mailboxName = folderName,
                        scopedTitleFormat = scopedTitleFormatter,
                    )
                }
            resolvedAccountSubtitle = targetAccount.email.trim()
            resolvedIsInboxScope = targetMailbox.role == MailboxRole.INBOX
        } else {
            resolvedScope = ThreadScope.Unified
            unreadCount =
                mailboxes
                    .asSequence()
                    .filter { it.role == MailboxRole.INBOX }
                    .sumOf { it.unreadCount.coerceAtLeast(0) }
            resolvedAccountId = null
            resolvedMailboxId = null
            resolvedDisplayTitle = customTitle.ifEmpty { unifiedTitle }
            resolvedAccountSubtitle = ""
            resolvedIsInboxScope = true
        }

        val threadsResult = runSuspendCatching { listThreads(resolvedScope, MAX_WIDGET_THREADS) }
        if (threadsResult.isFailure) {
            threadsResult.exceptionOrNull()?.let { err ->
                onError("Failed to load widget threads for scope $resolvedScope", err)
            }
            return PureMailWidgetSnapshot(
                isLocked = false,
                hasAccounts = true,
                unreadCount = unreadCount,
                threads = emptyList(),
                useDynamicColor = settings.dynamicColor,
                pureDark = settings.pureDark,
                loadStatus = WidgetLoadStatus.LOAD_ERROR,
                localeTag = localeTag,
                scopeType = scopeConfig.scopeType,
                accountId = resolvedAccountId,
                mailboxId = resolvedMailboxId,
                displayTitle = resolvedDisplayTitle,
                accountSubtitle = resolvedAccountSubtitle,
                appWidgetId = appWidgetId,
                isInboxScope = resolvedIsInboxScope,
            )
        }
        val threads = threadsResult.getOrDefault(emptyList())

        val items =
            threads.take(MAX_WIDGET_THREADS).map { thread ->
                toWidgetThreadItem(
                    thread = thread,
                    unknownSender = unknownSender,
                    noSubject = noSubject,
                    yesterdayLabel = yesterdayLabel,
                    is24Hour = is24Hour,
                    nowInstant = nowInstant,
                    zoneId = zoneId,
                    locale = locale,
                )
            }

        return PureMailWidgetSnapshot(
            isLocked = false,
            hasAccounts = true,
            unreadCount = unreadCount,
            threads = items,
            useDynamicColor = settings.dynamicColor,
            pureDark = settings.pureDark,
            loadStatus = WidgetLoadStatus.OK,
            localeTag = localeTag,
            scopeType = scopeConfig.scopeType,
            accountId = resolvedAccountId,
            mailboxId = resolvedMailboxId,
            displayTitle = resolvedDisplayTitle,
            accountSubtitle = resolvedAccountSubtitle,
            appWidgetId = appWidgetId,
            isInboxScope = resolvedIsInboxScope,
        )
    }

    internal fun resolveLockedSnapshotOrNull(
        settingsLoaded: Boolean,
        settings: UserSettings,
        localeTag: String = "",
        appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
    ): PureMailWidgetSnapshot? {
        if (!settingsLoaded || settings.appLockEnabled) {
            return PureMailWidgetSnapshot(
                isLocked = true,
                hasAccounts = true,
                unreadCount = 0,
                threads = emptyList(),
                useDynamicColor = settings.dynamicColor,
                pureDark = settings.pureDark,
                loadStatus = WidgetLoadStatus.OK,
                offlineNoticeAtEpochMillis = 0L,
                localeTag = localeTag,
                scopeType = WidgetScopeType.UNIFIED,
                accountId = null,
                mailboxId = null,
                displayTitle = "",
                accountSubtitle = "",
                appWidgetId = appWidgetId,
            )
        }
        return null
    }

    internal fun applySyncingState(
        snapshot: PureMailWidgetSnapshot,
        isSyncing: Boolean,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): PureMailWidgetSnapshot =
        if (snapshot.isLocked || snapshot.loadStatus == WidgetLoadStatus.SCOPE_UNAVAILABLE || !isSyncing) {
            snapshot.copy(
                isSyncing = false,
                syncStartedAtEpochMillis = 0L,
            )
        } else {
            snapshot.copy(
                isSyncing = true,
                syncStartedAtEpochMillis = nowEpochMillis,
                offlineNoticeAtEpochMillis = 0L,
            )
        }

    internal fun applyOfflineNoticeState(
        snapshot: PureMailWidgetSnapshot,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): PureMailWidgetSnapshot =
        if (snapshot.isLocked || snapshot.loadStatus == WidgetLoadStatus.SCOPE_UNAVAILABLE) {
            snapshot.copy(
                isSyncing = false,
                syncStartedAtEpochMillis = 0L,
                offlineNoticeAtEpochMillis = 0L,
            )
        } else {
            snapshot.copy(
                isSyncing = false,
                syncStartedAtEpochMillis = 0L,
                offlineNoticeAtEpochMillis = nowEpochMillis,
            )
        }

    /**
     * Persists [scopeConfig] for a single widget instance and immediately pushes a fresh snapshot
     * to that widget without modifying other placed widgets.
     */
    suspend fun saveScopeAndRefreshWidget(
        context: Context,
        glanceId: GlanceId,
        appWidgetId: Int,
        scopeConfig: WidgetScopeConfig,
    ) {
        val appContext = context.applicationContext
        val snapshot =
            loadWidgetSnapshot(
                context = appContext,
                scopeConfig = scopeConfig,
                appWidgetId = appWidgetId,
            )
        val encoded = encodeSnapshot(snapshot)
        updateAppWidgetState(appContext, glanceId) { prefs ->
            writeScopeConfig(prefs, scopeConfig)
            prefs[KEY_SNAPSHOT_JSON] = encoded
            prefs[KEY_REVISION] = (prefs[KEY_REVISION] ?: 0) + 1
        }
        PureMailInboxWidget().update(appContext, glanceId)
    }

    /**
     * Records an inline offline notice timestamp on active [PureMailInboxWidget] instances while
     * preserving cached threads. If a widget has no cached snapshot or is in [WidgetLoadStatus.LOAD_ERROR],
     * loads from local repository state first before attaching the offline notice.
     */
    suspend fun setOfflineNoticeState(
        context: Context,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        val appContext = context.applicationContext
        runSuspendCatching {
            val manager = GlanceAppWidgetManager(appContext)
            val glanceIds = manager.getGlanceIds(PureMailInboxWidget::class.java)
            if (glanceIds.isEmpty()) return

            val widget = PureMailInboxWidget()

            for (glanceId in glanceIds) {
                val prefs =
                    runSuspendCatching {
                        getAppWidgetState(appContext, PreferencesGlanceStateDefinition, glanceId)
                    }.getOrNull()
                val currentEncoded = prefs?.get(KEY_SNAPSHOT_JSON)
                val scopeConfig = prefs?.let(::readScopeConfig) ?: WidgetScopeConfig.Unified
                val appWidgetId = runCatching { manager.getAppWidgetId(glanceId) }.getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)
                val decoded = decodeSnapshot(currentEncoded)
                val baseSnapshot =
                    if (decoded != null && decoded.loadStatus != WidgetLoadStatus.LOAD_ERROR) {
                        decoded
                    } else {
                        loadWidgetSnapshot(
                            context = appContext,
                            scopeConfig = scopeConfig,
                            appWidgetId = appWidgetId,
                        )
                    }
                val updatedSnapshot =
                    applyOfflineNoticeState(
                        snapshot = baseSnapshot,
                        nowEpochMillis = nowEpochMillis,
                    )
                val encoded = encodeSnapshot(updatedSnapshot)
                if (currentEncoded == encoded) continue

                updateAppWidgetState(appContext, glanceId) { statePrefs ->
                    statePrefs[KEY_SNAPSHOT_JSON] = encoded
                    statePrefs[KEY_REVISION] = (statePrefs[KEY_REVISION] ?: 0) + 1
                }
                widget.update(appContext, glanceId)
            }
        }.onFailure { err ->
            Log.w(TAG, "Widget offline notice update failed (${err::class.simpleName})", err)
        }
    }

    /**
     * Marks active [PureMailInboxWidget] snapshots with [isSyncing] so manual refresh taps can
     * render immediate progress feedback before [SyncWorker] completes and pushes a fresh snapshot.
     */
    suspend fun setSyncingState(
        context: Context,
        isSyncing: Boolean,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        val appContext = context.applicationContext
        runSuspendCatching {
            val manager = GlanceAppWidgetManager(appContext)
            val glanceIds = manager.getGlanceIds(PureMailInboxWidget::class.java)
            if (glanceIds.isEmpty()) return

            val widget = PureMailInboxWidget()

            for (glanceId in glanceIds) {
                val prefs =
                    runSuspendCatching {
                        getAppWidgetState(appContext, PreferencesGlanceStateDefinition, glanceId)
                    }.getOrNull()
                val currentEncoded = prefs?.get(KEY_SNAPSHOT_JSON)
                val scopeConfig = prefs?.let(::readScopeConfig) ?: WidgetScopeConfig.Unified
                val appWidgetId = runCatching { manager.getAppWidgetId(glanceId) }.getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)
                val baseSnapshot =
                    decodeSnapshot(currentEncoded)
                        ?: loadWidgetSnapshot(
                            context = appContext,
                            scopeConfig = scopeConfig,
                            appWidgetId = appWidgetId,
                        )
                val updatedSnapshot =
                    applySyncingState(
                        snapshot = baseSnapshot,
                        isSyncing = isSyncing,
                        nowEpochMillis = nowEpochMillis,
                    )
                val encoded = encodeSnapshot(updatedSnapshot)
                if (currentEncoded == encoded) continue

                updateAppWidgetState(appContext, glanceId) { statePrefs ->
                    statePrefs[KEY_SNAPSHOT_JSON] = encoded
                    statePrefs[KEY_REVISION] = (statePrefs[KEY_REVISION] ?: 0) + 1
                }
                widget.update(appContext, glanceId)
            }
        }.onFailure { err ->
            Log.w(TAG, "Widget syncing state update failed (${err::class.simpleName})", err)
        }
    }

    /**
     * Pushes a fresh per-scope snapshot into each active [PureMailInboxWidget] instance and triggers
     * an explicit Glance update. Safe to call from background workers.
     */
    suspend fun requestUpdate(context: Context) {
        val appContext = context.applicationContext
        runSuspendCatching {
            val manager = GlanceAppWidgetManager(appContext)
            val glanceIds = manager.getGlanceIds(PureMailInboxWidget::class.java)
            if (glanceIds.isEmpty()) return

            val widget = PureMailInboxWidget()
            val snapshotByScope = HashMap<WidgetScopeConfig, PureMailWidgetSnapshot>()

            for (glanceId in glanceIds) {
                val prefs =
                    runSuspendCatching {
                        getAppWidgetState(appContext, PreferencesGlanceStateDefinition, glanceId)
                    }.getOrNull()
                val currentEncoded = prefs?.get(KEY_SNAPSHOT_JSON)
                val scopeConfig = prefs?.let(::readScopeConfig) ?: WidgetScopeConfig.Unified
                val appWidgetId = runCatching { manager.getAppWidgetId(glanceId) }.getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)

                val baseSnapshot =
                    snapshotByScope[scopeConfig]
                        ?: loadWidgetSnapshot(
                            context = appContext,
                            scopeConfig = scopeConfig,
                            appWidgetId = appWidgetId,
                        ).also { snapshotByScope[scopeConfig] = it }
                val snapshot =
                    if (baseSnapshot.appWidgetId == appWidgetId) {
                        baseSnapshot
                    } else {
                        baseSnapshot.copy(appWidgetId = appWidgetId)
                    }
                val encoded = encodeSnapshot(snapshot)
                if (currentEncoded == encoded) continue

                updateAppWidgetState(appContext, glanceId) { statePrefs ->
                    statePrefs[KEY_SNAPSHOT_JSON] = encoded
                    statePrefs[KEY_REVISION] = (statePrefs[KEY_REVISION] ?: 0) + 1
                }
                widget.update(appContext, glanceId)
            }
        }.onFailure { err ->
            Log.w(TAG, "Widget update failed (${err::class.simpleName})", err)
        }
    }

    internal fun toWidgetThreadItem(
        thread: ThreadSummary,
        unknownSender: String,
        noSubject: String,
        yesterdayLabel: String,
        is24Hour: Boolean,
        nowInstant: Instant,
        zoneId: ZoneId,
        locale: Locale = Locale.getDefault(),
    ): WidgetThreadItem {
        val sender =
            thread.latest.from
                .firstOrNull()
                ?.let { address ->
                    address.name?.trim()?.takeIf { it.isNotEmpty() } ?: address.email.trim()
                }?.takeIf { it.isNotEmpty() } ?: unknownSender

        val subject =
            thread.latest.subject
                ?.trim()
                ?.takeIf { it.isNotEmpty() } ?: noSubject

        val timestampLabel =
            formatWidgetTimestamp(
                epochMillis = thread.lastReceivedAt,
                nowInstant = nowInstant,
                zoneId = zoneId,
                is24Hour = is24Hour,
                yesterdayLabel = yesterdayLabel,
                locale = locale,
            )

        return WidgetThreadItem(
            threadId = thread.threadId,
            mailboxId = thread.mailboxId,
            sender = sender,
            subject = subject,
            timestampLabel = timestampLabel,
            isUnread = thread.unreadCount > 0,
        )
    }

    internal fun formatWidgetTimestamp(
        epochMillis: Double,
        nowInstant: Instant,
        zoneId: ZoneId,
        is24Hour: Boolean,
        yesterdayLabel: String,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (!epochMillis.isFinite() || epochMillis <= 0.0) return ""
        val messageZoned = Instant.ofEpochMilli(epochMillis.toLong()).atZone(zoneId)
        val today: LocalDate = nowInstant.atZone(zoneId).toLocalDate()
        val messageDate: LocalDate = messageZoned.toLocalDate()

        return when {
            messageDate == today -> {
                LocalizedDateFormatters.formatTime(messageZoned, use24h = is24Hour, locale = locale)
            }

            messageDate == today.minusDays(1) -> {
                yesterdayLabel
            }

            messageDate.year == today.year -> {
                LocalizedDateFormatters.formatMonthDay(messageZoned, locale = locale)
            }

            else -> {
                LocalizedDateFormatters.formatMonthDayYear(messageZoned, locale = locale)
            }
        }
    }
}
