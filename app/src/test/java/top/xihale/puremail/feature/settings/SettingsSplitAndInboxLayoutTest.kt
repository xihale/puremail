package top.xihale.puremail.feature.settings

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.SearchHit
import top.xihale.puremail.core.ThreadSummary
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.InboxDensity
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.inbox.DigestThreadRow
import top.xihale.puremail.feature.inbox.SnoozedThreadCard
import top.xihale.puremail.feature.search.SearchHitRow
import top.xihale.puremail.theme.LocalIs24HourClock
import top.xihale.puremail.util.LocalizedDateFormatters
import java.time.LocalTime
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class SettingsSplitAndInboxLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        appScope.cancel()
    }

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun createRepoAndSettings(): Pair<MailRepository, InMemorySettingsRepository> {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val repo =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = settings,
                undoManager = UndoManager(appScope),
                scope = appScope,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking { repo.boot() }
        return repo to settings
    }

    @Test
    fun settingsHub_displaysAccurateSubtitlesAndRoutesToReadingAndCompose() {
        val (repo, settings) = createRepoAndSettings()
        val vm = SettingsViewModel(repo, settings)
        var openedReading = false
        var openedCompose = false

        composeRule.setContent {
            MaterialTheme {
                SettingsScreen(
                    mailRepository = repo,
                    settingsRepository = settings,
                    onNavigateBack = {},
                    onOpenAccounts = {},
                    onOpenAppearance = {},
                    onOpenReading = { openedReading = true },
                    onOpenCompose = { openedCompose = true },
                    onOpenNotifications = {},
                    onOpenAccessibility = {},
                    onOpenAbout = {},
                    viewModel = vm,
                )
            }
        }
        composeRule.waitForIdle()

        val readingTitle = context.getString(R.string.settings_reading_title)
        val readingSubtitle = context.getString(R.string.settings_reading_subtitle)
        val composeTitle = context.getString(R.string.settings_compose_title)
        val composeSubtitle = context.getString(R.string.settings_compose_subtitle)

        composeRule.onNodeWithText(readingTitle).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(readingSubtitle).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(composeTitle).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(composeSubtitle).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText(readingTitle).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText(composeTitle).performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(openedReading)
        assertTrue(openedCompose)
    }

    @Test
    fun appearanceSettings_updatesLivePreviewAndHostsUnifiedInboxLayoutSwitches() {
        val (repo, settings) = createRepoAndSettings()
        val vm = SettingsViewModel(repo, settings)

        composeRule.setContent {
            CompositionLocalProvider(LocalIs24HourClock provides true) {
                MaterialTheme {
                    AppearanceSettingsScreen(
                        mailRepository = repo,
                        settingsRepository = settings,
                        onNavigateBack = {},
                        viewModel = vm,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val snippet1 = context.getString(R.string.settings_appearance_preview_snippet_1)
        val categoriesTitle = context.getString(R.string.settings_reading_categories_title)
        val conversationTitle = context.getString(R.string.settings_reading_conversation_view_title)
        val contactPicturesTitle = context.getString(R.string.settings_reading_contact_pictures_title)
        val offLabel = context.getString(R.string.settings_appearance_preview_lines_off)
        val compactLabel = context.getString(R.string.settings_appearance_density_compact)
        val h12Label = context.getString(R.string.settings_time_format_12h)

        // Initial preview shows snippet, thread count 3 (+ the "3" preview lines chip = 2 nodes), avatars AL/MK, and 24h timestamp 10:42
        composeRule.onNodeWithText(snippet1).performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText("3").assertCountEquals(2)
        composeRule.onNodeWithText("AL").performScrollTo().assertIsDisplayed()
        val expected24h =
            LocalizedDateFormatters.formatTime(
                temporal = LocalTime.of(10, 42),
                use24h = true,
                locale = Locale.getDefault(),
            )
        composeRule.onNodeWithText(expected24h).performScrollTo().assertIsDisplayed()

        // Inline chips update density and preview lines directly without opening a modal dialog
        composeRule
            .onNodeWithText(compactLabel)
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(InboxDensity.COMPACT, settings.settings.value.inboxDensity)
        composeRule.onNode(isDialog()).assertDoesNotExist()

        composeRule
            .onNodeWithContentDescription(offLabel)
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(0, settings.settings.value.previewLines)
        composeRule.onNode(isDialog()).assertDoesNotExist()
        composeRule.onNodeWithText(snippet1).assertDoesNotExist()

        // Unified inbox layout switches live in Appearance and update the preview live
        composeRule.onNodeWithText(categoriesTitle).performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithText(conversationTitle)
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(settings.settings.value.conversationView)
        // Only the "3" preview-lines chip remains; the preview thread count pill is hidden
        composeRule.onAllNodesWithText("3").assertCountEquals(1)

        composeRule
            .onNodeWithText(contactPicturesTitle)
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(settings.settings.value.contactPictures)
        composeRule.onNodeWithText("AL").assertDoesNotExist()
        composeRule.onNodeWithText("MK").assertDoesNotExist()

        // Switching time format updates the preview sample timestamp live
        composeRule
            .onNodeWithText(h12Label)
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val expected12h =
            LocalizedDateFormatters.formatTime(
                temporal = LocalTime.of(10, 42),
                use24h = false,
                locale = Locale.getDefault(),
            )
        composeRule.onNodeWithText(expected12h).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun readingAndComposeScreens_containOnlyTheirScopedControls() {
        val (repo, settings) = createRepoAndSettings()
        runBlocking {
            repo.createTemplate(
                title = "Quick ack",
                subject = "Received",
                body = "Thanks!",
                accountId = null,
            )
        }
        val vm = SettingsViewModel(repo, settings)
        var showCompose by mutableStateOf(false)
        var openedTemplates = false

        composeRule.setContent {
            MaterialTheme {
                if (!showCompose) {
                    ReadingSettingsScreen(
                        mailRepository = repo,
                        settingsRepository = settings,
                        onNavigateBack = {},
                        viewModel = vm,
                    )
                } else {
                    ComposeSettingsScreen(
                        mailRepository = repo,
                        settingsRepository = settings,
                        onNavigateBack = {},
                        onOpenTemplates = { openedTemplates = true },
                        viewModel = vm,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Reading & Swipes keeps privacy, swipes, auto-advance, delete/archive confirmations
        composeRule.onNodeWithText(context.getString(R.string.settings_reading_remote_images_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_reading_swipe_left)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_reading_auto_advance)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_reading_confirm_delete_title)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_reading_confirm_archive_title)).performScrollTo().assertIsDisplayed()

        // Reading & Swipes no longer contains inbox layout or compose/send items
        composeRule.onNodeWithText(context.getString(R.string.settings_reading_categories_title)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.settings_reading_conversation_view_title)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.settings_reading_contact_pictures_title)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.settings_reading_default_reply_action)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.settings_reading_confirm_send_title)).assertDoesNotExist()

        // Switch to Compose & Sending
        showCompose = true
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.settings_reading_default_reply_action)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_reading_undo_send)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_reading_device_contacts_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_reading_confirm_send_title)).performScrollTo().assertIsDisplayed()

        val templatesTitle = context.getString(R.string.settings_templates_title)
        composeRule.onNodeWithText(templatesTitle).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(openedTemplates)
    }

    @Test
    fun secondaryMailLists_hidePreviewSnippetWhenPreviewLinesIsZero() {
        val sampleEmail =
            EmailSummary(
                id = "em-1",
                accountId = "acc-1",
                threadId = "th-1",
                subject = "Quarterly review",
                from = listOf(Address(name = "Alex Lin", email = "alex@example.com")),
                receivedAt = 1_767_000_000_000.0,
                preview = "Unique snippet body for preview test",
                isSeen = false,
                isFlagged = false,
                hasAttachment = false,
            )
        val sampleThread =
            ThreadSummary(
                key = "key-1",
                threadId = "th-1",
                accountId = "acc-1",
                mailboxId = "mb-1",
                latest = sampleEmail,
                messageCount = 1,
                unreadCount = 1,
                isFlagged = false,
                isPinned = false,
                hasAttachment = false,
                lastReceivedAt = sampleEmail.receivedAt,
                category = Category.PRIMARY,
                remindAt = 1_767_100_000_000.0,
            )
        val sampleHit = SearchHit(email = sampleEmail, mailboxId = "mb-1")
        var previewLines by mutableIntStateOf(2)
        var whichRow by mutableIntStateOf(0)

        composeRule.setContent {
            MaterialTheme {
                when (whichRow) {
                    0 -> {
                        SearchHitRow(
                            hit = sampleHit,
                            highlightTerms = emptyList(),
                            accountDotColor = null,
                            showContactPicture = true,
                            timeFormat = TimeFormatPreference.H24,
                            density = InboxDensity.COMPACT,
                            previewLines = previewLines,
                            onClick = {},
                        )
                    }

                    1 -> {
                        DigestThreadRow(
                            thread = sampleThread,
                            timeFormat = TimeFormatPreference.H24,
                            density = InboxDensity.COMPACT,
                            previewLines = previewLines,
                            onClick = {},
                        )
                    }

                    else -> {
                        SnoozedThreadCard(
                            thread = sampleThread,
                            isSelected = false,
                            isSelectionMode = false,
                            accountDotColor = null,
                            timeFormat = TimeFormatPreference.H24,
                            swipeLeftAction = SwipeAction.ARCHIVE,
                            swipeRightAction = SwipeAction.DELETE,
                            hapticsEnabled = false,
                            density = InboxDensity.COMPACT,
                            previewLines = previewLines,
                            onClick = {},
                            onLongClick = {},
                            onReschedule = {},
                            onUnsnooze = {},
                            onSwipeAction = {},
                        )
                    }
                }
            }
        }

        for (rowIdx in 0..2) {
            whichRow = rowIdx
            previewLines = 2
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Unique snippet body for preview test").assertIsDisplayed()

            previewLines = 0
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Unique snippet body for preview test").assertDoesNotExist()
        }
    }

    @Test
    fun readingSettings_updatesReadingTextScalePreviewAndResetsToDefault() {
        val (repo, settings) = createRepoAndSettings()
        val vm = SettingsViewModel(repo, settings)

        composeRule.setContent {
            MaterialTheme {
                ReadingSettingsScreen(
                    mailRepository = repo,
                    settingsRepository = settings,
                    onNavigateBack = {},
                    viewModel = vm,
                )
            }
        }
        composeRule.waitForIdle()

        val title = context.getString(R.string.settings_reading_text_size_title)
        val resetLabel = context.getString(R.string.settings_reading_text_size_reset)
        val previewBody = context.getString(R.string.settings_reading_text_size_preview_body)
        val preset130 = context.getString(R.string.settings_reading_text_size_percent, 130)
        val preset200 = context.getString(R.string.settings_reading_text_size_percent, 200)

        composeRule.onNodeWithText(title).assertIsDisplayed()
        composeRule.onNodeWithText(previewBody).assertIsDisplayed()
        assertEquals(100, settings.settings.value.readingTextScalePercent)

        composeRule.onNodeWithText(preset130).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(130, settings.settings.value.readingTextScalePercent)

        composeRule.onNodeWithText(preset200).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(200, settings.settings.value.readingTextScalePercent)

        composeRule.onNodeWithText(resetLabel).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(100, settings.settings.value.readingTextScalePercent)
    }

    @Test
    fun accessibilitySettings_showsCurrentReadingTextScaleAndOpensControl() {
        val (repo, settings) = createRepoAndSettings()
        runBlocking { settings.setReadingTextScalePercent(130) }
        val vm = SettingsViewModel(repo, settings)
        var openedReadingTextSize = false

        composeRule.setContent {
            MaterialTheme {
                AccessibilitySettingsScreen(
                    mailRepository = repo,
                    settingsRepository = settings,
                    onNavigateBack = {},
                    onOpenReadingTextSize = { openedReadingTextSize = true },
                    viewModel = vm,
                )
            }
        }
        composeRule.waitForIdle()

        val title = context.getString(R.string.settings_reading_text_size_title)
        val subtitle = context.getString(R.string.settings_accessibility_reading_text_size_subtitle, 130)
        composeRule.onNodeWithText(title).assertIsDisplayed()
        composeRule.onNodeWithText(subtitle).assertIsDisplayed()

        composeRule.onNodeWithText(title).performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(openedReadingTextSize)
    }
}
