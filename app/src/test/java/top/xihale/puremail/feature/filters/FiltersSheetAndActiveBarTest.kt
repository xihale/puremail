package top.xihale.puremail.feature.filters

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.FilterCriteria
import top.xihale.puremail.feature.inbox.ActiveFiltersBar
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FiltersSheetAndActiveBarTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleAccounts =
        listOf(
            Account(
                id = "acc-1",
                email = "alex@personal.dev",
                displayName = "Personal",
                username = "alex@personal.dev",
                imap = ServerEndpoint("imap.personal.dev", 993, Security.TLS),
                smtp = ServerEndpoint("smtp.personal.dev", 465, Security.TLS),
                color = 0xFF2D7FF9L,
                authentication = Authentication.PASSWORD,
            ),
            Account(
                id = "acc-2",
                email = "alex@work.io",
                displayName = "Work",
                username = "alex@work.io",
                imap = ServerEndpoint("imap.work.io", 993, Security.TLS),
                smtp = ServerEndpoint("smtp.work.io", 587, Security.START_TLS),
                color = 0xFF219A8FL,
                authentication = Authentication.GOOGLE,
            ),
        )

    @Test
    fun filtersSheet_hidesAccountsInMailboxScope_andShowsInUnifiedAndSnoozed() {
        assertFalse(shouldShowAccountsFilter(sampleAccounts, ThreadScope.Mailbox("11")))
        assertTrue(shouldShowAccountsFilter(sampleAccounts, ThreadScope.Unified))
        assertTrue(shouldShowAccountsFilter(sampleAccounts, ThreadScope.UnifiedStarred))
        assertTrue(shouldShowAccountsFilter(sampleAccounts, ThreadScope.UnifiedSent))
        assertTrue(shouldShowAccountsFilter(sampleAccounts, ThreadScope.UnifiedDrafts))
        assertTrue(shouldShowAccountsFilter(sampleAccounts, ThreadScope.UnifiedAllMail))
        assertTrue(shouldShowAccountsFilter(sampleAccounts, ThreadScope.Snoozed))
        assertFalse(shouldShowAccountsFilter(sampleAccounts.take(1), ThreadScope.Unified))
        assertFalse(shouldShowAccountsFilter(sampleAccounts.take(1), ThreadScope.UnifiedStarred))

        val accountCriteria = FilterCriteria(accountIds = listOf("acc-2"))
        listOf(
            ThreadScope.UnifiedStarred,
            ThreadScope.UnifiedSent,
            ThreadScope.UnifiedDrafts,
            ThreadScope.UnifiedAllMail,
        ).forEach { smartScope ->
            assertEquals(listOf("acc-2"), accountCriteria.scopedFor(smartScope).accountIds)
        }
        assertTrue(accountCriteria.scopedFor(ThreadScope.Mailbox("11")).accountIds.isEmpty())

        composeRule.setContent {
            MaterialTheme {
                FiltersSheetContent(
                    initialCriteria = FilterCriteria(),
                    accounts = sampleAccounts,
                    scope = ThreadScope.Mailbox("11"),
                    onApply = {},
                    onReset = {},
                )
            }
        }

        composeRule.onNodeWithText("Attributes").assertIsDisplayed()
        composeRule.onNodeWithText("Date").assertIsDisplayed()
        composeRule.onNodeWithText("Accounts").assertDoesNotExist()
        composeRule.onNodeWithText("Personal").assertDoesNotExist()
        composeRule.onNodeWithText("Work").assertDoesNotExist()
    }

    @Test
    fun filtersSheet_pinsHeaderAndFooter_onCompactViewportAt200PercentFontScale() {
        var applied: FilterCriteria? = null

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MaterialTheme {
                    Box(modifier = Modifier.width(360.dp).height(320.dp)) {
                        FiltersSheetContent(
                            initialCriteria = FilterCriteria(),
                            accounts = sampleAccounts,
                            scope = ThreadScope.Unified,
                            onApply = { applied = it },
                            onReset = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("Filter conversations").assertIsDisplayed().assert(isHeading())
        composeRule
            .onNodeWithText("Reset")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithText("Apply")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(FilterCriteria(), applied)
    }

    @Test
    fun filtersSheet_batchesEditsUntilApplyIsTapped() {
        val appliedList = mutableListOf<FilterCriteria>()

        composeRule.setContent {
            MaterialTheme {
                FiltersSheetContent(
                    initialCriteria = FilterCriteria(),
                    accounts = sampleAccounts,
                    scope = ThreadScope.Unified,
                    onApply = { appliedList.add(it) },
                    onReset = {},
                )
            }
        }

        composeRule.onNodeWithText("Unread").performClick()
        composeRule.onNodeWithText("Attachments").performClick()
        assertTrue(appliedList.isEmpty())

        composeRule.onNodeWithText("Apply").performClick()
        assertEquals(1, appliedList.size)
        assertTrue(appliedList.single().unread)
        assertTrue(appliedList.single().withAttachment)
    }

    @Test
    fun activeFiltersBar_rendersIndividualRemovableChips_andRemovesSingleCriterion() {
        val sevenDaysAgo = (System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7)).toDouble()
        val initial =
            FilterCriteria(
                unread = true,
                withAttachment = true,
                since = sevenDaysAgo,
                accountIds = listOf("acc-2"),
            )
        var updated: FilterCriteria? = null
        var cleared = false

        composeRule.setContent {
            MaterialTheme {
                ActiveFiltersBar(
                    criteria = initial,
                    scope = ThreadScope.Unified,
                    accounts = sampleAccounts,
                    onUpdateCriteria = { updated = it },
                    onClearFilters = { cleared = true },
                )
            }
        }

        composeRule.onNodeWithText("Unread").assertIsDisplayed()
        composeRule.onNodeWithText("Attachments").assertIsDisplayed()
        composeRule.onNodeWithText("Last 7 days").assertIsDisplayed()
        composeRule.onNodeWithText("Work").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Clear filters").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Remove Attachments filter").performClick()
        assertFalse(cleared)
        assertEquals(initial.copy(withAttachment = false), updated)
    }

    @Test
    fun activeFiltersBar_hidesAccountChipsInMailboxScope_andHidesClearWhenSingleChip() {
        val initial =
            FilterCriteria(
                unread = true,
                accountIds = listOf("acc-1"),
            )
        var updated: FilterCriteria? = null

        composeRule.setContent {
            MaterialTheme {
                ActiveFiltersBar(
                    criteria = initial,
                    scope = ThreadScope.Mailbox("11"),
                    accounts = sampleAccounts,
                    onUpdateCriteria = { updated = it },
                    onClearFilters = {},
                )
            }
        }

        composeRule.onNodeWithText("Unread").assertIsDisplayed()
        composeRule.onNodeWithText("Personal").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Clear filters").assertDoesNotExist()

        composeRule.onNodeWithContentDescription("Remove Unread filter").performClick()
        assertEquals(initial.copy(unread = false), updated)
        assertNull(updated?.since)
    }
}
