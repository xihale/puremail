package top.xihale.puremail.navigation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.data.BootState
import top.xihale.puremail.feature.compose.ComposeMode
import top.xihale.puremail.feature.thread.ThreadNavQueue
import top.xihale.puremail.feature.thread.ThreadQueueItem

class PureMailNavViewModelTest {
    class TrackedRouteViewModel : ViewModel() {
        var cleared = false
            private set

        override fun onCleared() {
            cleared = true
        }
    }

    @Test
    fun `back stack and per-route ViewModelStoreOwners are retained until ViewModel onCleared`() {
        val savedStateHandle = SavedStateHandle()
        val activityStore = ViewModelStore()
        val factory =
            viewModelFactory {
                initializer {
                    PureMailNavViewModel(savedStateHandle, initialRoute = Route.Mailbox)
                }
            }

        val navViewModel = ViewModelProvider(activityStore, factory)[PureMailNavViewModel::class.java]
        val controller = navViewModel.controller

        val composeRoute =
            Route.Compose(
                mode = ComposeMode.NEW.name,
                accountId = "acc-1",
                prefillSubject = "Draft subject",
                prefillBody = "Draft body",
            )
        controller.push(composeRoute)

        val mailboxEntry = controller.entries[0]
        val composeEntry = controller.entries[1]

        val mailboxOwner = controller.ownerFor(mailboxEntry.id)
        val composeOwner = controller.ownerFor(composeEntry.id)

        val composeVm = ViewModelProvider(composeOwner)[TrackedRouteViewModel::class.java]
        val mailboxVm = ViewModelProvider(mailboxOwner)[TrackedRouteViewModel::class.java]

        // Same owners and ViewModel instances stay alive across re-lookups (config change / overlay)
        assertSame(composeOwner, controller.ownerFor(composeEntry.id))
        assertSame(composeVm, ViewModelProvider(controller.ownerFor(composeEntry.id))[TrackedRouteViewModel::class.java])
        assertFalse(composeVm.cleared)
        assertFalse(mailboxVm.cleared)

        // Clearing the Activity ViewModelStore triggers PureMailNavViewModel.onCleared() -> clearAll()
        activityStore.clear()
        assertTrue(composeVm.cleared)
        assertTrue(mailboxVm.cleared)
        assertTrue(controller.viewModelStores.isEmpty())
    }

    @Test
    fun `SavedStateHandle serializes and restores complex Route hierarchy after process death`() {
        val savedStateHandle = SavedStateHandle()
        val firstVm =
            PureMailNavViewModel(
                savedStateHandle = savedStateHandle,
                initialRoute = Route.Mailbox,
            )

        val threadRoute = Route.Thread(threadId = "thr-42", mailboxId = "mb-1")
        val composeRoute =
            Route.Compose(
                mode = ComposeMode.REPLY.name,
                accountId = "acc-1",
                replyToEmailId = "msg-99",
                threadId = "thr-42",
                mailboxId = "mb-1",
                prefillSubject = "Re: Hello",
                prefillBody = "Unsaved body",
            )
        firstVm.controller.push(threadRoute)
        firstVm.controller.push(composeRoute)

        val serialized = savedStateHandle.get<String>(PureMailNavViewModel.KEY_BACK_STACK)
        assertNotNull(serialized)

        // Simulate process death by recreating PureMailNavViewModel from the persisted SavedStateHandle
        val restoredHandle = SavedStateHandle(mapOf(PureMailNavViewModel.KEY_BACK_STACK to serialized))
        val restoredVm =
            PureMailNavViewModel(
                savedStateHandle = restoredHandle,
                initialRoute = Route.Onboarding,
            )

        assertEquals(
            listOf(Route.Mailbox, threadRoute, composeRoute),
            restoredVm.controller.entries.map { it.route },
        )
        assertEquals(composeRoute, restoredVm.controller.current.route)
        assertEquals(threadRoute, restoredVm.controller.previous?.route)
    }

