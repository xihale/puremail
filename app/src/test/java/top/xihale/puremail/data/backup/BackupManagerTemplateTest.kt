package top.xihale.puremail.data.backup

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class BackupManagerTemplateTest {
    @Test
    fun exportAndImport_roundTripsGlobalAndAccountScopedTemplatesAcrossDevices() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val srcGateway = FakeMailCoreGateway(seedSampleData = true)
            val srcSecrets = InMemorySecretStore(mapOf("acc-1" to "pw-1"))
            val srcSettings = InMemorySettingsRepository(UserSettings())
            val srcRepo =
                MailRepository(
                    gateway = srcGateway,
                    secretStore = srcSecrets,
                    settingsRepository = srcSettings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = dispatcher,
                )
            srcRepo.boot()
            srcRepo.createTemplate(
                title = "Meeting Follow-Up",
                subject = "Notes from {{meeting_name}}",
                body = "Hi {{first_name}}, thanks for joining.",
                accountId = null,
            )
            srcRepo.createTemplate(
                title = "Work Receipt",
                subject = "Re: Invoice {{invoice_id}}",
                body = "Received and forwarded.",
                accountId = "acc-1",
            )

            val srcBackup =
                BackupManager(
                    mailRepository = srcRepo,
                    settingsRepository = srcSettings,
                    secretStore = srcSecrets,
                    clock = { 1_700_000_000_000L },
                    ioDispatcher = dispatcher,
                )

            val out = ByteArrayOutputStream()
            srcBackup.exportBackup(out, "passphrase-123", includeCredentials = true)
            val bytes = out.toByteArray()

            // Destination device starts empty.
            val dstGateway = FakeMailCoreGateway(seedSampleData = false)
            val dstSecrets = InMemorySecretStore()
            val dstSettings = InMemorySettingsRepository(UserSettings())
            val dstRepo =
                MailRepository(
                    gateway = dstGateway,
                    secretStore = dstSecrets,
                    settingsRepository = dstSettings,
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = dispatcher,
                )
            dstRepo.boot()

            val dstBackup =
                BackupManager(
                    mailRepository = dstRepo,
                    settingsRepository = dstSettings,
                    secretStore = dstSecrets,
                    clock = { 1_700_000_000_000L },
                    ioDispatcher = dispatcher,
                )

            dstBackup.importBackup(
                inputStream = ByteArrayInputStream(bytes),
                passphrase = "passphrase-123",
                conflictPolicy = ConflictPolicy.MERGE,
            )

            val restoredAccounts = dstRepo.accounts.value
            val restoredAcc1 = restoredAccounts.first { it.email.equals("alex@openmailbox.dev", ignoreCase = true) }
            val restoredTemplates = dstRepo.listTemplates(accountId = null)
            assertEquals(2, restoredTemplates.size)

            val globalRestored = restoredTemplates.first { it.title == "Meeting Follow-Up" }
            assertNull(globalRestored.accountId)
            assertEquals("Notes from {{meeting_name}}", globalRestored.subject)
            assertEquals("Hi {{first_name}}, thanks for joining.", globalRestored.body)

            val scopedRestored = restoredTemplates.first { it.title == "Work Receipt" }
            assertEquals(restoredAcc1.id, scopedRestored.accountId)
            assertEquals("Re: Invoice {{invoice_id}}", scopedRestored.subject)

            // Re-importing with OVERWRITE updates modified template content in place without duplicating.
            dstRepo.updateTemplate(
                id = globalRestored.id,
                title = "Meeting Follow-Up",
                subject = "Local edit",
                body = "Local body",
                accountId = null,
            )
            dstBackup.importBackup(
                inputStream = ByteArrayInputStream(bytes),
                passphrase = "passphrase-123",
                conflictPolicy = ConflictPolicy.OVERWRITE,
            )
            val afterOverwrite = dstRepo.listTemplates(accountId = null)
            assertEquals(2, afterOverwrite.size)
            val overwrittenGlobal = afterOverwrite.first { it.title == "Meeting Follow-Up" }
            assertEquals("Notes from {{meeting_name}}", overwrittenGlobal.subject)
            assertEquals("Hi {{first_name}}, thanks for joining.", overwrittenGlobal.body)
        }
}
