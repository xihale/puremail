package top.xihale.puremail.system

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import top.xihale.puremail.PureMailApp
import top.xihale.puremail.R
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.push.SyncWorker
import top.xihale.puremail.util.runSuspendCatching

/**
 * Quick Settings tile for PureMail:
 * - Displays live Inbox unread count in the tile subtitle (API 29+) when unlocked and app lock is off.
 * - Fails closed when the device is locked or PureMail's App Lock is enabled (never leaks mail details).
 * - One-tap triggers [SyncWorker.enqueueImmediate] with brief active feedback.
 * - Long-press opens PureMail via `QS_TILE_PREFERENCES`.
 */
class PureMailSyncTileService : TileService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var refreshJob: Job? = null
    private var syncFeedbackJob: Job? = null

    @Volatile
    private var isSyncing: Boolean = false

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onStopListening() {
        super.onStopListening()
        refreshJob?.cancel()
        refreshJob = null
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { triggerSyncWithFeedback() }
        } else {
            triggerSyncWithFeedback()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    private fun triggerSyncWithFeedback() {
        isSyncing = true
        applyPresentation(
            TilePresentation(
                state = Tile.STATE_ACTIVE,
                subtitle = TileSubtitle.Syncing,
            ),
        )

        runCatching {
            SyncWorker.enqueueImmediate(applicationContext)
        }.onFailure { err ->
            Log.w(TAG, "Failed to enqueue immediate sync from QS tile: ${err.message}", err)
        }

        syncFeedbackJob?.cancel()
        syncFeedbackJob =
            serviceScope.launch {
                delay(SYNC_FEEDBACK_DURATION_MS)
                isSyncing = false
                refreshTileState()
            }
    }

    private fun refreshTileState() {
        refreshJob?.cancel()
        refreshJob =
            serviceScope.launch {
                val app = applicationContext as? PureMailApp
                if (app == null) {
                    applyPresentation(
                        resolveTilePresentation(
                            isSyncing = isSyncing,
                            isDeviceLocked = isLocked,
                            settingsLoaded = false,
                            appLockEnabled = true,
                            unreadCount = 0,
                        ),
                    )
                    return@launch
                }

                val container = app.container
                val settingsLoaded =
                    container.settingsRepository.isLoaded.value ||
                        withTimeoutOrNull(SETTINGS_LOAD_TIMEOUT_MS) {
                            container.settingsRepository.isLoaded.first { it }
                        } == true

                val appLockEnabled = container.settingsRepository.settings.value.appLockEnabled
                val deviceLocked = isLocked

                val unreadCount =
                    if (!isSyncing && settingsLoaded && !appLockEnabled && !deviceLocked) {
                        withContext(Dispatchers.IO) {
                            runSuspendCatching {
                                if (!container.mailRepository.isBooted.value) {
                                    withTimeoutOrNull(BOOT_TIMEOUT_MS) {
                                        container.mailRepository.boot(prefetchUi = false)
                                    }
                                }
                                countInboxUnread(container.mailRepository.mailboxes.value)
                            }.getOrDefault(0)
                        }
                    } else {
                        0
                    }

                applyPresentation(
                    resolveTilePresentation(
                        isSyncing = isSyncing,
                        isDeviceLocked = deviceLocked,
                        settingsLoaded = settingsLoaded,
                        appLockEnabled = appLockEnabled,
                        unreadCount = unreadCount,
                    ),
                )
            }
    }

    private fun applyPresentation(presentation: TilePresentation) {
        val tile = qsTile ?: return
        val label = getString(R.string.qs_tile_sync_label)
        val subtitleText =
            when (val sub = presentation.subtitle) {
                TileSubtitle.Syncing -> getString(R.string.qs_tile_syncing)
                TileSubtitle.Locked -> getString(R.string.qs_tile_locked)
                TileSubtitle.AllCaughtUp -> getString(R.string.qs_tile_all_caught_up)
                is TileSubtitle.Unread -> resources.getQuantityString(R.plurals.qs_tile_unread_count, sub.count, sub.count)
            }

        tile.state = presentation.state
        tile.label = label
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = subtitleText
        }
        tile.contentDescription = "$label, $subtitleText"
        tile.updateTile()
    }

    companion object {
        private const val TAG = "PureMailSyncTile"
        private const val SETTINGS_LOAD_TIMEOUT_MS = 2_000L
        private const val BOOT_TIMEOUT_MS = 4_000L
        private const val SYNC_FEEDBACK_DURATION_MS = 1_500L

        /**
         * Asks SystemUI to refresh the tile state if the user has added it to Quick Settings.
         */
        fun requestListeningState(context: Context) {
            runCatching {
                val appContext = context.applicationContext
                requestListeningState(
                    appContext,
                    ComponentName(appContext, PureMailSyncTileService::class.java),
                )
            }.onFailure { err ->
                Log.w(TAG, "Failed to request QS tile listening state: ${err.message}")
            }
        }
    }
}

internal data class TilePresentation(
    val state: Int,
    val subtitle: TileSubtitle,
)

internal sealed interface TileSubtitle {
    data object Syncing : TileSubtitle

    data object Locked : TileSubtitle

    data object AllCaughtUp : TileSubtitle

    data class Unread(
        val count: Int,
    ) : TileSubtitle
}

internal fun countInboxUnread(mailboxes: List<Mailbox>): Int =
    mailboxes
        .asSequence()
        .filter { it.role == MailboxRole.INBOX }
        .sumOf { it.unreadCount.coerceAtLeast(0) }

internal fun resolveTilePresentation(
    isSyncing: Boolean,
    isDeviceLocked: Boolean,
    settingsLoaded: Boolean,
    appLockEnabled: Boolean,
    unreadCount: Int,
): TilePresentation {
    if (isSyncing) {
        return TilePresentation(
            state = Tile.STATE_ACTIVE,
            subtitle = TileSubtitle.Syncing,
        )
    }
    if (isDeviceLocked || !settingsLoaded || appLockEnabled) {
        return TilePresentation(
            state = Tile.STATE_INACTIVE,
            subtitle = TileSubtitle.Locked,
        )
    }
    val safeUnread = unreadCount.coerceAtLeast(0)
    return if (safeUnread > 0) {
        TilePresentation(
            state = Tile.STATE_ACTIVE,
            subtitle = TileSubtitle.Unread(safeUnread),
        )
    } else {
        TilePresentation(
            state = Tile.STATE_INACTIVE,
            subtitle = TileSubtitle.AllCaughtUp,
        )
    }
}
