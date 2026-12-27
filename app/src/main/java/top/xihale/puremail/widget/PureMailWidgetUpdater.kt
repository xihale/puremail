package top.xihale.puremail.widget

import android.content.Context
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
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.util.runSuspendCatching
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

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
) {
    fun isEffectivelySyncing(nowEpochMillis: Long = System.currentTimeMillis()): Boolean {
        if (!isSyncing) return false
        if (syncStartedAtEpochMillis <= 0L) return false
        val elapsedMillis = nowEpochMillis - syncStartedAtEpochMillis
        return elapsedMillis in 0L..PureMailWidgetUpdater.SYNC_STATE_EXPIRY_MS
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

    suspend fun loadWidgetSnapshot(context: Context): PureMailWidgetSnapshot {
        val appContext = context.applicationContext
        val app = appContext as? PureMailApp ?: return PureMailWidgetSnapshot(isLocked = true)
        val container = app.container

        val settingsLoaded =
            withTimeoutOrNull(SETTINGS_LOAD_TIMEOUT_MS) {
                container.settingsRepository.isLoaded.first { it }
            } == true
        val settings = container.settingsRepository.settings.value

        // Fail closed if settings have not finished loading or App Lock is enabled.
        resolveLockedSnapshotOrNull(settingsLoaded = settingsLoaded, settings = settings)?.let {
            return it
        }

        if (!container.mailRepository.isBooted.value) {
            runSuspendCatching { container.mailRepository.boot(prefetchUi = false) }
                .onFailure { err -> Log.w(TAG, "Failed to boot MailRepository for widget", err) }
        }

        val accounts = container.mailRepository.accounts.value
        if (accounts.isEmpty()) {
            return PureMailWidgetSnapshot(
                isLocked = false,
                hasAccounts = false,
                unreadCount = 0,
                threads = emptyList(),
                useDynamicColor = settings.dynamicColor,
                pureDark = settings.pureDark,
            )
        }

        val mailboxes = container.mailRepository.mailboxes.value
        val unreadCount =
            mailboxes
                .asSequence()
                .filter { it.role == MailboxRole.INBOX }
                .sumOf { it.unreadCount.coerceAtLeast(0) }

        val threads =
            runSuspendCatching {
                container.mailRepository
                    .listThreads(
                        scope = ThreadScope.Unified,
                        limit = MAX_WIDGET_THREADS,
                    ).threads
            }.onFailure { err ->
                Log.w(TAG, "Failed to load inbox threads for widget", err)
            }.getOrDefault(emptyList())

        val is24Hour =
            when (settings.timeFormat) {
                TimeFormatPreference.H24 -> true
                TimeFormatPreference.H12 -> false
                TimeFormatPreference.SYSTEM -> DateFormat.is24HourFormat(appContext)
            }
        val zoneId = ZoneId.systemDefault()
        val nowInstant = Instant.now()
        val yesterdayLabel = appContext.getString(R.string.widget_time_yesterday)
        val unknownSender = appContext.getString(R.string.widget_unknown_sender)
        val noSubject = appContext.getString(R.string.widget_no_subject)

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
                )
            }

        return PureMailWidgetSnapshot(
            isLocked = false,
            hasAccounts = true,
            unreadCount = unreadCount,
            threads = items,
            useDynamicColor = settings.dynamicColor,
            pureDark = settings.pureDark,
        )
    }

    internal fun resolveLockedSnapshotOrNull(
        settingsLoaded: Boolean,
        settings: UserSettings,
    ): PureMailWidgetSnapshot? {
        if (!settingsLoaded || settings.appLockEnabled) {
            return PureMailWidgetSnapshot(
                isLocked = true,
                hasAccounts = true,
                unreadCount = 0,
                threads = emptyList(),
                useDynamicColor = settings.dynamicColor,
                pureDark = settings.pureDark,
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
            )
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
                val pattern = if (is24Hour) "HH:mm" else "h:mm a"
                DateTimeFormatter.ofPattern(pattern, locale).format(messageZoned)
            }

            messageDate == today.minusDays(1) -> {
                yesterdayLabel
            }

            messageDate.year == today.year -> {
                val pattern = if (locale.language == Locale.CHINESE.language) "M月d日" else "MMM d"
                DateTimeFormatter.ofPattern(pattern, locale).format(messageZoned)
            }

            else -> {
                DateTimeFormatter.ofPattern("yyyy/MM/dd", locale).format(messageZoned)
            }
        }
    }
}
