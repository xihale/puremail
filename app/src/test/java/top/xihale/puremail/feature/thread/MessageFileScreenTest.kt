package top.xihale.puremail.feature.thread

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.RenderedBody
import top.xihale.puremail.core.SavedMessage
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.feature.inbox.formatFullDateTime
import top.xihale.puremail.theme.PureMailTheme
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MessageFileScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun createRepository(onReadMessageFile: suspend (String) -> SavedMessage): MailRepository {
        val delegate = FakeMailCoreGateway(seedSampleData = false)
        val gateway =
            object : MailCoreGateway by delegate {
                override suspend fun readMessageFile(path: String): SavedMessage = onReadMessageFile(path)
            }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        return MailRepository(
            gateway = gateway,
            secretStore = InMemorySecretStore(),
            settingsRepository = InMemorySettingsRepository(),
            undoManager = UndoManager(scope),
            scope = scope,
        )
    }

    @Test
    fun recipientSummaryAndExpandedDetailWell_showFromToCcBccAndDate() {
        val epochMillis = 1_792_143_720_000L
        val saved =
            SavedMessage(
                subject = "Q3 Architecture Review",
                from = listOf(Address(name = "Elena Vance", email = "elena.vance@acme.io")),
                to =
                    listOf(
                        Address(name = "Alex Chen", email = "alex@acme.io"),
                        Address(name = "Marcus Lin", email = "marcus@acme.io"),
                    ),
                cc = listOf(Address(name = "Design Ops", email = "ops@acme.io")),
                date = epochMillis,
                body =
                    RenderedBody(
                        text = "Please review the attached architecture deck.",
                        bcc = listOf(Address(name = "Archive Bot", email = "archive@acme.io")),
                    ),
            )
        val repo = createRepository { saved }
        val expectedDate =
            formatFullDateTime(
                epochMillis = epochMillis.toDouble(),
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
            )

        composeRule.setContent {
            PureMailTheme {
                MessageFileScreen(
                    mailRepository = repo,
                    filePath = "/tmp/review.eml",
                    settings = UserSettings(timeFormat = TimeFormatPreference.H24),
                    onBack = {},
                    onOpenAttachment = { _, _ -> },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Q3 Architecture Review").assertIsDisplayed()
        composeRule.onNodeWithText("Elena Vance").assertIsDisplayed()
        composeRule.onNodeWithText("to Alex Chen, Marcus Lin").assertIsDisplayed()
        composeRule.onNodeWithText(expectedDate).assertIsDisplayed()

        // Detail well is collapsed initially
        composeRule.onNodeWithText("elena.vance@acme.io", substring = true).assertDoesNotExist()

        // Tap sender header row to expand detail well
        composeRule.onNodeWithText("to Alex Chen, Marcus Lin").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Elena Vance <elena.vance@acme.io>").assertIsDisplayed()
        composeRule
            .onNodeWithText("Alex Chen <alex@acme.io>, Marcus Lin <marcus@acme.io>")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Design Ops <ops@acme.io>").assertIsDisplayed()
        composeRule.onNodeWithText("Archive Bot <archive@acme.io>").assertIsDisplayed()
    }

    @Test
    fun calendarPayload_rendersCalendarInviteCardWithoutRsvpButtons() {
        val ics =
            """
            BEGIN:VCALENDAR
            VERSION:2.0
            METHOD:REQUEST
            BEGIN:VEVENT
            UID:q3-arch-review@acme.io
            SUMMARY:Q3 Architecture Review
            DTSTART:20261016T100000Z
            DTEND:20261016T110000Z
            LOCATION:Building 4, Room 2B
            ORGANIZER;CN=Elena Vance:mailto:elena.vance@acme.io
            END:VEVENT
            END:VCALENDAR
            """.trimIndent()
        val saved =
            SavedMessage(
                subject = "Q3 Architecture Review & Offsite",
                from = listOf(Address(name = "Elena Vance", email = "elena.vance@acme.io")),
                to = listOf(Address(name = "Alex Chen", email = "alex@acme.io")),
                cc = emptyList(),
                date = 1_792_143_720_000L,
                body =
                    RenderedBody(
                        text = "Calendar details are included below.",
                        calendar = ics,
                    ),
            )
        val repo = createRepository { saved }

        composeRule.setContent {
            PureMailTheme {
                MessageFileScreen(
                    mailRepository = repo,
                    filePath = "/tmp/invite.eml",
                    onBack = {},
                    onOpenAttachment = { _, _ -> },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Q3 Architecture Review").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Building 4, Room 2B").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithText("Organizer: Elena Vance (elena.vance@acme.io)")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Add to Calendar").performScrollTo().assertIsDisplayed()

        // SMTP RSVP actions must not be shown on standalone .eml files
        composeRule.onNodeWithText("Accept").assertDoesNotExist()
        composeRule.onNodeWithText("Maybe").assertDoesNotExist()
        composeRule.onNodeWithText("Decline").assertDoesNotExist()
    }

    @Test
    fun calendarInviteCard_defaultShowRsvpActionsTrue_displaysRsvpButtons() {
        val ics =
            """
            BEGIN:VCALENDAR
            VERSION:2.0
            METHOD:REQUEST
            BEGIN:VEVENT
            UID:rsvp-check@acme.io
            SUMMARY:Design Sync
            DTSTART:20261016T100000Z
            DTEND:20261016T110000Z
            ORGANIZER;CN=Elena Vance:mailto:elena.vance@acme.io
            END:VEVENT
            END:VCALENDAR
            """.trimIndent()

        composeRule.setContent {
            PureMailTheme {
                CalendarInviteCard(
                    icsContent = ics,
                    selectedAnswer = null,
                    onAnswer = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Accept").assertIsDisplayed()
        composeRule.onNodeWithText("Maybe").assertIsDisplayed()
        composeRule.onNodeWithText("Decline").assertIsDisplayed()
        composeRule.onNodeWithText("Add to Calendar").assertIsDisplayed()
    }

    @Test
    fun settingsChanges_updateTimeFormatAndRemoteImageStripVisibility() {
        val epochMillis = 1_792_158_120_000L
        val saved =
            SavedMessage(
                subject = "Newsletter",
                from = listOf(Address(name = "Digest", email = "digest@acme.io")),
                to = listOf(Address(name = "Alex Chen", email = "alex@acme.io")),
                cc = emptyList(),
                date = epochMillis,
                body =
                    RenderedBody(
                        text = "Body with remote images.",
                        hasRemoteContent = true,
                    ),
            )
        val repo = createRepository { saved }
        var currentSettings by mutableStateOf(
            UserSettings(
                timeFormat = TimeFormatPreference.H24,
                loadRemoteImages = false,
            ),
        )
        val date24 =
            formatFullDateTime(
                epochMillis = epochMillis.toDouble(),
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
            )
        val date12 =
            formatFullDateTime(
                epochMillis = epochMillis.toDouble(),
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = true,
            )

        composeRule.setContent {
            PureMailTheme {
                MessageFileScreen(
                    mailRepository = repo,
                    filePath = "/tmp/remote.eml",
                    settings = currentSettings,
                    onBack = {},
                    onOpenAttachment = { _, _ -> },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(date24).assertIsDisplayed()
        composeRule.onNodeWithText("Remote images blocked").assertIsDisplayed()

        currentSettings =
            UserSettings(
                timeFormat = TimeFormatPreference.H12,
                loadRemoteImages = true,
            )
        composeRule.waitForIdle()

        composeRule.onNodeWithText(date12).assertIsDisplayed()
        composeRule.onNodeWithText("Remote images blocked").assertDoesNotExist()
    }

    @Test
    fun topBarActions_showPrintAndOverflowMenuWithRenderModePlainTextAndTranslate() {
        val saved =
            SavedMessage(
                subject = "Receipt #42",
                from = listOf(Address(name = "Billing", email = "billing@acme.io")),
                to = listOf(Address(name = "Alex Chen", email = "alex@acme.io")),
                cc = emptyList(),
                date = 1_792_143_720_000L,
                body =
                    RenderedBody(
                        html = "<p>Formatted receipt HTML</p>",
                        text = "Plain text receipt fallback",
                    ),
            )
        val repo = createRepository { saved }

        composeRule.setContent {
            PureMailTheme {
                MessageFileScreen(
                    mailRepository = repo,
                    filePath = "/tmp/receipt.eml",
                    onBack = {},
                    onOpenAttachment = { _, _ -> },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Print").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("More options").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Original HTML").assertIsDisplayed()
        composeRule.onNodeWithText("Plain text").assertIsDisplayed()
        composeRule.onNodeWithText("Translate").assertIsDisplayed()

        // Switch to Original HTML -> next open should offer Clean reader
        composeRule.onNodeWithText("Original HTML").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clean reader").assertIsDisplayed()

        // Switch to Plain text -> renders plain text body and next open offers Formatted view
        composeRule.onNodeWithText("Plain text").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Plain text receipt fallback").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Formatted view").assertIsDisplayed()
    }

    @Test
    fun readFailure_showsErrorStateAndRetriesSuccessfully() {
        var attempts = 0
        val repo =
            createRepository {
                attempts += 1
                if (attempts == 1) {
                    throw IOException("Disk read failed")
                }
                SavedMessage(
                    subject = "Recovered EML",
                    from = listOf(Address(name = "Sender", email = "sender@acme.io")),
                    to = emptyList(),
                    cc = emptyList(),
                    date = null,
                    body = RenderedBody(text = "Recovered body"),
                )
            }

        composeRule.setContent {
            PureMailTheme {
                MessageFileScreen(
                    mailRepository = repo,
                    filePath = "/tmp/retry.eml",
                    onBack = {},
                    onOpenAttachment = { _, _ -> },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Cannot open message").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Recovered EML").assertIsDisplayed()
        composeRule.onNodeWithText("Recovered body").assertIsDisplayed()
    }

    @Test
    fun findBar_opensFromOverflowMenuCountsMatchesClearsQueryAndCloses() {
        val saved =
            SavedMessage(
                subject = "Order Confirmation",
                from = listOf(Address(name = "Billing", email = "billing@acme.io")),
                to = listOf(Address(name = "Alex Chen", email = "alex@acme.io")),
                cc = emptyList(),
                date = 1_792_143_720_000L,
                body =
                    RenderedBody(
                        text = "Receipt #1042 confirmed. Keep this receipt for your records.",
                    ),
            )
        val repo = createRepository { saved }

        composeRule.setContent {
            PureMailTheme {
                MessageFileScreen(
                    mailRepository = repo,
                    filePath = "/tmp/find-test.eml",
                    onBack = {},
                    onOpenAttachment = { _, _ -> },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Find in message").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Find bar replaces TopAppBar
        composeRule.onNodeWithContentDescription("Close find").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Print").assertDoesNotExist()

        // Enter query with 2 case-insensitive matches (advance past 150 ms debounce)
        composeRule.onNode(hasSetTextAction()).performTextInput("receipt")
        composeRule.mainClock.advanceTimeBy(FIND_QUERY_DEBOUNCE_MS + 50L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithText("1/2").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("1/2").assertIsDisplayed()

        // Step forward and wrap around
        composeRule.onNodeWithContentDescription("Next match").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("2/2").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Next match").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1/2").assertIsDisplayed()

        // Step backward wraps to last match
        composeRule.onNodeWithContentDescription("Previous match").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("2/2").assertIsDisplayed()

        // Clear query resets counter immediately (no debounce wait)
        composeRule.onNodeWithContentDescription("Clear search").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("2/2").assertDoesNotExist()
        composeRule.onNodeWithText("Find in message").assertIsDisplayed()

        // Zero-match query displays 0/0 after debounce
        composeRule.onNode(hasSetTextAction()).performTextInput("nonexistent")
        composeRule.mainClock.advanceTimeBy(FIND_QUERY_DEBOUNCE_MS + 50L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithText("0/0").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("0/0").assertIsDisplayed()

        // Closing find bar restores TopAppBar
        composeRule.onNodeWithContentDescription("Close find").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Close find").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Print").assertIsDisplayed()
    }
}
