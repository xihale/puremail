package top.xihale.puremail.feature.compose

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.ContactsContract
import androidx.core.database.sqlite.transaction
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.data.AndroidDeviceContactsRepository
import top.xihale.puremail.data.DeviceContactsRepository
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.measureNanoTime

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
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
    fun `searchContacts queries Email CONTENT_FILTER_URI with encoded filter segment and bounded SQL limit`() =
        runTest(testDispatcher) {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)

            val recordedQueries = mutableListOf<RecordedContactQuery>()
            val provider =
                RecordingContactsProvider { query ->
                    recordedQueries += query
                    createEmailCursor(
                        listOf(
                            "maria.patel@workmail.com" to "Maria Patel",
                        ),
                    )
                }
            ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, provider)

            val repo = AndroidDeviceContactsRepository(app, ioDispatcher = testDispatcher)
            val defaultLimitResults = repo.searchContacts("  maria  ", limit = 8)
            val largerLimitResults = repo.searchContacts("maria", limit = 12)

            assertEquals(
                listOf(Address(name = "Maria Patel", email = "maria.patel@workmail.com")),
                defaultLimitResults,
            )
            assertEquals(1, largerLimitResults.size)
            assertEquals(2, recordedQueries.size)

            val firstQuery = recordedQueries[0]
            val filterBaseSegments = ContactsContract.CommonDataKinds.Email.CONTENT_FILTER_URI.pathSegments
            assertEquals(ContactsContract.AUTHORITY, firstQuery.uri.authority)
            assertEquals(filterBaseSegments, firstQuery.uri.pathSegments.dropLast(1))
            assertEquals("maria", firstQuery.uri.lastPathSegment)
            assertEquals("32", firstQuery.uri.getQueryParameter(ContactsContract.LIMIT_PARAM_KEY))
            assertArrayEquals(
                arrayOf(
                    ContactsContract.CommonDataKinds.Email.ADDRESS,
                    ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ),
                firstQuery.projection,
            )
            assertEquals(
                "${ContactsContract.CommonDataKinds.Email.ADDRESS} IS NOT NULL " +
                    "AND ${ContactsContract.CommonDataKinds.Email.ADDRESS} != ''",
                firstQuery.selection,
            )
            assertFalse(firstQuery.selection.orEmpty().contains("LIKE", ignoreCase = true))
            assertNull(firstQuery.selectionArgs)
            assertEquals(
                "${ContactsContract.CommonDataKinds.Email.IS_SUPER_PRIMARY} DESC, " +
                    "${ContactsContract.CommonDataKinds.Email.IS_PRIMARY} DESC, " +
                    "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} COLLATE NOCASE ASC",
                firstQuery.sortOrder,
            )
            assertNotNull(firstQuery.cancellationSignal)

            val secondQuery = recordedQueries[1]
            assertEquals("48", secondQuery.uri.getQueryParameter(ContactsContract.LIMIT_PARAM_KEY))
        }

    @Test
    fun `searchContacts encodes special characters in CONTENT_FILTER_URI without breaking URI parsing`() =
        runTest(testDispatcher) {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)

            val recordedQueries = mutableListOf<RecordedContactQuery>()
            val provider =
                RecordingContactsProvider { query ->
                    recordedQueries += query
                    createEmailCursor(emptyList())
                }
            ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, provider)

            val repo = AndroidDeviceContactsRepository(app, ioDispatcher = testDispatcher)
            val specialQuery = "  a/b %c?d#e_f\\g  "
            val results = repo.searchContacts(specialQuery, limit = 4)

            assertTrue(results.isEmpty())
            assertEquals(1, recordedQueries.size)

            val queryUri = recordedQueries.single().uri
            val filterBaseSegments = ContactsContract.CommonDataKinds.Email.CONTENT_FILTER_URI.pathSegments
            assertEquals(filterBaseSegments.size + 1, queryUri.pathSegments.size)
            assertEquals(filterBaseSegments, queryUri.pathSegments.dropLast(1))
            assertEquals("a/b %c?d#e_f\\g", queryUri.lastPathSegment)
            assertTrue(
                "Expected encoded path to preserve Uri.encode(trimmed), got ${queryUri.encodedPath}",
                queryUri.encodedPath.orEmpty().endsWith("/${Uri.encode(specialQuery.trim())}"),
            )
            assertEquals("32", queryUri.getQueryParameter(ContactsContract.LIMIT_PARAM_KEY))
        }

    @Test
    fun `searchContacts deduplicates case-insensitive emails and filters invalid rows within oversampled window`() =
        runTest(testDispatcher) {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)

            val oversampledRows =
                buildList {
                    add("" to "Empty Email")
                    add("   " to "Blank Email")
                    add("not-an-email" to "Invalid Email")
                    add("Alice@Example.com" to "Alice Primary")
                    add("alice@example.com" to "Alice Duplicate Lower")
                    add("ALICE@EXAMPLE.COM" to "Alice Duplicate Upper")
                    add("bob@example.com" to "bob@example.com")
                    add("carol@example.com" to "  ")
                    for (i in 1..10) {
                        add("user$i@example.com" to "User $i")
                    }
                }
            val provider = RecordingContactsProvider { createEmailCursor(oversampledRows) }
            ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, provider)

            val repo = AndroidDeviceContactsRepository(app, ioDispatcher = testDispatcher)
            val results = repo.searchContacts("ex", limit = 8)

            assertEquals(
                listOf(
                    Address(name = "Alice Primary", email = "Alice@Example.com"),
                    Address(name = null, email = "bob@example.com"),
                    Address(name = null, email = "carol@example.com"),
                    Address(name = "User 1", email = "user1@example.com"),
                    Address(name = "User 2", email = "user2@example.com"),
                    Address(name = "User 3", email = "user3@example.com"),
                    Address(name = "User 4", email = "user4@example.com"),
                    Address(name = "User 5", email = "user5@example.com"),
                ),
                results,
            )
        }

    @Test
    fun `searchContacts handles permission denial and SecurityException gracefully`() =
        runTest(testDispatcher) {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)

            var queryCount = 0
            val provider =
                RecordingContactsProvider {
                    queryCount++
                    throw SecurityException("Permission revoked")
                }
            ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, provider)

            val repo = AndroidDeviceContactsRepository(app, ioDispatcher = testDispatcher)

            // Denied permission short-circuits without querying ContentResolver
            assertTrue(repo.searchContacts("mar", limit = 8).isEmpty())
            assertEquals(0, queryCount)

            // Short query and non-positive limit also short-circuit
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
            assertTrue(repo.searchContacts("m", limit = 8).isEmpty())
            assertTrue(repo.searchContacts("mar", limit = 0).isEmpty())
            assertEquals(0, queryCount)

            // Runtime SecurityException from provider degrades to empty list
            assertTrue(repo.searchContacts("mar", limit = 8).isEmpty())
            assertEquals(1, queryCount)
        }

    @Test
    fun `searchContacts propagates coroutine cancellation to CancellationSignal`() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)

            val queryStarted = CountDownLatch(1)
            val signalCancelled = CountDownLatch(1)
            val observedCancelled = AtomicBoolean(false)

            val provider =
                RecordingContactsProvider { query ->
                    val signal = requireNotNull(query.cancellationSignal)
                    signal.setOnCancelListener {
                        observedCancelled.set(true)
                        signalCancelled.countDown()
                    }
                    queryStarted.countDown()
                    assertTrue(signalCancelled.await(5, TimeUnit.SECONDS))
                    throw OperationCanceledException("Cancelled by coroutine")
                }
            ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, provider)

            val repo = AndroidDeviceContactsRepository(app, ioDispatcher = Dispatchers.IO)
            var caughtCancellation = false
            val job =
                launch(Dispatchers.Default) {
                    try {
                        repo.searchContacts("mar", limit = 8)
                    } catch (e: CancellationException) {
                        caughtCancellation = true
                        throw e
                    }
                }

            assertTrue(queryStarted.await(5, TimeUnit.SECONDS))
            job.cancel()
            job.join()

            assertTrue(observedCancelled.get())
            assertTrue(caughtCancellation)
        }

    @Test
    fun `searchContacts bounds cursor row transfer on 5000-contact SQLite fixture`() =
        runTest(testDispatcher) {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)

            val db = SQLiteDatabase.create(null)
            try {
                db.execSQL(
                    """
                    CREATE TABLE contacts_email (
                        _id INTEGER PRIMARY KEY AUTOINCREMENT,
                        data1 TEXT NOT NULL,
                        display_name TEXT NOT NULL,
                        is_super_primary INTEGER NOT NULL DEFAULT 0,
                        is_primary INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX idx_contacts_email_address ON contacts_email(data1 COLLATE NOCASE)")
                db.execSQL("CREATE INDEX idx_contacts_email_name ON contacts_email(display_name COLLATE NOCASE)")

                db.transaction {
                    val stmt =
                        compileStatement(
                            "INSERT INTO contacts_email (data1, display_name, is_super_primary, is_primary) VALUES (?, ?, ?, ?)",
                        )
                    for (i in 1..5_000) {
                        val isMatch = i <= 2_500
                        val email = if (isMatch) "maria.contact$i@workmail.com" else "zoe.other$i@example.org"
                        val name = if (isMatch) "Maria Contact $i" else "Zoe Other $i"
                        stmt.bindString(1, email)
                        stmt.bindString(2, name)
                        stmt.bindLong(3, if (i == 1) 1L else 0L)
                        stmt.bindLong(4, if (i <= 5) 1L else 0L)
                        stmt.executeInsert()
                        stmt.clearBindings()
                    }
                }

                // Measure legacy unindexed leading-wildcard LIKE query with no SQL LIMIT
                var legacyCursorCount = 0
                val legacyDurationNs =
                    measureNanoTime {
                        db
                            .rawQuery(
                                """
                                SELECT data1, display_name FROM contacts_email
                                WHERE (data1 LIKE ? ESCAPE '\' OR display_name LIKE ? ESCAPE '\')
                                  AND data1 IS NOT NULL AND data1 != ''
                                ORDER BY is_super_primary DESC, is_primary DESC, display_name COLLATE NOCASE ASC
                                """.trimIndent(),
                                arrayOf("%mar%", "%mar%"),
                            ).use { cursor ->
                                legacyCursorCount = cursor.count
                            }
                    }

                // Measure indexed CONTENT_FILTER_URI query with ContactsContract.LIMIT_PARAM_KEY via AndroidDeviceContactsRepository
                var filteredCursorCount = 0
                val provider =
                    RecordingContactsProvider { query ->
                        val filterText = query.uri.lastPathSegment.orEmpty()
                        val sqlLimit = query.uri.getQueryParameter(ContactsContract.LIMIT_PARAM_KEY)
                        assertNotNull(sqlLimit)
                        val limitClause = " LIMIT ${sqlLimit!!.toInt()}"
                        val cursor =
                            db.rawQuery(
                                """
                                SELECT data1, display_name FROM contacts_email
                                WHERE (data1 >= ? AND data1 < ?) OR (display_name >= ? AND display_name < ?)
                                ORDER BY is_super_primary DESC, is_primary DESC, display_name COLLATE NOCASE ASC$limitClause
                                """.trimIndent(),
                                arrayOf(filterText, "$filterText\uFFFF", filterText, "$filterText\uFFFF"),
                            )
                        filteredCursorCount = cursor.count
                        cursor
                    }
                ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, provider)

                val repo = AndroidDeviceContactsRepository(app, ioDispatcher = testDispatcher)
                var results: List<Address> = emptyList()
                val filteredDurationNs =
                    measureNanoTime {
                        results = repo.searchContacts("mar", limit = 8)
                    }

                println(
                    "5000-contact benchmark: legacyRows=$legacyCursorCount (${legacyDurationNs / 1_000_000.0} ms) " +
                        "vs filteredRows=$filteredCursorCount (${filteredDurationNs / 1_000_000.0} ms)",
                )

                assertEquals(2_500, legacyCursorCount)
                assertEquals(32, filteredCursorCount)
                assertEquals(8, results.size)
            } finally {
                db.close()
            }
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

    private data class RecordedContactQuery(
        val uri: Uri,
        val projection: Array<out String>?,
        val selection: String?,
        val selectionArgs: Array<out String>?,
        val sortOrder: String?,
        val cancellationSignal: CancellationSignal?,
    )

    private class RecordingContactsProvider(
        private val onQuery: (RecordedContactQuery) -> Cursor?,
    ) : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = query(uri, projection, selection, selectionArgs, sortOrder, null)

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
            cancellationSignal: CancellationSignal?,
        ): Cursor? =
            onQuery(
                RecordedContactQuery(
                    uri = uri,
                    projection = projection,
                    selection = selection,
                    selectionArgs = selectionArgs,
                    sortOrder = sortOrder,
                    cancellationSignal = cancellationSignal,
                ),
            )

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    private fun createEmailCursor(rows: List<Pair<String?, String?>>): Cursor {
        val cursor =
            MatrixCursor(
                arrayOf(
                    ContactsContract.CommonDataKinds.Email.ADDRESS,
                    ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ),
            )
        for ((email, displayName) in rows) {
            cursor.addRow(arrayOf(email, displayName))
        }
        return cursor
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
