package top.xihale.puremail.widget

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.text.format.DateFormat
import android.util.Log
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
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
) {
    fun isEffectivelySyncing(nowEpochMillis: Long = System.currentTimeMillis()): Boolean {
        if (!isSyncing) return false
        if (syncStartedAtEpochMillis <= 0L) return false
        val elapsedMillis = nowEpochMillis - syncStartedAtEpochMillis
        return elapsedMillis in 0L..PureMailWidgetUpdater.SYNC_STATE_EXPIRY_MS
    }

    fun hasActiveOfflineNotice(nowEpochMillis: Long = System.currentTimeMillis()): Boolean {
        if (isLocked || loadStatus == WidgetLoadStatus.LOAD_ERROR) return false
        if (offlineNoticeAtEpochMillis <= 0L) return false
        val elapsedMillis = nowEpochMillis - offlineNoticeAtEpochMillis
        return elapsedMillis in 0L..PureMailWidgetUpdater.OFFLINE_NOTICE_EXPIRY_MS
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

    suspend fun loadWidgetSnapshot(context: Context): PureMailWidgetSnapshot {
        val appContext = context.applicationContext
        val activeLocale = resolveActiveLocale(appContext)
        val app =
            appContext as? PureMailApp
                ?: return PureMailWidgetSnapshot(
                    isLocked = true,
                    localeTag = activeLocale.toLanguageTag(),
                )
        val container = app.container

        val settingsLoaded =
            withTimeoutOrNull(SETTINGS_LOAD_TIMEOUT_MS) {
                container.settingsRepository.isLoaded.first { it }
            } == true
        val settings = container.settingsRepository.settings.value
        val localizedContext = localizedContextForLocale(appContext, activeLocale)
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
            listInboxThreads = { limit ->
                container.mailRepository
                    .listThreads(
                        scope = ThreadScope.Unified,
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
    ): PureMailWidgetSnapshot {
        val localeTag = locale.toLanguageTag()

        // Fail closed if settings have not finished loading or App Lock is enabled.
        resolveLockedSnapshotOrNull(
            settingsLoaded = settingsLoaded,
            settings = settings,
            localeTag = localeTag,
        )?.let {
            return it
        }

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
                )
            }
        }

        val accounts = readAccounts()
        if (accounts.isEmpty()) {
            return PureMailWidgetSnapshot(
                isLocked = false,
                hasAccounts = false,
                unreadCount = 0,
                threads = emptyList(),
                useDynamicColor = settings.dynamicColor,
                pureDark = settings.pureDark,
                loadStatus = WidgetLoadStatus.OK,
                localeTag = localeTag,
            )
        }

        val mailboxes = readMailboxes()
        val unreadCount =
            mailboxes
                .asSequence()
                .filter { it.role == MailboxRole.INBOX }
                .sumOf { it.unreadCount.coerceAtLeast(0) }

        val threadsResult = runSuspendCatching { listInboxThreads(MAX_WIDGET_THREADS) }
        if (threadsResult.isFailure) {
            threadsResult.exceptionOrNull()?.let { err ->
                onError("Failed to load inbox threads for widget", err)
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
        )
    }

    internal fun resolveLockedSnapshotOrNull(
        settingsLoaded: Boolean,
        settings: UserSettings,
        localeTag: String = "",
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
            )
        }
        return null
    }

    internal fun applySyncingState(
        snapshot: PureMailWidgetSnapshot,
        isSyncing: Boolean,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): PureMailWidgetSnapshot =
        if (snapshot.isLocked || !isSyncing) {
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
        if (snapshot.isLocked) {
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

            var fallbackSnapshot: PureMailWidgetSnapshot? = null
            val widget = PureMailInboxWidget()

            for (glanceId in glanceIds) {
                val currentEncoded =
                    runSuspendCatching {
                        getAppWidgetState(appContext, PreferencesGlanceStateDefinition, glanceId)[KEY_SNAPSHOT_JSON]
                    }.getOrNull()
                val decoded = decodeSnapshot(currentEncoded)
                val baseSnapshot =
                    if (decoded != null && decoded.loadStatus == WidgetLoadStatus.OK) {
                        decoded
                    } else {
                        fallbackSnapshot ?: loadWidgetSnapshot(appContext).also { fallbackSnapshot = it }
                    }
                val updatedSnapshot =
                    applyOfflineNoticeState(
                        snapshot = baseSnapshot,
                        nowEpochMillis = nowEpochMillis,
                    )
                val encoded = encodeSnapshot(updatedSnapshot)
                if (currentEncoded == encoded) continue

                updateAppWidgetState(appContext, glanceId) { prefs ->
                    prefs[KEY_SNAPSHOT_JSON] = encoded
                    prefs[KEY_REVISION] = (prefs[KEY_REVISION] ?: 0) + 1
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

            var fallbackSnapshot: PureMailWidgetSnapshot? = null
            val widget = PureMailInboxWidget()

            for (glanceId in glanceIds) {
                val currentEncoded =
                    runSuspendCatching {
                        getAppWidgetState(appContext, PreferencesGlanceStateDefinition, glanceId)[KEY_SNAPSHOT_JSON]
                    }.getOrNull()
                val baseSnapshot =
                    decodeSnapshot(currentEncoded)
                        ?: fallbackSnapshot
                        ?: loadWidgetSnapshot(appContext).also { fallbackSnapshot = it }
                val updatedSnapshot =
                    applySyncingState(
                        snapshot = baseSnapshot,
                        isSyncing = isSyncing,
                        nowEpochMillis = nowEpochMillis,
                    )
                val encoded = encodeSnapshot(updatedSnapshot)
                if (currentEncoded == encoded) continue

                updateAppWidgetState(appContext, glanceId) { prefs ->
                    prefs[KEY_SNAPSHOT_JSON] = encoded
                    prefs[KEY_REVISION] = (prefs[KEY_REVISION] ?: 0) + 1
                }
                widget.update(appContext, glanceId)
            }
        }.onFailure { err ->
            Log.w(TAG, "Widget syncing state update failed (${err::class.simpleName})", err)
        }
    }

    /**
     * Pushes a fresh snapshot into all active [PureMailInboxWidget] instances and triggers an
     * explicit Glance update. Safe to call from background workers.
     */
    suspend fun requestUpdate(context: Context) {
        val appContext = context.applicationContext
        runSuspendCatching {
            val manager = GlanceAppWidgetManager(appContext)
            val glanceIds = manager.getGlanceIds(PureMailInboxWidget::class.java)
            if (glanceIds.isEmpty()) return

            val snapshot = loadWidgetSnapshot(appContext)
            val encoded = encodeSnapshot(snapshot)
            val widget = PureMailInboxWidget()

            for (glanceId in glanceIds) {
                val currentEncoded =
                    runSuspendCatching {
                        getAppWidgetState(appContext, PreferencesGlanceStateDefinition, glanceId)[KEY_SNAPSHOT_JSON]
                    }.getOrNull()
                if (currentEncoded == encoded) continue

                updateAppWidgetState(appContext, glanceId) { prefs ->
                    prefs[KEY_SNAPSHOT_JSON] = encoded
                    prefs[KEY_REVISION] = (prefs[KEY_REVISION] ?: 0) + 1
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
