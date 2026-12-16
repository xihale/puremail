package com.soluce.openmailbox.data

import app.cash.turbine.test
import com.soluce.openmailbox.core.AccountConfig
import com.soluce.openmailbox.core.CoreEvent
import com.soluce.openmailbox.core.Destination
import com.soluce.openmailbox.core.FakeMailCoreGateway
import com.soluce.openmailbox.core.Security
import com.soluce.openmailbox.core.ServerEndpoint
import com.soluce.openmailbox.core.SyncStatus
import com.soluce.openmailbox.core.ThreadScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
}
