package top.xihale.puremail.navigation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import top.xihale.puremail.data.BootState
import top.xihale.puremail.feature.accounts.EmailProvider
import top.xihale.puremail.feature.compose.ComposeMode
import top.xihale.puremail.feature.thread.ThreadNavQueue
import top.xihale.puremail.feature.thread.ThreadQueueItem

class PureMailNavViewModelTest {
    @Before
    fun resetLaunchStateBefore() {
        clearRouteLaunchState()
    }

    @After
    fun resetLaunchStateAfter() {
        clearRouteLaunchState()
    }

    private fun clearRouteLaunchState() {
        RouteLaunchState.pendingOAuthCallback.value = null
        RouteLaunchState.pendingOAuthProviderName = null
        RouteLaunchState.pendingOAuthReturnToCaller = false
        RouteLaunchState.pendingReauthAccountId = null
        RouteLaunchState.pendingReauthCallback.value = null
    }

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

    @Test
    fun `popTo reuses top matching entry without pushing or replacing ViewModelStoreOwner`() {
        val controller =
            PureMailBackStackController(
                initialRoutes =
                    listOf(
                        Route.AddAccount(EmailProvider.MICROSOFT.name),
                        Route.AddAccountCredentials(EmailProvider.MICROSOFT.name),
                    ),
            )
        val topEntry = controller.current
        val topOwner = controller.ownerFor(topEntry.id)
        val topVm = ViewModelProvider(topOwner)[TrackedRouteViewModel::class.java]

        assertTrue(controller.popTo { it is Route.AddAccountCredentials })
        assertEquals(2, controller.entries.size)
        assertSame(topEntry, controller.current)
        assertSame(topOwner, controller.ownerFor(controller.current.id))
        assertSame(topVm, ViewModelProvider(controller.ownerFor(controller.current.id))[TrackedRouteViewModel::class.java])
        assertFalse(topVm.cleared)
        assertNull(controller.lastTransition)
    }

    @Test
    fun `popTo brings deeper matching entry to top, preserves its ViewModelStoreOwner, and releases intermediate entries`() {
        val controller =
            PureMailBackStackController(
                initialRoutes =
                    listOf(
                        Route.Mailbox,
                        Route.AddAccount(EmailProvider.CUSTOM.name),
                        Route.AddAccountCredentials(EmailProvider.CUSTOM.name),
                        Route.Settings,
                        Route.SettingsAbout,
                    ),
            )
        val credentialsEntry = controller.entries[2]
        val settingsEntry = controller.entries[3]
        val aboutEntry = controller.entries[4]

        val credentialsOwner = controller.ownerFor(credentialsEntry.id)
        val credentialsVm = ViewModelProvider(credentialsOwner)[TrackedRouteViewModel::class.java]
        val settingsVm = ViewModelProvider(controller.ownerFor(settingsEntry.id))[TrackedRouteViewModel::class.java]
        val aboutVm = ViewModelProvider(controller.ownerFor(aboutEntry.id))[TrackedRouteViewModel::class.java]

        assertTrue(controller.popTo { it is Route.AddAccountCredentials })

        assertEquals(
            listOf(
                Route.Mailbox,
                Route.AddAccount(EmailProvider.CUSTOM.name),
                Route.AddAccountCredentials(EmailProvider.CUSTOM.name),
            ),
            controller.entries.map { it.route },
        )
        assertSame(credentialsEntry, controller.current)
        assertSame(credentialsOwner, controller.ownerFor(controller.current.id))
        assertFalse(credentialsVm.cleared)
        assertTrue(settingsVm.cleared)
        assertFalse(aboutVm.cleared)
        val transition = controller.lastTransition as? StackTransition.Pop
        assertNotNull(transition)
        assertEquals(aboutEntry.id, transition!!.from.id)
        assertEquals(credentialsEntry.id, transition.to.id)
    }

    @Test
    fun `popTo returns false and preserves stack when no matching route exists`() {
        val controller = PureMailBackStackController(initialRoutes = listOf(Route.Mailbox, Route.Settings))

        assertFalse(controller.popTo { it is Route.AddAccountCredentials })
        assertEquals(listOf(Route.Mailbox, Route.Settings), controller.entries.map { it.route })
        assertNull(controller.lastTransition)
    }

    @Test
    fun `handleOAuthCallbackAction reuses top AddAccountCredentials route for Google, Microsoft, Yahoo, and Custom Server`() {
        val providers =
            listOf(
                EmailProvider.GOOGLE.name,
                EmailProvider.MICROSOFT.name,
                "YAHOO",
                EmailProvider.CUSTOM.name,
            )

        providers.forEach { providerName ->
            clearRouteLaunchState()
            val controller =
                PureMailBackStackController(
                    initialRoutes =
                        listOf(
                            Route.AddAccount(providerName),
                            Route.AddAccountCredentials(providerName),
                        ),
                )
            val credentialsEntry = controller.current
            val owner = controller.ownerFor(credentialsEntry.id)
            val vm = ViewModelProvider(owner)[TrackedRouteViewModel::class.java]
            val callbackUrl = "top.xihale.puremail:/oauth2redirect?code=code-$providerName"

            handleOAuthCallbackAction(callbackUrl = callbackUrl, controller = controller)

            assertEquals(callbackUrl, RouteLaunchState.pendingOAuthCallback.value)
            assertEquals(2, controller.entries.size)
            assertEquals(Route.AddAccountCredentials(providerName), controller.current.route)
            assertEquals(credentialsEntry.id, controller.current.id)
            assertSame(owner, controller.ownerFor(controller.current.id))
            assertFalse(vm.cleared)

            // Pressing Back once returns directly to AddAccount with no duplicate credentials screen underneath
            controller.pop()
            assertEquals(listOf(Route.AddAccount(providerName)), controller.entries.map { it.route })
        }
    }

