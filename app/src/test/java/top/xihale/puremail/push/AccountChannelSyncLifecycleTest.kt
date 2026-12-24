package top.xihale.puremail.push

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.AccountConfig
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager

class AccountChannelSyncLifecycleTest {
    @Test
    fun mailRepository_syncsAccountChannelsOnAddRenameAndRemove() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val syncedSnapshots = mutableListOf<List<Account>>()
            val upsertedAccounts = mutableListOf<Account>()
            val removedIds = mutableListOf<String>()

            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = InMemorySettingsRepository(),
                    undoManager = UndoManager(backgroundScope),
                    scope = backgroundScope,
                    onAccountsSynced = { syncedSnapshots += it },
                    onAccountUpserted = { upsertedAccounts += it },
                    onAccountRemoved = { removedIds += it },
                )

            val added =
                repo.addAccount(
                    config =
                        AccountConfig(
                            email = "work@acme.dev",
                            displayName = "Work",
                            username = "work@acme.dev",
                            imap = ServerEndpoint(host = "imap.acme.dev", port = 993, security = Security.TLS),
                            smtp = ServerEndpoint(host = "smtp.acme.dev", port = 465, security = Security.TLS),
                        ),
                    secret = "secret-token",
                    refreshAfter = true,
                    syncPushRelay = false,
                )

            assertTrue(syncedSnapshots.isNotEmpty())
            assertEquals(listOf(added.id), syncedSnapshots.last().map { it.id })
            assertEquals("Work", syncedSnapshots.last().single().displayName)

            repo.renameAccount(added.id, "Acme Work", refreshAfter = true)
            assertEquals("Acme Work", syncedSnapshots.last().single().displayName)

            repo.renameAccount(added.id, "Acme Fast", refreshAfter = false)
            assertEquals("Acme Fast", upsertedAccounts.last().displayName)

            repo.removeAccount(added.id)
            assertEquals(listOf(added.id), removedIds)
            assertTrue(syncedSnapshots.last().isEmpty())
        }
}
