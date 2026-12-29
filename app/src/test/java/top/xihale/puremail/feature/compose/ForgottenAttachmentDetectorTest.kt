package top.xihale.puremail.feature.compose

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForgottenAttachmentDetectorTest {
    @Test
    fun `empty and plain messages without attachment cues return false`() {
        assertFalse(hasForgottenAttachmentCue(subject = "", body = ""))
        assertFalse(hasForgottenAttachmentCue(subject = "Q4 Product Review", body = "Hi Maya, let's sync tomorrow."))
        assertFalse(hasForgottenAttachmentCue(subject = "周报", body = "你好，明天上午十点开会讨论进度。"))
    }

    @Test
    fun `matches English attachment cues in subject and body with word boundaries`() {
        val positiveBodies =
            listOf(
                "Please find the attached Q4 report.",
                "See attached for details.",
                "Find attached the invoice.",
                "I'm attaching the slides now.",
                "Here is the attachment you requested.",
                "The attachments are ready for review.",
                "Enclosed is the signed contract.",
                "Enclosing the updated spreadsheet.",
            )
        for (body in positiveBodies) {
            assertTrue("Expected cue match for: $body", hasForgottenAttachmentCue(subject = "", body = body))
        }

        assertTrue(hasForgottenAttachmentCue(subject = "Q4 Report ATTACHED", body = "Hi team"))
        assertFalse(hasForgottenAttachmentCue(subject = "Unattached notes", body = "We reattached the cable yesterday."))
    }

    @Test
    fun `matches Chinese attachment cues in subject and body`() {
        val positivePhrases =
            listOf(
                "请查收附件。",
                "现附上最新报价单。",
                "邮件附带会议纪要。",
                "信中附有详细说明。",
                "详情见附图。",
                "随附年度总结。",
                "报告已附，请审阅。",
            )
        for (phrase in positivePhrases) {
            assertTrue("Expected cue match for: $phrase", hasForgottenAttachmentCue(subject = "", body = phrase))
        }
        assertTrue(hasForgottenAttachmentCue(subject = "项目方案（含附件）", body = "请查收。"))
    }

    @Test
    fun `ignores explicit English and Chinese negation phrases`() {
        val negatedBodies =
            listOf(
                "Sending with no attachment.",
                "There are no attachments for this update.",
                "Sending without attachment as discussed.",
                "This email is sent without an attachment.",
                "Please proceed without any attachments.",
                "The file is not attached yet because it is in Drive.",
                "本次更新无附件。",
                "这封邮件没有附件，直接看正文即可。",
                "无需附件，确认即可。",
                "暂未附附件。",
            )
        for (body in negatedBodies) {
            assertFalse("Expected negation to be ignored for: $body", hasForgottenAttachmentCue(subject = "", body = body))
        }
    }

    @Test
    fun `ignores URLs containing attachment keywords`() {
        val urlBodies =
            listOf(
                "Download it here: https://example.com/attachments/q4-report.pdf",
                "Link: http://files.example.org/attached/123",
                "Portal: www.example.com/enclosed-docs",
                "Contact mailto:attachments@example.com for help.",
            )
        for (body in urlBodies) {
            assertFalse("Expected URL to be ignored for: $body", hasForgottenAttachmentCue(subject = "", body = body))
        }
        assertTrue(
            hasForgottenAttachmentCue(
                subject = "",
                body = "See https://example.com/docs and the attached summary.",
            ),
        )
    }

    @Test
    fun `ignores inline angle-bracket quoted lines while scanning user-authored lines`() {
        val quotedOnly =
            """
            Thanks, looks good to me!

            > Please find the attached Q4 report.
              > 请查收附件。
            """.trimIndent()
        assertFalse(hasForgottenAttachmentCue(subject = "Re: Q4 Review", body = quotedOnly))

        val userCueAboveQuote =
            """
            Here is my updated version attached.

            > Looks great!
            """.trimIndent()
        assertTrue(hasForgottenAttachmentCue(subject = "Re: Q4 Review", body = userCueAboveQuote))
    }

    @Test
    fun `stops scanning at RFC 3676 signature delimiters and forwarded headers`() {
        val signatureWithSpace =
            "Thanks, looks good!\n\n-- \nAlex Rivera\nNotice: any attachments are confidential.\n请勿转发附件。"
        assertFalse(hasForgottenAttachmentCue(subject = "Re: Update", body = signatureWithSpace))

        val signatureWithoutSpace =
            "All set.\n\n--\nSee attached policy at company handbook."
        assertFalse(hasForgottenAttachmentCue(subject = "Re: Update", body = signatureWithoutSpace))

        val forwardedOnly =
            """
            FYI below.

            ---------- Forwarded message ---------
            From: Maya <maya@studio.co>
            Subject: Q4 report

            Please find the attached Q4 report.
            请查收附件。
            """.trimIndent()
        assertFalse(hasForgottenAttachmentCue(subject = "Fwd: Q4 report", body = forwardedOnly))

        val userCueBeforeSignature =
            "Please see attached summary.\n\n-- \nAlex Rivera"
        assertTrue(hasForgottenAttachmentCue(subject = "Summary", body = userCueBeforeSignature))

        val userCueBeforeForwarded =
            """
            现附上最新报价单，供参考。

            ---------- Forwarded message ---------
            From: Maya <maya@studio.co>
            Original message
            """.trimIndent()
        assertTrue(hasForgottenAttachmentCue(subject = "Fwd: 报价", body = userCueBeforeForwarded))
    }
}