    @Test
    fun `handleOAuthCallbackAction pops back to deeper AddAccountCredentials route and reuses ViewModelStoreOwner`() {
        val controller =
            PureMailBackStackController(
                initialRoutes =
                    listOf(
                        Route.Mailbox,
                        Route.AddAccount(EmailProvider.MICROSOFT.name),
                        Route.AddAccountCredentials(EmailProvider.MICROSOFT.name),
                        Route.Settings,
                    ),
            )
        val credentialsEntry = controller.entries[2]
        val credentialsOwner = controller.ownerFor(credentialsEntry.id)
        val credentialsVm = ViewModelProvider(credentialsOwner)[TrackedRouteViewModel::class.java]

        handleOAuthCallbackAction(
            callbackUrl = "top.xihale.puremail:/oauth2redirect?code=ms-123",
            controller = controller,
        )

        assertEquals("top.xihale.puremail:/oauth2redirect?code=ms-123", RouteLaunchState.pendingOAuthCallback.value)
        assertEquals(
            listOf(
                Route.Mailbox,
                Route.AddAccount(EmailProvider.MICROSOFT.name),
                Route.AddAccountCredentials(EmailProvider.MICROSOFT.name),
            ),
            controller.entries.map { it.route },
        )
        assertEquals(credentialsEntry.id, controller.current.id)
        assertSame(credentialsOwner, controller.ownerFor(controller.current.id))
        assertFalse(credentialsVm.cleared)
    }

    @Test
    fun `handleOAuthCallbackAction uses pendingOAuthProviderName when no credentials route is on stack and defaults to Google when unset`() {
        val cases =
            listOf(
                EmailProvider.GOOGLE.name to EmailProvider.GOOGLE.name,
                EmailProvider.MICROSOFT.name to EmailProvider.MICROSOFT.name,
                "YAHOO" to "YAHOO",
                EmailProvider.CUSTOM.name to EmailProvider.CUSTOM.name,
                null to EmailProvider.GOOGLE.name,
                "" to EmailProvider.GOOGLE.name,
            )

        cases.forEach { (pendingProvider, expectedProvider) ->
            clearRouteLaunchState()
            RouteLaunchState.pendingOAuthProviderName = pendingProvider
            val controller = PureMailBackStackController(initialRoutes = listOf(Route.Mailbox))

            handleOAuthCallbackAction(
                callbackUrl = "top.xihale.puremail:/oauth2redirect?code=fallback",
                controller = controller,
            )

            assertEquals("top.xihale.puremail:/oauth2redirect?code=fallback", RouteLaunchState.pendingOAuthCallback.value)
            assertEquals(
                listOf(Route.Mailbox, Route.AddAccountCredentials(providerName = expectedProvider)),
                controller.entries.map { it.route },
            )
        }
    }

    @Test
    fun `handleOAuthCallbackAction preserves re-authentication routing and clears pendingOAuthProviderName`() {
        RouteLaunchState.pendingReauthAccountId = "acc-reauth-1"
        RouteLaunchState.pendingOAuthProviderName = EmailProvider.MICROSOFT.name
        val controller =
            PureMailBackStackController(
                initialRoutes = listOf(Route.Mailbox, Route.Settings, Route.SettingsAccounts),
            )

        handleOAuthCallbackAction(
            callbackUrl = "top.xihale.puremail:/oauth2redirect?code=reauth-ok",
            controller = controller,
        )

        assertNull(RouteLaunchState.pendingReauthAccountId)
        assertNull(RouteLaunchState.pendingOAuthProviderName)
        assertNull(RouteLaunchState.pendingOAuthCallback.value)
        assertEquals(
            "acc-reauth-1" to "top.xihale.puremail:/oauth2redirect?code=reauth-ok",
            RouteLaunchState.pendingReauthCallback.value,
        )
        assertEquals(
            Route.SettingsAccountDetail(accountId = "acc-reauth-1"),
            controller.current.route,
        )
    }

