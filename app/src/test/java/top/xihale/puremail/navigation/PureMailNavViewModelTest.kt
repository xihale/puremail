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
import top.xihale.puremail.core.Category
import top.xihale.puremail.data.BootState
import top.xihale.puremail.feature.accounts.EmailProvider
import top.xihale.puremail.feature.compose.ComposeMode
import top.xihale.puremail.feature.inbox.DetailPaneTarget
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
    fun `resolveTwoPaneStackLayout pairs Mailbox with Thread or BurstDigest only when two-pane is active and no non-detail overlay is on top`() {
        val threadRoute = Route.Thread(threadId = "thr-1", mailboxId = "mb-1")
        val burstRoute =
            Route.BurstDigest(
                bundleId = "bundle-1",
                streamKey = "promo:news",
                streamLabel = "News",
                accountId = "acc-1",
                mailboxId = "mb-1",
                windowStart = 100.0,
                windowEnd = 200.0,
                categoryName = Category.PROMOTIONS.name,
            )

        // Mailbox alone on wide screen -> two-pane layout with null detail (empty placeholder)
        val mailboxOnly = listOf(BackStackEntry(route = Route.Mailbox))
        val mailboxLayout = resolveTwoPaneStackLayout(mailboxOnly, isTwoPane = true)
        assertNotNull(mailboxLayout)
        assertEquals(Route.Mailbox, mailboxLayout!!.masterEntry.route)
        assertNull(mailboxLayout.detailEntry)
        assertNull(mailboxLayout.rootDetailEntry)
        assertFalse(mailboxLayout.isDirectMailboxDetail)
        assertNull(resolveTwoPaneStackLayout(mailboxOnly, isTwoPane = false))

        // [Mailbox, Thread] -> paired on wide screen as direct mailbox detail, single-pane on compact screen
        val withThread = listOf(BackStackEntry(route = Route.Mailbox), BackStackEntry(route = threadRoute))
        val threadLayout = resolveTwoPaneStackLayout(withThread, isTwoPane = true)
        assertNotNull(threadLayout)
        assertEquals(Route.Mailbox, threadLayout!!.masterEntry.route)
        assertEquals(threadRoute, threadLayout.detailEntry?.route)
        assertEquals(threadRoute, threadLayout.rootDetailEntry?.route)
        assertTrue(threadLayout.isDirectMailboxDetail)
        assertNull(resolveTwoPaneStackLayout(withThread, isTwoPane = false))

        // [Mailbox, BurstDigest] -> paired on wide screen as direct mailbox detail
        val withBurst = listOf(BackStackEntry(route = Route.Mailbox), BackStackEntry(route = burstRoute))
        val burstLayout = resolveTwoPaneStackLayout(withBurst, isTwoPane = true)
        assertNotNull(burstLayout)
        assertEquals(burstRoute, burstLayout!!.detailEntry?.route)
        assertEquals(burstRoute, burstLayout.rootDetailEntry?.route)
        assertTrue(burstLayout.isDirectMailboxDetail)

        // [Mailbox, BurstDigest, Thread] -> paired on wide screen, but Thread is nested (not direct mailbox detail)
        val withNestedThread = withBurst + BackStackEntry(route = threadRoute)
        val nestedLayout = resolveTwoPaneStackLayout(withNestedThread, isTwoPane = true)
        assertNotNull(nestedLayout)
        assertEquals(Route.Mailbox, nestedLayout!!.masterEntry.route)
        assertEquals(threadRoute, nestedLayout.detailEntry?.route)
        assertEquals(burstRoute, nestedLayout.previousDetailEntry?.route)
        assertEquals(burstRoute, nestedLayout.rootDetailEntry?.route)
        assertFalse(nestedLayout.isDirectMailboxDetail)

        // Non-detail overlays above Mailbox (Settings, Compose, Search, Search -> Thread) fall back to single-pane
        val withSettings = withThread + BackStackEntry(route = Route.Settings)
        val withCompose = withThread + BackStackEntry(route = Route.Compose(accountId = "acc-1"))
        val withSearch = listOf(BackStackEntry(route = Route.Mailbox), BackStackEntry(route = Route.Search(mailboxId = "mb-1")))
        val withSearchThread = withSearch + BackStackEntry(route = threadRoute)
        assertNull(resolveTwoPaneStackLayout(withSettings, isTwoPane = true))
        assertNull(resolveTwoPaneStackLayout(withCompose, isTwoPane = true))
        assertNull(resolveTwoPaneStackLayout(withSearch, isTwoPane = true))
        assertNull(resolveTwoPaneStackLayout(withSearchThread, isTwoPane = true))
    }

    @Test
    fun `openDetailAboveMailbox replaces active detail, releases its ViewModelStoreOwner, and guards duplicate opens`() {
        val controller = PureMailBackStackController(initialRoutes = listOf(Route.Mailbox))
        val mailboxEntry = controller.entries.first()
        val mailboxVm = ViewModelProvider(controller.ownerFor(mailboxEntry.id))[TrackedRouteViewModel::class.java]

        val firstThread = Route.Thread(threadId = "thr-1", mailboxId = "mb-1")
        controller.openDetailAboveMailbox(firstThread, animate = false)
        assertEquals(listOf(Route.Mailbox, firstThread), controller.entries.map { it.route })
        val firstEntry = controller.current
        val firstVm = ViewModelProvider(controller.ownerFor(firstEntry.id))[TrackedRouteViewModel::class.java]
        assertNull(controller.lastTransition)

        // Duplicate open is a no-op and preserves existing entry + ViewModel
        controller.openDetailAboveMailbox(firstThread, animate = false)
        assertSame(firstEntry, controller.current)
        assertFalse(firstVm.cleared)

        // Replacing with another detail clears the previous detail entry without touching Mailbox
        val secondThread = Route.Thread(threadId = "thr-2", mailboxId = "mb-1")
        controller.openDetailAboveMailbox(secondThread, animate = false)
        assertEquals(listOf(Route.Mailbox, secondThread), controller.entries.map { it.route })
        assertSame(mailboxEntry, controller.entries.first())
        assertFalse(mailboxVm.cleared)
        assertTrue(firstVm.cleared)
        assertEquals(listOf(firstEntry.id), controller.drainReleasedEntryIds())
        assertTrue(controller.drainReleasedEntryIds().isEmpty())
    }

    @Test
    fun `clearDetailAboveMailbox pops detail routes and preserves non-detail overlays`() {
        val threadRoute = Route.Thread(threadId = "thr-1", mailboxId = "mb-1")
        val controller = PureMailBackStackController(initialRoutes = listOf(Route.Mailbox, threadRoute))
        val detailEntry = controller.current
        val detailVm = ViewModelProvider(controller.ownerFor(detailEntry.id))[TrackedRouteViewModel::class.java]

        assertTrue(controller.clearDetailAboveMailbox(animate = false))
        assertEquals(listOf(Route.Mailbox), controller.entries.map { it.route })
        assertTrue(detailVm.cleared)
        assertEquals(listOf(detailEntry.id), controller.drainReleasedEntryIds())

        // Clearing again when no detail is open returns false
        assertFalse(controller.clearDetailAboveMailbox(animate = false))

        // Non-detail overlay like Settings is not cleared by clearDetailAboveMailbox
        controller.push(Route.Settings)
        assertFalse(controller.clearDetailAboveMailbox(animate = false))
        assertEquals(listOf(Route.Mailbox, Route.Settings), controller.entries.map { it.route })
    }

    @Test
    fun `openDetailRoute and openSearchResultThread maintain unified back stack across wide and compact modes`() {
        val threadA = Route.Thread(threadId = "thr-a", mailboxId = "mb-1")
        val threadB = Route.Thread(threadId = "thr-b", mailboxId = "mb-1")
        val burst =
            Route.BurstDigest(
                bundleId = "b-1",
                streamKey = "updates:billing",
                streamLabel = "Billing",
                accountId = "acc-1",
                mailboxId = "mb-1",
                windowStart = 10.0,
                windowEnd = 20.0,
            )

        // Wide screen: opening detail replaces existing detail without animation
        val wideController = PureMailBackStackController(initialRoutes = listOf(Route.Mailbox))
        openDetailRoute(wideController, threadA, isTwoPane = true)
        assertEquals(listOf(Route.Mailbox, threadA), wideController.entries.map { it.route })
        assertNull(wideController.lastTransition)

        openDetailRoute(wideController, burst, isTwoPane = true)
        assertEquals(listOf(Route.Mailbox, burst), wideController.entries.map { it.route })
        assertNull(wideController.lastTransition)

        // Wide screen search -> thread pushes Thread above Search and preserves Search entry + ViewModelStoreOwner
        wideController.push(Route.Search(mailboxId = "mb-1"))
        val searchEntry = wideController.current
        val searchOwner = wideController.ownerFor(searchEntry.id)
        val searchVm = ViewModelProvider(searchOwner)[TrackedRouteViewModel::class.java]
        openSearchResultThread(wideController, threadB)
        assertEquals(
            listOf(Route.Mailbox, burst, Route.Search(mailboxId = "mb-1"), threadB),
            wideController.entries.map { it.route },
        )
        assertNull(resolveTwoPaneStackLayout(wideController.entries, isTwoPane = true))
        assertFalse(searchVm.cleared)
        wideController.pop()
        assertSame(searchEntry, wideController.current)
        assertSame(searchOwner, wideController.ownerFor(wideController.current.id))
        assertFalse(searchVm.cleared)

        // Compact screen search -> thread keeps Search below Thread so Back returns to Search
        val compactController = PureMailBackStackController(initialRoutes = listOf(Route.Mailbox, Route.Search(mailboxId = "mb-1")))
        openSearchResultThread(compactController, threadB)
        assertEquals(
            listOf(Route.Mailbox, Route.Search(mailboxId = "mb-1"), threadB),
            compactController.entries.map { it.route },
        )
        compactController.pop()
        assertEquals(Route.Search(mailboxId = "mb-1"), compactController.current.route)
    }

    @Test
    fun `resolveActiveMailboxDetailTarget and isDirectMailboxDetailEntry scope mailbox ownership to direct children`() {
        val mailboxEntry = BackStackEntry(route = Route.Mailbox)
        val threadRoute = Route.Thread(threadId = "thr-1", mailboxId = "mb-1")
        val threadEntry = BackStackEntry(route = threadRoute)
        val burstRoute =
            Route.BurstDigest(
                bundleId = "bundle-1",
                streamKey = "promo:news",
                streamLabel = "News",
                accountId = "acc-1",
                mailboxId = "mb-1",
                windowStart = 100.0,
                windowEnd = 200.0,
                categoryName = Category.PROMOTIONS.name,
            )
        val burstEntry = BackStackEntry(route = burstRoute)

        // Direct Thread child -> MailboxScreen receives DetailPaneTarget.Thread and entry is direct
        val directThreadLayout = resolveTwoPaneStackLayout(listOf(mailboxEntry, threadEntry), isTwoPane = true)!!
        assertEquals(
            DetailPaneTarget.Thread(threadId = "thr-1", mailboxId = "mb-1"),
            resolveActiveMailboxDetailTarget(directThreadLayout),
        )
        assertTrue(isDirectMailboxDetailEntry(threadEntry, directThreadLayout, detailTransition = null))

        // Direct BurstDigest child -> MailboxScreen receives DetailPaneTarget.Burst and entry is direct
        val directBurstLayout = resolveTwoPaneStackLayout(listOf(mailboxEntry, burstEntry), isTwoPane = true)!!
        assertEquals(burstRoute.toDetailPaneTarget(), resolveActiveMailboxDetailTarget(directBurstLayout))
        assertTrue(isDirectMailboxDetailEntry(burstEntry, directBurstLayout, detailTransition = null))

        // Nested Thread above BurstDigest -> MailboxScreen keeps Burst target; Burst is direct, Thread is not
        val nestedLayout = resolveTwoPaneStackLayout(listOf(mailboxEntry, burstEntry, threadEntry), isTwoPane = true)!!
        assertEquals(burstRoute.toDetailPaneTarget(), resolveActiveMailboxDetailTarget(nestedLayout))
        assertTrue(isDirectMailboxDetailEntry(burstEntry, nestedLayout, detailTransition = null))
        assertFalse(isDirectMailboxDetailEntry(threadEntry, nestedLayout, detailTransition = null))

        // Animated pop from nested Thread back to BurstDigest keeps Thread non-direct and Burst direct
        val popToBurst = StackTransition.Pop(from = threadEntry, to = burstEntry)
        assertFalse(isDirectMailboxDetailEntry(threadEntry, directBurstLayout, detailTransition = popToBurst))
        assertTrue(isDirectMailboxDetailEntry(burstEntry, directBurstLayout, detailTransition = popToBurst))

        // Animated pop from direct Thread back to Mailbox keeps Thread direct during exit transition
        val mailboxOnlyLayout = resolveTwoPaneStackLayout(listOf(mailboxEntry), isTwoPane = true)!!
        val popToMailbox = StackTransition.Pop(from = threadEntry, to = mailboxEntry)
        assertTrue(isDirectMailboxDetailEntry(threadEntry, mailboxOnlyLayout, detailTransition = popToMailbox))
    }

    @Test
    fun `reconcileDirectMailboxDetailThread and clearDirectMailboxDetail act on direct mailbox details and preserve Search and BurstDigest parents`() {
        val threadA = Route.Thread(threadId = "thr-a", mailboxId = "mb-1")
        val threadB = Route.Thread(threadId = "thr-b", mailboxId = "mb-1")
        val burst =
            Route.BurstDigest(
                bundleId = "b-1",
                streamKey = "updates:billing",
                streamLabel = "Billing",
                accountId = "acc-1",
                mailboxId = "mb-1",
                windowStart = 10.0,
                windowEnd = 20.0,
            )

        // Direct [Mailbox, Thread] -> reconcile advances to next thread or clears to Mailbox
        val directThreadController = PureMailBackStackController(initialRoutes = listOf(Route.Mailbox, threadA))
        assertTrue(
            reconcileDirectMailboxDetailThread(
                controller = directThreadController,
                nextItem = ThreadQueueItem(threadId = "thr-b", mailboxId = "mb-1"),
            ),
        )
        assertEquals(listOf(Route.Mailbox, threadB), directThreadController.entries.map { it.route })
        assertTrue(reconcileDirectMailboxDetailThread(controller = directThreadController, nextItem = null))
        assertEquals(listOf(Route.Mailbox), directThreadController.entries.map { it.route })

        // Direct [Mailbox, BurstDigest] -> clearDirectMailboxDetail clears BurstDigest, but thread reconciliation is a no-op
        val directBurstController = PureMailBackStackController(initialRoutes = listOf(Route.Mailbox, burst))
        assertFalse(
            reconcileDirectMailboxDetailThread(
                controller = directBurstController,
                nextItem = ThreadQueueItem(threadId = "thr-b", mailboxId = "mb-1"),
            ),
        )
        assertEquals(listOf(Route.Mailbox, burst), directBurstController.entries.map { it.route })
        assertTrue(clearDirectMailboxDetail(directBurstController))
        assertEquals(listOf(Route.Mailbox), directBurstController.entries.map { it.route })

        // Nested [Mailbox, BurstDigest, Thread] -> neither reconcile nor clear drops BurstDigest or Thread
        val nestedBurstController = PureMailBackStackController(initialRoutes = listOf(Route.Mailbox, burst, threadA))
        val burstEntry = nestedBurstController.entries[1]
        val burstVm = ViewModelProvider(nestedBurstController.ownerFor(burstEntry.id))[TrackedRouteViewModel::class.java]
        assertFalse(
            reconcileDirectMailboxDetailThread(
                controller = nestedBurstController,
                nextItem = ThreadQueueItem(threadId = "thr-b", mailboxId = "mb-1"),
            ),
        )
        assertFalse(reconcileDirectMailboxDetailThread(controller = nestedBurstController, nextItem = null))
        assertFalse(clearDirectMailboxDetail(nestedBurstController))
        assertEquals(listOf(Route.Mailbox, burst, threadA), nestedBurstController.entries.map { it.route })
        assertFalse(burstVm.cleared)

        // Search -> Thread [Mailbox, Search, Thread] -> neither reconcile nor clear drops Search or Thread
        val searchRoute = Route.Search(mailboxId = "mb-1")
        val searchController = PureMailBackStackController(initialRoutes = listOf(Route.Mailbox, searchRoute, threadA))
        val searchEntry = searchController.entries[1]
        val searchVm = ViewModelProvider(searchController.ownerFor(searchEntry.id))[TrackedRouteViewModel::class.java]
        assertFalse(
            reconcileDirectMailboxDetailThread(
                controller = searchController,
                nextItem = ThreadQueueItem(threadId = "thr-b", mailboxId = "mb-1"),
            ),
        )
        assertFalse(reconcileDirectMailboxDetailThread(controller = searchController, nextItem = null))
        assertFalse(clearDirectMailboxDetail(searchController))
        assertEquals(listOf(Route.Mailbox, searchRoute, threadA), searchController.entries.map { it.route })
        assertFalse(searchVm.cleared)
    }

    @Test
    fun `toDetailPaneTarget maps Thread and BurstDigest routes and ignores non-detail routes`() {
        assertEquals(
            DetailPaneTarget.Thread(threadId = "thr-9", mailboxId = "mb-2"),
            Route.Thread(threadId = "thr-9", mailboxId = "mb-2").toDetailPaneTarget(),
        )
        assertEquals(
            DetailPaneTarget.Burst(
                accountId = "acc-1",
                mailboxId = "mb-2",
                streamKey = "promo:deals",
                bundleId = "bundle-9",
                streamLabel = "Deals",
                windowStart = 1.0,
                windowEnd = 2.0,
                category = Category.PROMOTIONS,
            ),
            Route
                .BurstDigest(
                    bundleId = "bundle-9",
                    streamKey = "promo:deals",
                    streamLabel = "Deals",
                    accountId = "acc-1",
                    mailboxId = "mb-2",
                    windowStart = 1.0,
                    windowEnd = 2.0,
                    categoryName = Category.PROMOTIONS.name,
                ).toDetailPaneTarget(),
        )
        assertNull(Route.Mailbox.toDetailPaneTarget())
        assertNull(Route.Settings.toDetailPaneTarget())
    }

    @Test
    fun `SavedStateHandle preserves active two-pane Thread and BurstDigest across process death and window-size switches`() {
        val burstRoute =
            Route.BurstDigest(
                bundleId = "bundle-restore",
                streamKey = "social:updates",
                streamLabel = "Social",
                accountId = "acc-1",
                mailboxId = "mb-1",
                windowStart = 1000.0,
                windowEnd = 2000.0,
                categoryName = Category.UPDATES.name,
                memberThreadIds = listOf("t1", "t2"),
            )

        val savedStateHandle = SavedStateHandle()
        val vm = PureMailNavViewModel(savedStateHandle, initialRoute = Route.Mailbox)
        vm.controller.openDetailAboveMailbox(burstRoute, animate = false)

        val serialized = savedStateHandle.get<String>(PureMailNavViewModel.KEY_BACK_STACK)
        assertNotNull(serialized)

        val restored =
            PureMailNavViewModel(
                savedStateHandle = SavedStateHandle(mapOf(PureMailNavViewModel.KEY_BACK_STACK to serialized)),
                initialRoute = Route.Mailbox,
            )

        assertEquals(listOf(Route.Mailbox, burstRoute), restored.controller.entries.map { it.route })
        val wideLayout = resolveTwoPaneStackLayout(restored.controller.entries, isTwoPane = true)
        assertNotNull(wideLayout)
        assertEquals(burstRoute, wideLayout!!.detailEntry?.route)
        assertNull(resolveTwoPaneStackLayout(restored.controller.entries, isTwoPane = false))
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
