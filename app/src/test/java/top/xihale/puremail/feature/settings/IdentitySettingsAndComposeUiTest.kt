package top.xihale.puremail.feature.settings

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.R
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.data.AccountIdentity
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SignaturePlacement
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.feature.compose.ComposeScreen

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class IdentitySettingsAndComposeUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun resString(
        resId: Int,
        vararg args: Any,
    ): String = ApplicationProvider.getApplicationContext<Context>().getString(resId, *args)

    @Test
    fun identitySettingsScreen_editsAndSavesReplyToPlacementAndReplyToggle() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings =
            InMemorySettingsRepository(
                UserSettings(
                    identities =
                        mapOf(
                            "acc-1" to
                                listOf(
                                    AccountIdentity(
                                        id = "alias-press",
                                        name = "Press",
                                        email = "press@openmailbox.dev",
                                    ),
                                ),
                        ),
                ),
            )
        val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(scope), scope)
        runBlocking { repo.boot() }

        composeRule.setContent {
            MaterialTheme {
                IdentitySettingsScreen(
                    accountId = "acc-1",
                    mailRepository = repo,
                    settingsRepository = settings,
                    onNavigateBack = {},
                )
            }
        }

        // Verify identity pills and section headers
        composeRule
            .onNodeWithText(
                resString(
                    R.string.account_identity_pill_format,
                    resString(R.string.account_identity_primary_badge),
                    "alex@openmailbox.dev",
                ),
            ).assertIsDisplayed()
        composeRule
            .onNodeWithText(resString(R.string.account_identity_pill_format, "Press", "press@openmailbox.dev"))
            .assertIsDisplayed()
        composeRule.onNodeWithText(resString(R.string.account_sender_details_title)).assertIsDisplayed()

        // Edit Reply-To field
        composeRule
            .onNodeWithText(resString(R.string.account_reply_to_label))
            .performTextReplacement("replies@openmailbox.dev")

        // Verify formatting toolbar buttons are present
        composeRule.onNodeWithContentDescription(resString(R.string.compose_format_bold)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(resString(R.string.compose_format_italic)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(resString(R.string.compose_format_bullet_list)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(resString(R.string.compose_format_insert_link)).assertIsDisplayed()

        // Switch placement to Below quoted text and toggle Include on replies off
        composeRule
            .onNodeWithText(resString(R.string.account_signature_below_quote))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithText(resString(R.string.account_signature_include_on_replies))
            .performScrollTo()
            .assertIsDisplayed()

        // Tap Save
        composeRule.onNodeWithText(resString(R.string.account_identity_save)).performClick()
        composeRule.waitForIdle()

        val savedPrimary =
            settings.settings.value.resolvePrimaryIdentity(
                accountId = "acc-1",
                accountEmail = "alex@openmailbox.dev",
                accountDisplayName = "Alex",
            )
        assertEquals("replies@openmailbox.dev", savedPrimary.replyTo)
        assertEquals(SignaturePlacement.BELOW_QUOTE, savedPrimary.signaturePlacement)
    }

    @Test
    fun composeScreen_displaysReplyToChipAndFormattedSignaturePreview() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gateway = FakeMailCoreGateway(seedSampleData = true)
        val settings =
            InMemorySettingsRepository(
                UserSettings(
                    identities =
                        mapOf(
                            "acc-1" to
                                listOf(
                                    AccountIdentity(
                                        id = AccountIdentity.primaryId("acc-1"),
                                        name = "Alex Rivera",
                                        email = "alex@openmailbox.dev",
                                        replyTo = "team-replies@openmailbox.dev",
                                        signature = "**Alex Rivera**\n[studio.io](https://studio.io)",
                                        signaturePlacement = SignaturePlacement.ABOVE_QUOTE,
                                        includeSignatureOnReplies = true,
                                        isPrimary = true,
                                    ),
                                ),
                        ),
                ),
            )
        val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(scope), scope)
        runBlocking { repo.boot() }

        composeRule.setContent {
            MaterialTheme {
                ComposeScreen(
                    mailRepository = repo,
                    settingsRepository = settings,
                    onNavigateBack = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(resString(R.string.compose_reply_to_chip, "team-replies@openmailbox.dev"))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Alex Rivera\nstudio.io")
            .performScrollTo()
            .assertIsDisplayed()
        assertFalse(settings.settings.value.sentFromFooter)
    }
}
