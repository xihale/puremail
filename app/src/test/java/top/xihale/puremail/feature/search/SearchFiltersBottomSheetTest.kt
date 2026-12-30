package top.xihale.puremail.feature.search

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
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
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.theme.PureMailTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class SearchFiltersBottomSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        repoScope.cancel()
    }

    @Test
    fun filtersSheetAppliesAndResetsFiltersAndUpdatesBadgeAndStrip() {
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings = InMemorySettingsRepository()
        val repo =
            MailRepository(
                gateway = gateway,
                secretStore = InMemorySecretStore(),
                settingsRepository = settings,
                undoManager = UndoManager(scope = repoScope),
                scope = repoScope,
            )
        runBlocking { repo.boot() }
        val viewModel = SearchViewModel(repo, settings)

        composeRule.setContent {
            PureMailTheme {
                SearchScreen(
                    mailRepository = repo,
                    settingsRepository = settings,
                    onBack = {},
                    onOpenThread = { _, _, _ -> },
                    viewModel = viewModel,
                )
            }
        }

        // Initially no badge and no active-filter strip.
        composeRule.onNodeWithTag("search_filters_button").assertIsDisplayed()
        composeRule.onNodeWithTag("search_filters_badge", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("search_active_filters_strip").assertDoesNotExist()

        // Open filters bottom sheet.
        composeRule.onNodeWithTag("search_filters_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Search filters").assertIsDisplayed()

        // Fill From, toggle Starred and Unread, and tap Apply.
        composeRule.onNodeWithTag("search_filter_from_input").performTextInput("swiss")
        composeRule.onNodeWithTag("search_filter_flag_unread").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("search_filter_flag_starred").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("search_filters_apply_button").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Badge shows 3 active filters and active-filter strip appears.
        assertEquals("swiss", viewModel.uiState.value.filters.from)
        assertTrue(viewModel.uiState.value.filters.isUnread)
        assertTrue(viewModel.uiState.value.filters.isStarred)
        assertEquals(3, viewModel.uiState.value.activeFilterCount)
        composeRule
            .onNodeWithTag("search_filters_badge", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("3", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("search_active_filters_strip").assertIsDisplayed()
        composeRule.onNodeWithText("From: swiss").assertIsDisplayed()
        composeRule.onNodeWithText("Unread").assertIsDisplayed()
        composeRule.onNodeWithText("Starred").assertIsDisplayed()

        // Tapping one active-filter chip removes only that filter.
        composeRule.onNodeWithText("Unread").performClick()
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.filters.isUnread)
        assertEquals(2, viewModel.uiState.value.activeFilterCount)
        composeRule.onNodeWithText("2", useUnmergedTree = true).assertIsDisplayed()

        // Reopen sheet and tap Reset -> clears all filters and hides badge/strip.
        composeRule.onNodeWithTag("search_filters_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filters_reset_button").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(0, viewModel.uiState.value.activeFilterCount)
        assertFalse(viewModel.uiState.value.filters.isUnread)
        assertFalse(viewModel.uiState.value.filters.isStarred)
        composeRule.onNodeWithTag("search_filters_badge", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("search_active_filters_strip").assertDoesNotExist()
    }
}
