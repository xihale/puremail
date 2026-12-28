package top.xihale.puremail

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okio.Path.Companion.toOkioPath
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.data.AppContainer
import top.xihale.puremail.data.DefaultAppContainer
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.data.cache.CacheManager
import top.xihale.puremail.feature.inbox.ThreadRowDisplayCache
import top.xihale.puremail.feature.inbox.clearPreviewSnippetCache
import top.xihale.puremail.feature.thread.clearHtmlWebViewPool
import top.xihale.puremail.system.PureMailShortcuts
import top.xihale.puremail.system.PureMailSyncTileService
import top.xihale.puremail.util.runSuspendCatching
import top.xihale.puremail.widget.PureMailWidgetObserver
import top.xihale.puremail.widget.PureMailWidgetUpdater
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import androidx.work.Configuration as WorkConfiguration

class PureMailApp :
    Application(),
    WorkConfiguration.Provider,
    SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    private val activeLocaleTag = MutableStateFlow("")
    private val deferredInitStarted = AtomicBoolean(false)
    private var startedActivityCount = 0
    private var isMailForegrounded = false

    fun notifyMailForegroundIfStarted() {
        if (startedActivityCount <= 0 || isMailForegrounded) return
        if (!container.mailRepository.isBooted.value) return
        isMailForegrounded = true
        container.mailRepository.onForeground()
    }

    override fun newImageLoader(context: Context): ImageLoader {
        val imageCacheDir = File(context.cacheDir, CacheManager.DIR_IMAGE_CACHE)
        return ImageLoader
            .Builder(context)
            .memoryCache {
                MemoryCache
                    .Builder()
                    .maxSizePercent(context, 0.15)
                    .build()
            }.diskCache {
                DiskCache
                    .Builder()
                    .directory(imageCacheDir.toOkioPath())
                    .maxSizeBytes(CacheManager.COIL_DISK_CACHE_MAX_BYTES)
                    .build()
            }.build()
    }

    override val workManagerConfiguration: WorkConfiguration
        get() =
            WorkConfiguration
                .Builder()
                .setMinimumLoggingLevel(if (BuildConfig.DEBUG) Log.DEBUG else Log.ERROR)
                .build()

    override fun onCreate() {
        super.onCreate()
        activeLocaleTag.value = PureMailWidgetUpdater.resolveActiveLocale(this).toLanguageTag()
        container = DefaultAppContainer(this)

        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityCreated(
                    activity: Activity,
                    savedInstanceState: Bundle?,
                ) = Unit

                override fun onActivityResumed(activity: Activity) = Unit

                override fun onActivityPaused(activity: Activity) = Unit

                override fun onActivitySaveInstanceState(
                    activity: Activity,
                    outState: Bundle,
                ) = Unit

                override fun onActivityDestroyed(activity: Activity) = Unit

                override fun onActivityStarted(activity: Activity) {
                    val wasBackgrounded = startedActivityCount == 0
                    startedActivityCount++
                    if (wasBackgrounded) {
                        val settingsLoaded = container.settingsRepository.isLoaded.value
                        val settings = container.settingsRepository.settings.value
                        if (settingsLoaded) {
                            container.appLockManager.onAppForegrounded(
                                enabled = settings.appLockEnabled,
                                timeoutSeconds = settings.appLockTimeoutSeconds,
                            )
                        }
                        if (container.mailRepository.isBooted.value) {
                            notifyMailForegroundIfStarted()
                        }
                    }
                }

                override fun onActivityStopped(activity: Activity) {
                    startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
                    if (startedActivityCount == 0 && !activity.isChangingConfigurations) {
                        isMailForegrounded = false
                        val settings = container.settingsRepository.settings.value
                        if (settings.appLockEnabled && settings.appLockTimeoutSeconds <= 0) {
                            container.appLockManager.lockNow()
                        } else {
                            container.appLockManager.onAppBackgrounded()
                        }
                        container.secretStore.clearCache()
                        container.mailRepository.onBackground()
                        container.applicationScope.launch(Dispatchers.IO) {
                            PureMailWidgetUpdater.requestUpdate(this@PureMailApp)
                        }
                    }
                }
            },
        )

        // Eagerly kickstart DataStore settings read so it overlaps with MainActivity creation
        // instead of waiting for MainActivity.onCreate's splash-screen predicate.
        // Native mail core boot is triggered by MainActivity (prefetchUi = true) or by
        // background workers/services (prefetchUi = false) so headless wakes stay lightweight.
        container.settingsRepository.settings

        // Defer clearing legacy dynamic shortcuts past the cold-start window.
        container.applicationScope.launch(Dispatchers.IO) {
            delay(1_500L)
            PureMailShortcuts.clearDynamicShortcuts(this@PureMailApp)
        }

        // Refresh Quick Settings tile subtitle only when Inbox unread sum or app-lock state changes.
        container.applicationScope.launch(Dispatchers.IO) {
            delay(1_500L)
            combine(
                container.mailRepository.isBooted,
                container.mailRepository.mailboxes
                    .map { mailboxes ->
                        mailboxes
                            .asSequence()
                            .filter { it.role == MailboxRole.INBOX }
                            .sumOf { it.unreadCount.coerceAtLeast(0) }
                    }.distinctUntilChanged(),
                container.settingsRepository.settings
                    .map { it.appLockEnabled }
                    .distinctUntilChanged(),
            ) { isBooted, inboxUnreadSum, appLockEnabled ->
                Triple(isBooted, inboxUnreadSum, appLockEnabled)
            }.distinctUntilChanged().collect { (isBooted, _, _) ->
                if (!isBooted) return@collect
                PureMailSyncTileService.requestListeningState(this@PureMailApp)
            }
        }

        // Observe settings (immediately for App Lock privacy and locale switches) and mailbox state
        // (debounced after cold-start) to keep home screen widgets accurate across all sync modes.
        PureMailWidgetObserver.start(
            scope = container.applicationScope,
            dispatcher = Dispatchers.IO,
            settingsLoaded = container.settingsRepository.isLoaded,
            settings = container.settingsRepository.settings,
            isBooted = container.mailRepository.isBooted,
            accounts = container.mailRepository.accounts,
            mailboxes = container.mailRepository.mailboxes,
            mailboxChanges = container.mailRepository.mailboxChanges,
            newMailEvents = container.mailRepository.newMailEvents,
            requestUpdate = { PureMailWidgetUpdater.requestUpdate(this@PureMailApp) },
            localeTag = activeLocaleTag,
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        activeLocaleTag.value = PureMailWidgetUpdater.resolveActiveLocale(this).toLanguageTag()
    }

    /**
     * Defers non-critical startup work (NotificationManager channels, single-mode background
     * sync/push reconciliation, and disk cache quota enforcement) off the main thread after
     * the first UI frame.
     */
    fun scheduleDeferredInit() {
        if (!deferredInitStarted.compareAndSet(false, true)) return
        container.applicationScope.launch(Dispatchers.IO) {
            // Delay non-critical WorkManager/notification/push init past the cold-start window
            // so WM-Schedulers and Room DB opening never contend with first-frame rendering.
            delay(1_500L)
            runSuspendCatching { container.notificationHelper.ensureChannels() }
            launch {
                container.mailRepository.isBooted.first { it }
                runSuspendCatching {
                    container.notificationHelper.syncAccountChannels(container.mailRepository.accounts.value)
                }
            }

            container.settingsRepository.isLoaded.first { it }
            launch {
                container.settingsRepository.settings
                    .map(SyncModeKey::from)
                    .distinctUntilChanged()
                    .collect { key ->
                        if (!key.setupGuideCompleted) return@collect
                        runSuspendCatching {
                            container.reconcileBackgroundSync(container.settingsRepository.settings.value)
                        }
                    }
            }

            // Enforce configured disk cache quotas asynchronously after startup settles.
            delay(3_000L)
            runSuspendCatching { container.cacheManager.enforceQuotas() }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            clearHtmlWebViewPool()
            ThreadRowDisplayCache.clear()
            clearPreviewSnippetCache()
            if (::container.isInitialized) {
                container.trimMemoryIfInitialized(clearAll = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            }
        }
    }

    private data class SyncModeKey(
        val setupGuideCompleted: Boolean,
        val notificationsEnabled: Boolean,
        val backgroundSyncEnabled: Boolean,
        val backgroundSyncIntervalMinutes: Int,
        val pushEnabled: Boolean,
        val pushRelayEnabled: Boolean,
        val unifiedPushEndpoint: String,
        val notificationDigestEnabled: Boolean,
        val notificationDigestHour: Int,
        val notificationDigestMinute: Int,
    ) {
        companion object {
            fun from(settings: UserSettings) =
                SyncModeKey(
                    setupGuideCompleted = settings.setupGuideCompleted,
                    notificationsEnabled = settings.notificationsEnabled,
                    backgroundSyncEnabled = settings.backgroundSyncEnabled,
                    backgroundSyncIntervalMinutes = settings.backgroundSyncIntervalMinutes,
                    pushEnabled = settings.pushEnabled,
                    pushRelayEnabled = settings.pushRelayEnabled,
                    unifiedPushEndpoint = settings.unifiedPushEndpoint,
                    notificationDigestEnabled = settings.notificationDigestEnabled,
                    notificationDigestHour = settings.notificationDigestHour,
                    notificationDigestMinute = settings.notificationDigestMinute,
                )
        }
    }
}
