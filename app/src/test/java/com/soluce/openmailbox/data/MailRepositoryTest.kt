package com.soluce.openmailbox.data

import app.cash.turbine.test
import com.soluce.openmailbox.core.Account
import com.soluce.openmailbox.core.AccountConfig
import com.soluce.openmailbox.core.CoreEvent
import com.soluce.openmailbox.core.Destination
import com.soluce.openmailbox.core.FakeMailCoreGateway
import com.soluce.openmailbox.core.MailCoreGateway
import com.soluce.openmailbox.core.Security
import com.soluce.openmailbox.core.ServerEndpoint
import com.soluce.openmailbox.core.SyncStatus
import com.soluce.openmailbox.core.ThreadScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MailRepositoryTest {

    @Test
    fun `boot loads accounts, unlocks stored secrets, and flags missing secrets`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val secrets = InMemorySecretStore(mapOf("acc-1" to "secret-1", "acc-1-smtp" to "smtp-1"))
        val settings = InMemorySettingsRepository()
        val undo = UndoManager(backgroundScope)
        val repo = MailRepository(gateway, secrets, settings, undo, backgroundScope)

        repo.boot()
        runCurrent()

        assertTrue(repo.isBooted.value)
        assertEquals(2, repo.accounts.value.size)
        assertTrue(repo.mailboxes.value.isNotEmpty())
        assertEquals("secret-1", gateway.unlockedAccounts["acc-1"])
        assertEquals("smtp-1", gateway.unlockedSmtp["acc-1"])
        assertEquals(setOf("acc-2"), repo.authRequiredAccountIds.value)
    }

    @Test
    fun `core events update sync state, rotate OAuth secret, and emit errors`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val secrets = InMemorySecretStore()
        val settings = InMemorySettingsRepository()
        val undo = UndoManager(backgroundScope)
        val repo = MailRepository(gateway, secrets, settings, undo, backgroundScope)

        repo.boot()
        runCurrent()

        gateway.emitEvent(CoreEvent.SyncState("acc-1", SyncStatus.Syncing))
        gateway.emitEvent(CoreEvent.SecretChanged("acc-2", "rotated-oauth-token"))
        runCurrent()

        assertEquals(SyncStatus.Syncing, repo.syncStates.value["acc-1"])
        assertEquals("rotated-oauth-token", secrets.getAccountSecret("acc-2"))
        assertFalse("acc-2" in repo.authRequiredAccountIds.value)

        repo.lastError.test {
            gateway.emitEvent(CoreEvent.OpFailed("acc-1", "IMAP timeout"))
            runCurrent()
            assertEquals("IMAP timeout", awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `addAccount persists secrets and removeAccount cleans them up`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = false)
        val secrets = InMemorySecretStore()
        val settings = InMemorySettingsRepository()
        val undo = UndoManager(backgroundScope)
        val repo = MailRepository(gateway, secrets, settings, undo, backgroundScope)

        repo.boot()
        runCurrent()

        val added = repo.addAccount(
            config = AccountConfig(
                email = "test@example.com",
                displayName = "Test User",
                username = "test@example.com",
                imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
                smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
            ),
            secret = "imap-pass",
            smtpSecret = "smtp-pass",
        )

        assertEquals("imap-pass", secrets.getAccountSecret(added.id))
        assertEquals("smtp-pass", secrets.getSmtpSecret(added.id))
        assertEquals(1, repo.accounts.value.size)

        repo.removeAccount(added.id)
        assertNull(secrets.getAccountSecret(added.id))
        assertNull(secrets.getSmtpSecret(added.id))
        assertTrue(repo.accounts.value.isEmpty())
    }

    @Test
    fun `moveThreadWithUndo moves thread and restores it when undone`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val secrets = InMemorySecretStore(mapOf("acc-1" to "s1", "acc-2" to "s2"))
        val settings = InMemorySettingsRepository()
        val undo = UndoManager(backgroundScope)
        val repo = MailRepository(gateway, secrets, settings, undo, backgroundScope)

        repo.boot()
        runCurrent()

        val initialInbox = repo.listThreads(ThreadScope.Mailbox("1")).threads
        val targetThread = initialInbox.first()

        repo.moveThreadWithUndo(
            mailboxId = "1",
            threadId = targetThread.threadId,
            destination = Destination.Archive,
        )

        assertNotNull(undo.activeEntry.value)
        val afterMove = repo.listThreads(ThreadScope.Mailbox("1")).threads
        assertFalse(afterMove.any { it.threadId == targetThread.threadId })

        assertTrue(undo.undo())
        val afterUndo = repo.listThreads(ThreadScope.Mailbox("1")).threads
        assertTrue(afterUndo.any { it.threadId == targetThread.threadId })
    }

    @Test
    fun `boot is idempotent across concurrent and repeated calls`() = runTest {
        val delegate = FakeMailCoreGateway(seedSampleData = true)
        val listAccountsCalls = AtomicInteger(0)
        val unlockCalls = AtomicInteger(0)
        val countingGateway = object : MailCoreGateway by delegate {
            override suspend fun listAccounts(): List<Account> {
                listAccountsCalls.incrementAndGet()
                return delegate.listAccounts()
            }

            override fun unlockAccount(accountId: String, secret: String) {
                unlockCalls.incrementAndGet()
                delegate.unlockAccount(accountId, secret)
            }
        }
        val secrets = InMemorySecretStore(mapOf("acc-1" to "secret-1", "acc-2" to "secret-2"))
        val settings = InMemorySettingsRepository()
        val undo = UndoManager(backgroundScope)
        val repo = MailRepository(countingGateway, secrets, settings, undo, backgroundScope)

        listOf(
            async { repo.boot() },
            async { repo.boot() },
            async { repo.boot() },
        ).awaitAll()
        repo.boot()
        runCurrent()

        assertTrue(repo.isBooted.value)
        assertEquals(1, listAccountsCalls.get())
        assertEquals(2, unlockCalls.get())
    }

    @Test
    fun `MailboxesChanged emits affected mailbox IDs on mailboxChanges`() = runTest {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val repo = MailRepository(
            gateway = gateway,
            secretStore = InMemorySecretStore(),
            settingsRepository = InMemorySettingsRepository(),
            undoManager = UndoManager(backgroundScope),
            scope = backgroundScope,
        )
        repo.boot()
        runCurrent()

        repo.mailboxChanges.test {
            gateway.emitEvent(CoreEvent.MailboxesChanged(listOf("2", "4")))
            runCurrent()
            assertEquals(setOf("2", "4"), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }
}
