package com.soluce.openmailbox.feature.inbox

import com.soluce.openmailbox.core.FakeMailCoreGateway
import com.soluce.openmailbox.data.InMemorySecretStore
import com.soluce.openmailbox.data.InMemorySettingsRepository
import com.soluce.openmailbox.data.MailRepository
import com.soluce.openmailbox.data.UndoManager
import com.soluce.openmailbox.feature.thread.ThreadViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ThreadViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun createRepo(
        testScope: kotlinx.coroutines.CoroutineScope,
    ): Pair<InMemorySettingsRepository, MailRepository> {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val undoManager = UndoManager(scope = testScope, defaultHoldMs = 5_000L)
        val repo = MailRepository(
            gateway = gateway,
            secretStore = InMemorySecretStore(),
            settingsRepository = settings,
            undoManager = undoManager,
            scope = testScope,
        )
        return settings to repo
    }

    @Test
    fun loadsThreadEmailsAndBodiesAndAllowsRemoteImages() = runTest {
        val (settings, repo) = createRepo(backgroundScope)
        repo.boot()

        val vm = ThreadViewModel(repo, settings, threadId = "201", mailboxId = "1")
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.isLoading)
        assertEquals(2, state.emails.size)
        assertTrue("101" in state.expandedEmailIds)
        assertTrue("102" in state.expandedEmailIds)
        assertNotNull(state.bodies["101"])
        assertTrue(state.bodies["101"]!!.hasRemoteContent)

        vm.allowRemoteImages("101")
        assertTrue("101" in vm.uiState.value.remoteImagesAllowedIds)

        vm.toggleExpand("101")
        assertFalse("101" in vm.uiState.value.expandedEmailIds)
    }

    @Test
    fun unsubscribeAndCalendarInviteAndReminderPersist() = runTest {
        val (settings, repo) = createRepo(backgroundScope)
        repo.boot()

        // Thread 203 has List-Unsubscribe
        val unsubVm = ThreadViewModel(repo, settings, threadId = "203", mailboxId = "1")
        advanceUntilIdle()
        unsubVm.unsubscribe("104")
        advanceUntilIdle()
        assertTrue("104" in unsubVm.uiState.value.unsubscribedEmailIds)

        // Thread 204 has calendar invite
        val calVm = ThreadViewModel(repo, settings, threadId = "204", mailboxId = "11")
        advanceUntilIdle()
        calVm.answerCalendarInvite("105", "ACCEPTED")
        advanceUntilIdle()
        assertEquals("ACCEPTED", settings.settings.value.inviteAnswers["105"])

        val targetTime = 1_800_000_000_000.0
        calVm.setReminder(targetTime)
        advanceUntilIdle()
        assertEquals(targetTime, calVm.uiState.value.reminder.remindAt)

        calVm.clearReminder()
        advanceUntilIdle()
        assertEquals(null, calVm.uiState.value.reminder.remindAt)
    }
}
