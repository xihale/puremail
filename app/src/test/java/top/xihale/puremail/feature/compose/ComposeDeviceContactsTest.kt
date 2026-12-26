package top.xihale.puremail.feature.compose

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.data.DeviceContactsRepository
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.data.escapeLikeQuery

@OptIn(ExperimentalCoroutinesApi::class)
class ComposeDeviceContactsTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `mergeRecipientSuggestions ranks recent correspondents first, deduplicates case-insensitively, and enriches blank names`() {
        val recent =
            listOf(
                Address(name = "Marcus Chen", email = "marcus@studio.io"),
                Address(name = null, email = "maria.patel@workmail.com"),
                Address(name = "   ", email = "mark.liu@example.org"),
            )
        val deviceContacts =
            listOf(
                Address(name = "Marcus Phonebook", email = "MARCUS@STUDIO.IO"),
                Address(name = "Maria Patel", email = "Maria.Patel@Workmail.com"),
                Address(name = "Mark Liu", email = "mark.liu@example.org"),
                Address(name = "Maya Gomez", email = "maya@designco.net"),
            )

        val merged = mergeRecipientSuggestions(recent = recent, deviceContacts = deviceContacts, limit = 8)

        assertEquals(
            listOf(
                RecipientSuggestion(
                    address = Address(name = "Marcus Chen", email = "marcus@studio.io"),
                    source = RecipientSuggestionSource.RECENT,
                ),
                RecipientSuggestion(
                    address = Address(name = "Maria Patel", email = "maria.patel@workmail.com"),
                    source = RecipientSuggestionSource.RECENT,
                ),
                RecipientSuggestion(
                    address = Address(name = "Mark Liu", email = "mark.liu@example.org"),
                    source = RecipientSuggestionSource.RECENT,
                ),
                RecipientSuggestion(
                    address = Address(name = "Maya Gomez", email = "maya@designco.net"),
                    source = RecipientSuggestionSource.CONTACTS,
                ),
            ),
            merged,
        )
    }

    @Test
    fun `mergeRecipientSuggestions caps merged output at 8 rows`() {
        val recent = (1..5).map { i -> Address(name = "Recent $i", email = "recent$i@example.com") }
        val deviceContacts = (1..6).map { i -> Address(name = "Contact $i", email = "contact$i@example.com") }

        val merged = mergeRecipientSuggestions(recent = recent, deviceContacts = deviceContacts)

        assertEquals(MAX_RECIPIENT_SUGGESTIONS, merged.size)
        assertEquals(5, merged.count { it.source == RecipientSuggestionSource.RECENT })
        assertEquals(3, merged.count { it.source == RecipientSuggestionSource.CONTACTS })
        assertEquals("recent1@example.com", merged.first().address.email)
        assertEquals("contact3@example.com", merged.last().address.email)
    }

    @Test
    fun `escapeLikeQuery escapes SQL LIKE wildcards and backslashes`() {
        assertEquals("a\\%b\\_c\\\\d", escapeLikeQuery("a%b_c\\d"))
    }

    @Test
    fun `typing saved phonebook contact shows device contact even when correspondent table has zero rows`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val contacts =
                FakeDeviceContactsRepository(
                    permissionGranted = true,
                    contacts =
                        listOf(
                            Address(name = "Maria Patel", email = "maria.patel@workmail.com"),
                            Address(name = "Liam Brooks", email = "liam@example.org"),
                        ),
                )

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    deviceContactsRepository = contacts,
                )
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "mar")
            advanceTimeBy(SUGGESTION_DEBOUNCE_MS + 1L)
            advanceUntilIdle()

            assertEquals(
                listOf(
                    RecipientSuggestion(
                        address = Address(name = "Maria Patel", email = "maria.patel@workmail.com"),
                        source = RecipientSuggestionSource.CONTACTS,
                    ),
                ),
                vm.uiState.value.suggestions,
            )
            assertFalse(vm.uiState.value.showContactsPermissionBanner)
        }

    @Test
    fun `granting READ_CONTACTS from banner immediately refreshes active query without retyping`() =
        runTest(testDispatcher) {
            val gateway =
                SuggestingGateway(
                    delegate = FakeMailCoreGateway(seedSampleData = false),
                    recentSuggestions =
                        listOf(
                            Address(name = "Marcus Chen", email = "marcus@studio.io"),
                        ),
                )
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val contacts =
                FakeDeviceContactsRepository(
                    permissionGranted = false,
                    contacts =
                        listOf(
                            Address(name = "Maria Patel", email = "maria.patel@workmail.com"),
                        ),
                )

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    deviceContactsRepository = contacts,
                )
            advanceUntilIdle()

            // Before focusing or typing, banner stays hidden
            assertFalse(vm.uiState.value.showContactsPermissionBanner)

            // Typing in Cc shows banner and returns only local correspondents while permission is off
            vm.onRecipientFieldFocusChanged(RecipientField.CC, true)
            vm.updateRecipientInput(RecipientField.CC, "mar")
            advanceTimeBy(SUGGESTION_DEBOUNCE_MS + 1L)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.showContactsPermissionBanner)
            assertEquals(0, contacts.searchCallCount)
            assertEquals(
                listOf("marcus@studio.io"),
                vm.uiState.value.suggestions
                    .map { it.address.email },
            )

            // Grant permission: banner hides and active query refreshes immediately without retyping
            contacts.permissionGranted = true
            vm.onContactsPermissionResult(granted = true)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.showContactsPermissionBanner)
            assertEquals(1, contacts.searchCallCount)
            assertEquals(
                listOf("marcus@studio.io", "maria.patel@workmail.com"),
                vm.uiState.value.suggestions
                    .map { it.address.email },
            )
            assertEquals(
                listOf(RecipientSuggestionSource.RECENT, RecipientSuggestionSource.CONTACTS),
                vm.uiState.value.suggestions
                    .map { it.source },
            )
        }

    @Test
    fun `dismissing permission banner persists across sessions and contact picker works without permission`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val contacts = FakeDeviceContactsRepository(permissionGranted = false)
            val firstSession =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    deviceContactsRepository = contacts,
                )
            advanceUntilIdle()

            firstSession.onRecipientFieldFocusChanged(RecipientField.TO, true)
            assertTrue(firstSession.uiState.value.showContactsPermissionBanner)

            firstSession.dismissContactsPermissionBanner()
            advanceUntilIdle()

            assertFalse(firstSession.uiState.value.showContactsPermissionBanner)
            assertTrue(settings.settings.value.contactsPermissionBannerDismissed)

            // Subsequent compose session keeps banner hidden
            val secondSession =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    deviceContactsRepository = contacts,
                )
            advanceUntilIdle()

            secondSession.onRecipientFieldFocusChanged(RecipientField.TO, true)
            secondSession.updateRecipientInput(RecipientField.TO, "ma")
            assertFalse(secondSession.uiState.value.showContactsPermissionBanner)

            // Contact picker inserts chosen contact into target field without READ_CONTACTS
            secondSession.addPickedContact(
                RecipientField.BCC,
                Address(name = "Priya Rao", email = "priya.rao@example.com"),
            )
            assertEquals(
                listOf("priya.rao@example.com"),
                secondSession.uiState.value.bcc
                    .map { it.email },
            )
            assertTrue(secondSession.uiState.value.showCcBcc)

            // Contact without email sets user-facing error
            secondSession.addPickedContact(RecipientField.TO, null)
            assertEquals(R.string.compose_error_contact_no_email, secondSession.uiState.value.errorResId)
        }

    @Test
    fun `changing recipient query cancels in-flight device contact query so stale results never overwrite newer input`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val firstQueryGate = CompletableDeferred<Unit>()
            val contacts =
                FakeDeviceContactsRepository(
                    permissionGranted = true,
                    contacts =
                        listOf(
                            Address(name = "Alice Park", email = "alice@example.com"),
                            Address(name = "Zoe Kim", email = "zoe@example.com"),
                        ),
                    onSearch = { query ->
                        if (query == "al") {
                            firstQueryGate.await()
                        }
                    },
                )

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    deviceContactsRepository = contacts,
                )
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "al")
            advanceTimeBy(SUGGESTION_DEBOUNCE_MS + 1L)

            // Before "al" completes, user changes query to "zo"
            vm.updateRecipientInput(RecipientField.TO, "zo")
            advanceTimeBy(SUGGESTION_DEBOUNCE_MS + 1L)
            advanceUntilIdle()

            // Even if the gate completes afterward, only "zo" results remain
            firstQueryGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(
                listOf("zoe@example.com"),
                vm.uiState.value.suggestions
                    .map { it.address.email },
            )
        }

    @Test
    fun `disabling device contacts setting suppresses device contact queries and hides banner`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val settings =
                InMemorySettingsRepository(
                    UserSettings(deviceContactsSuggestionsEnabled = false),
                )
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val contacts =
                FakeDeviceContactsRepository(
                    permissionGranted = true,
                    contacts = listOf(Address(name = "Maria Patel", email = "maria.patel@workmail.com")),
                )

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    deviceContactsRepository = contacts,
                )
            advanceUntilIdle()

            vm.onRecipientFieldFocusChanged(RecipientField.TO, true)
            vm.updateRecipientInput(RecipientField.TO, "mar")
            advanceTimeBy(SUGGESTION_DEBOUNCE_MS + 1L)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.showContactsPermissionBanner)
            assertEquals(0, contacts.searchCallCount)
            assertTrue(
                vm.uiState.value.suggestions
                    .isEmpty(),
            )
        }

    @Test
    fun `denying READ_CONTACTS persists contactsPermissionRequested across compose sessions and recovers on resume`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = false)
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val contacts =
                FakeDeviceContactsRepository(
                    permissionGranted = false,
                    contacts = listOf(Address(name = "Sarah Chen", email = "sarah.chen@studio.io")),
                )

            val firstSession =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    deviceContactsRepository = contacts,
                )
            advanceUntilIdle()

            assertFalse(firstSession.uiState.value.contactsPermissionRequested)
            firstSession.onContactsPermissionResult(granted = false)
            advanceUntilIdle()

            assertTrue(firstSession.uiState.value.contactsPermissionRequested)
            assertTrue(settings.settings.value.contactsPermissionRequested)

            // Reopening Compose in a new session preserves contactsPermissionRequested
            val secondSession =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    savedStateHandle = SavedStateHandle(),
                    deviceContactsRepository = contacts,
                )
            advanceUntilIdle()

            assertTrue(secondSession.uiState.value.contactsPermissionRequested)
            secondSession.onRecipientFieldFocusChanged(RecipientField.TO, true)
            secondSession.updateRecipientInput(RecipientField.TO, "sar")
            advanceTimeBy(SUGGESTION_DEBOUNCE_MS + 1L)
            advanceUntilIdle()

            assertTrue(secondSession.uiState.value.showContactsPermissionBanner)
            assertTrue(
                secondSession.uiState.value.suggestions
                    .isEmpty(),
            )

            // Returning from Android App Settings after granting permission hides banner and loads suggestions
            contacts.permissionGranted = true
            secondSession.refreshContactsPermission()
            advanceUntilIdle()

            assertFalse(secondSession.uiState.value.showContactsPermissionBanner)
            assertEquals(
                listOf("sarah.chen@studio.io"),
                secondSession.uiState.value.suggestions
                    .map { it.address.email },
            )
        }

    private class FakeDeviceContactsRepository(
        var permissionGranted: Boolean,
        private val contacts: List<Address> = emptyList(),
        private val onSearch: suspend (String) -> Unit = {},
    ) : DeviceContactsRepository {
        var searchCallCount: Int = 0
            private set

        override fun hasReadContactsPermission(): Boolean = permissionGranted

        override suspend fun searchContacts(
            query: String,
            limit: Int,
        ): List<Address> {
            searchCallCount++
            onSearch(query)
            if (!permissionGranted) return emptyList()
            val q = query.trim().lowercase()
            return contacts
                .filter { addr ->
                    addr.email.lowercase().contains(q) ||
                        addr.name
                            .orEmpty()
                            .lowercase()
                            .contains(q)
                }.take(limit)
        }

        override suspend fun resolvePickedContact(contactUri: Uri): Address? = null
    }

    private class SuggestingGateway(
        private val delegate: FakeMailCoreGateway,
        private val recentSuggestions: List<Address>,
    ) : MailCoreGateway by delegate {
        override suspend fun suggestAddresses(
            query: String,
            limit: Int,
        ): List<Address> {
            val q = query.trim().lowercase()
            return recentSuggestions
                .filter { addr ->
                    addr.email.lowercase().contains(q) ||
                        addr.name
                            .orEmpty()
                            .lowercase()
                            .contains(q)
                }.take(limit)
        }
    }
}
