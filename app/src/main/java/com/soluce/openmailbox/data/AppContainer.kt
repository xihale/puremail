package com.soluce.openmailbox.data

import android.content.Context
import com.soluce.openmailbox.core.FakeMailCoreGateway
import com.soluce.openmailbox.core.MailCoreGateway
import com.soluce.openmailbox.core.NativeMailCoreGateway
import com.soluce.openmailbox.push.NotificationHelper
import com.soluce.openmailbox.push.SyncScheduler
import com.soluce.openmailbox.security.AppLockManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/**
 * Manual dependency injection container for the application.
 * Keeps incremental builds fast and makes ViewModel / Repository testing trivial.
 */
interface AppContainer {
    val applicationScope: CoroutineScope
    val gateway: MailCoreGateway
    val secretStore: SecretStore
    val settingsRepository: SettingsRepository
    val undoManager: UndoManager
    val mailRepository: MailRepository
    val notificationHelper: NotificationHelper
    val syncScheduler: SyncScheduler
    val appLockManager: AppLockManager
}

class DefaultAppContainer(context: Context) : AppContainer {

    private val appContext = context.applicationContext

    override val applicationScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val gateway: MailCoreGateway by lazy {
        val dataDir = File(appContext.filesDir, "mail-core").apply { mkdirs() }
        runCatching {
            NativeMailCoreGateway.open(dataDir.absolutePath)
        }.getOrElse {
            // Fallback for emulators/environments missing the compiled native ABI .so
            FakeMailCoreGateway(seedSampleData = false)
        }
    }

    override val secretStore: SecretStore by lazy {
        AndroidKeystoreSecretStore(appContext)
    }

    override val settingsRepository: SettingsRepository by lazy {
        DataStoreSettingsRepository(appContext, applicationScope)
    }

    override val undoManager: UndoManager by lazy {
        UndoManager(applicationScope)
    }

    override val mailRepository: MailRepository by lazy {
        MailRepository(
            gateway = gateway,
            secretStore = secretStore,
            settingsRepository = settingsRepository,
            undoManager = undoManager,
            scope = applicationScope,
        )
    }

    override val notificationHelper: NotificationHelper by lazy {
        NotificationHelper(appContext)
    }

    override val syncScheduler: SyncScheduler by lazy {
        SyncScheduler(appContext)
    }

    override val appLockManager: AppLockManager by lazy {
        AppLockManager()
    }
}