    @Test
    fun `pop and reset update SavedStateHandle`() {
        val savedStateHandle = SavedStateHandle()
        val vm = PureMailNavViewModel(savedStateHandle, initialRoute = Route.Mailbox)

        vm.controller.push(Route.Settings)
        vm.controller.push(Route.SettingsSecurity)
        vm.controller.pop()

        val afterPop =
            PureMailNavViewModel(
                savedStateHandle =
                    SavedStateHandle(
                        mapOf(PureMailNavViewModel.KEY_BACK_STACK to savedStateHandle.get<String>(PureMailNavViewModel.KEY_BACK_STACK)),
                    ),
                initialRoute = Route.Onboarding,
            )
        assertEquals(listOf(Route.Mailbox, Route.Settings), afterPop.controller.entries.map { it.route })

        vm.controller.reset(Route.Onboarding)
        val afterReset =
            PureMailNavViewModel(
                savedStateHandle =
                    SavedStateHandle(
                        mapOf(PureMailNavViewModel.KEY_BACK_STACK to savedStateHandle.get<String>(PureMailNavViewModel.KEY_BACK_STACK)),
                    ),
                initialRoute = Route.Mailbox,
            )
        assertEquals(listOf(Route.Onboarding), afterReset.controller.entries.map { it.route })
    }

    @Test
    fun `malformed SavedStateHandle payload falls back to initialRoute`() {
        val corruptedHandle =
            SavedStateHandle(
                mapOf(PureMailNavViewModel.KEY_BACK_STACK to "{not valid json"),
            )
        val vm = PureMailNavViewModel(corruptedHandle, initialRoute = Route.Mailbox)
        assertEquals(listOf(Route.Mailbox), vm.controller.entries.map { it.route })
    }

    @Test
    fun `window host mount and overlay helpers preserve fail-closed cold start and overlay after first unlock`() {
        // Before settings load: never mount content or show overlay
        assertFalse(shouldMountProtectedContent(settingsLoaded = false, appLockEnabled = false, isLocked = false, hasUnlockedOnce = false))
        assertFalse(shouldMountProtectedContent(settingsLoaded = false, appLockEnabled = true, isLocked = true, hasUnlockedOnce = true))
        assertFalse(shouldShowAppLockOverlay(settingsLoaded = false, appLockEnabled = true, isLocked = true))

        // Cold start with App Lock enabled, before first unlock: do NOT mount content, DO show overlay
        assertFalse(shouldMountProtectedContent(settingsLoaded = true, appLockEnabled = true, isLocked = true, hasUnlockedOnce = false))
        assertTrue(shouldShowAppLockOverlay(settingsLoaded = true, appLockEnabled = true, isLocked = true))

        // After first unlock, unlocked: mount content, hide overlay
        assertTrue(shouldMountProtectedContent(settingsLoaded = true, appLockEnabled = true, isLocked = false, hasUnlockedOnce = true))
        assertFalse(shouldShowAppLockOverlay(settingsLoaded = true, appLockEnabled = true, isLocked = false))

        // After first unlock, re-locked via timeout: KEEP content mounted behind opaque overlay
        assertTrue(shouldMountProtectedContent(settingsLoaded = true, appLockEnabled = true, isLocked = true, hasUnlockedOnce = true))
        assertTrue(shouldShowAppLockOverlay(settingsLoaded = true, appLockEnabled = true, isLocked = true))

        // App Lock disabled: mount content, hide overlay
        assertTrue(shouldMountProtectedContent(settingsLoaded = true, appLockEnabled = false, isLocked = false, hasUnlockedOnce = false))
        assertFalse(shouldShowAppLockOverlay(settingsLoaded = true, appLockEnabled = false, isLocked = true))
    }

    @Test
    fun `shouldReportDrawn reports drawn on Ready and Failed boot states once settings are loaded`() {
        assertFalse(shouldReportDrawn(BootState.Loading, settingsLoaded = false))
        assertFalse(shouldReportDrawn(BootState.Loading, settingsLoaded = true))
        assertFalse(shouldReportDrawn(BootState.Ready, settingsLoaded = false))
        assertFalse(shouldReportDrawn(BootState.Failed("disk error"), settingsLoaded = false))

        assertTrue(shouldReportDrawn(BootState.Ready, settingsLoaded = true))
        assertTrue(shouldReportDrawn(BootState.Failed("disk error"), settingsLoaded = true))
    }

    @Test
    fun `RouteLaunchState registers and retrieves ThreadNavQueue by id and ignores unknown ids`() {
        val queue =
            ThreadNavQueue(
                items =
                    listOf(
                        ThreadQueueItem("t-1", "mb-1"),
                        ThreadQueueItem("t-2", "mb-1"),
                    ),
                initialIndex = 1,
            )
        val queueId = RouteLaunchState.registerThreadQueue(queue)
        assertEquals(queue, RouteLaunchState.getThreadQueue(queueId))
        assertEquals(null, RouteLaunchState.getThreadQueue(null))
        assertEquals(null, RouteLaunchState.getThreadQueue("non-existent-queue"))
    }
}