    @Test
    fun `SavedStateHandle restores AddAccountCredentials with non-Google provider`() {
        val savedStateHandle = SavedStateHandle()
        val vm = PureMailNavViewModel(savedStateHandle, initialRoute = Route.Onboarding)
        vm.controller.push(Route.AddAccount(EmailProvider.MICROSOFT.name))
        vm.controller.push(Route.AddAccountCredentials(EmailProvider.MICROSOFT.name))

        val serialized = savedStateHandle.get<String>(PureMailNavViewModel.KEY_BACK_STACK)
        assertNotNull(serialized)

        val restored =
            PureMailNavViewModel(
                savedStateHandle = SavedStateHandle(mapOf(PureMailNavViewModel.KEY_BACK_STACK to serialized)),
                initialRoute = Route.Onboarding,
            )
        assertEquals(
            listOf(
                Route.Onboarding,
                Route.AddAccount(EmailProvider.MICROSOFT.name),
                Route.AddAccountCredentials(EmailProvider.MICROSOFT.name),
            ),
            restored.controller.entries.map { it.route },
        )
    }

    @Test
    fun `handleOAuthCallbackAction propagates pendingOAuthReturnToCaller to pushed credentials route and clears flag`() {
        RouteLaunchState.pendingOAuthProviderName = EmailProvider.MICROSOFT.name
        RouteLaunchState.pendingOAuthReturnToCaller = true
        val controller = PureMailBackStackController(initialRoutes = listOf(Route.Onboarding))

        handleOAuthCallbackAction(
            callbackUrl = "top.xihale.puremail:/oauth2redirect?code=backup-ms",
            controller = controller,
        )

        assertFalse(RouteLaunchState.pendingOAuthReturnToCaller)
        assertEquals("top.xihale.puremail:/oauth2redirect?code=backup-ms", RouteLaunchState.pendingOAuthCallback.value)
        assertEquals(
            listOf(
                Route.Onboarding,
                Route.AddAccountCredentials(
                    providerName = EmailProvider.MICROSOFT.name,
                    returnToCaller = true,
                ),
            ),
            controller.entries.map { it.route },
        )

        // Subsequent non-backup callback does not inherit returnToCaller = true
        val nextController = PureMailBackStackController(initialRoutes = listOf(Route.Mailbox))
        RouteLaunchState.pendingOAuthProviderName = EmailProvider.GOOGLE.name
        handleOAuthCallbackAction(
            callbackUrl = "top.xihale.puremail:/oauth2redirect?code=standard-google",
            controller = nextController,
        )
        assertFalse(RouteLaunchState.pendingOAuthReturnToCaller)
        assertEquals(
            listOf(
                Route.Mailbox,
                Route.AddAccountCredentials(
                    providerName = EmailProvider.GOOGLE.name,
                    returnToCaller = false,
                ),
            ),
            nextController.entries.map { it.route },
        )
    }

    @Test
    fun `handleOAuthCallbackAction clears pendingOAuthReturnToCaller on reauth and when reusing existing credentials route`() {
        RouteLaunchState.pendingReauthAccountId = "acc-reauth-2"
        RouteLaunchState.pendingOAuthProviderName = EmailProvider.GOOGLE.name
        RouteLaunchState.pendingOAuthReturnToCaller = true
        val reauthController = PureMailBackStackController(initialRoutes = listOf(Route.Mailbox, Route.Settings))

        handleOAuthCallbackAction(
            callbackUrl = "top.xihale.puremail:/oauth2redirect?code=reauth-2",
            controller = reauthController,
        )

        assertFalse(RouteLaunchState.pendingOAuthReturnToCaller)
        assertNull(RouteLaunchState.pendingOAuthProviderName)
        assertEquals(Route.SettingsAccountDetail(accountId = "acc-reauth-2"), reauthController.current.route)

        clearRouteLaunchState()
        RouteLaunchState.pendingOAuthReturnToCaller = true
        val reuseController =
            PureMailBackStackController(
                initialRoutes =
                    listOf(
                        Route.SettingsBackup,
                        Route.AddAccountCredentials(providerName = EmailProvider.CUSTOM.name, returnToCaller = true),
                    ),
            )

        handleOAuthCallbackAction(
            callbackUrl = "top.xihale.puremail:/oauth2redirect?code=reuse-custom",
            controller = reuseController,
        )

        assertFalse(RouteLaunchState.pendingOAuthReturnToCaller)
        assertEquals(
            Route.AddAccountCredentials(providerName = EmailProvider.CUSTOM.name, returnToCaller = true),
            reuseController.current.route,
        )
    }

    @Test
    fun `SavedStateHandle restores AddAccountCredentials with returnToCaller true`() {
        val savedStateHandle = SavedStateHandle()
        val vm = PureMailNavViewModel(savedStateHandle, initialRoute = Route.Onboarding)
        vm.controller.push(
            Route.AddAccountCredentials(
                providerName = EmailProvider.CUSTOM.name,
                returnToCaller = true,
            ),
        )

        val serialized = savedStateHandle.get<String>(PureMailNavViewModel.KEY_BACK_STACK)
        assertNotNull(serialized)

        val restored =
            PureMailNavViewModel(
                savedStateHandle = SavedStateHandle(mapOf(PureMailNavViewModel.KEY_BACK_STACK to serialized)),
                initialRoute = Route.Onboarding,
            )
        assertEquals(
            listOf(
                Route.Onboarding,
                Route.AddAccountCredentials(
                    providerName = EmailProvider.CUSTOM.name,
                    returnToCaller = true,
                ),
            ),
            restored.controller.entries.map { it.route },
        )
    }
}
