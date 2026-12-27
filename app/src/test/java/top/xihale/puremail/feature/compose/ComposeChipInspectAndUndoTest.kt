package top.xihale.puremail.feature.compose

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.OutgoingAttachment

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ComposeChipInspectAndUndoTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun recipientChip_decouplesBodyInspectionFromCloseRemoval() {
        val elena = Address(name = "Elena Rostova", email = "elena.rostova@studio-north.design")
        var inspected: Address? = null
        var removedEmail: String? = null

        composeRule.setContent {
            MaterialTheme {
                RecipientChipRow(
                    label = "To",
                    recipients = listOf(elena),
                    input = "",
                    onInputChange = {},
                    onCommit = {},
                    onRemove = { removedEmail = it },
                    onInspect = { inspected = it },
                )
            }
        }

        composeRule.onNodeWithText("Elena Rostova").performClick()
        assertEquals(elena, inspected)
        assertNull(removedEmail)

        inspected = null
        composeRule.onNodeWithContentDescription("Remove elena.rostova@studio-north.design").performClick()
        assertEquals("elena.rostova@studio-north.design", removedEmail)
        assertNull(inspected)
    }

    @Test
    fun attachmentChip_decouplesBodyInspectionFromCloseRemoval() {
        val attachment =
            OutgoingAttachment(
                filename = "Q4_Design_Review_Final_v3.pdf",
                mimeType = "application/pdf",
                path = "/tmp/q4.pdf",
            )
        var inspectedCount = 0
        var removedCount = 0

        composeRule.setContent {
            MaterialTheme {
                ComposeAttachmentChip(
                    attachment = attachment,
                    sizeBytes = 3_355_443L,
                    onInspect = { inspectedCount++ },
                    onRemove = { removedCount++ },
                )
            }
        }

        composeRule.onNodeWithText("PDF").performClick()
        assertEquals(1, inspectedCount)
        assertEquals(0, removedCount)

        composeRule.onNodeWithContentDescription("Remove Q4_Design_Review_Final_v3.pdf").performClick()
        assertEquals(1, inspectedCount)
        assertEquals(1, removedCount)
    }

    @Test
    fun recipientDetailSheetContent_displaysFullDetailsAndInvokesActions() {
        val elena = Address(name = "Elena Rostova", email = "elena.rostova@studio-north.design")
        var copied = false
        var movedTo: RecipientField? = null
        var removed = false

        composeRule.setContent {
            MaterialTheme {
                RecipientDetailSheetContent(
                    recipient = InspectedRecipient(field = RecipientField.TO, address = elena),
                    onCopyAddress = { copied = true },
                    onMoveToField = { movedTo = it },
                    onRemove = { removed = true },
                )
            }
        }

        composeRule.onNodeWithText("Elena Rostova").assertIsDisplayed()
        composeRule.onNodeWithText("elena.rostova@studio-north.design").assertIsDisplayed()
        composeRule.onNodeWithText("Copy address").performClick()
        assertTrue(copied)

        composeRule.onNodeWithText("Move to Cc").performClick()
        assertEquals(RecipientField.CC, movedTo)

        composeRule.onNodeWithText("Move to Bcc").performClick()
        assertEquals(RecipientField.BCC, movedTo)

        composeRule.onNodeWithText("Remove recipient").performClick()
        assertTrue(removed)
    }

    @Test
    fun attachmentDetailSheetContent_displaysMetadataAndInvokesActions() {
        val attachment =
            OutgoingAttachment(
                filename = "Budget_Summary_2026_Final_Approved.xlsx",
                mimeType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                path = "/tmp/budget.xlsx",
            )
        var previewed = false
        var removed = false

        composeRule.setContent {
            MaterialTheme {
                AttachmentDetailSheetContent(
                    inspected = InspectedAttachment(attachment = attachment, sizeBytes = 1_468_006L),
                    onPreview = { previewed = true },
                    onRemove = { removed = true },
                )
            }
        }

        composeRule.onNodeWithText("Budget_Summary_2026_Final_Approved.xlsx").assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet · 1.4 MB",
            ).assertIsDisplayed()

        composeRule.onNodeWithText("Preview").performClick()
        assertTrue(previewed)

        composeRule.onNodeWithText("Remove attachment").performClick()
        assertTrue(removed)
    }
}
