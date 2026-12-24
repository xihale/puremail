package top.xihale.puremail.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VerificationCodeExtractorTest {
    // ── Chinese providers ────────────────────────────────────────────────────

    @Test
    fun extractsTencentAndQqVerificationCodeWithExpiry() {
        val result =
            VerificationCodeExtractor.extract(
                subject = "QQ邮箱安全验证",
                text = "【腾讯科技】您正在登录QQ，验证码为：482910，5分钟内有效，请勿泄露给他人。",
            )
        assertEquals(ExtractedVerificationCode(code = "482910", expiryHint = "5分钟"), result)
    }

    @Test
    fun extractsAliyunVerificationCode() {
        val result =
            VerificationCodeExtractor.extract(
                subject = "阿里云安全中心",
                text = "尊敬的用户，您的邮箱验证码为 839201，有效期10分钟。",
            )
        assertEquals(ExtractedVerificationCode(code = "839201", expiryHint = "10分钟"), result)
    }

    @Test
    fun extractsBankDynamicPassword() {
        val result =
            VerificationCodeExtractor.extract(
                subject = "招商银行登录提醒",
                text = "【招商银行】您的动态密码为619284，请勿向他人泄露。",
            )
        assertEquals(ExtractedVerificationCode(code = "619284", expiryHint = null), result)
    }

    @Test
    fun extractsBracketedChineseCode() {
        val result =
            VerificationCodeExtractor.extract(
                text = "您本次操作的安全码【591028】，请在3分钟内完成验证。",
            )
        assertEquals(ExtractedVerificationCode(code = "591028", expiryHint = "3分钟"), result)
    }

    @Test
    fun extractsSteamChineseAlphanumericCode() {
        val result =
            VerificationCodeExtractor.extract(
                subject = "Steam 令牌登录验证码",
                text = "您的登录验证码为：K7M9P，请在15分钟内输入。",
            )
        assertEquals(ExtractedVerificationCode(code = "K7M9P", expiryHint = "15分钟"), result)
    }

    @Test
    fun extractsWhenKeywordIsInSubjectAndCodeIsOnFirstBodyLine() {
        val result =
            VerificationCodeExtractor.extract(
                subject = "登录验证码",
                text = "\n739104\n\n有效期10分钟",
            )
        assertEquals(ExtractedVerificationCode(code = "739104", expiryHint = "10分钟"), result)
    }

    // ── English providers ────────────────────────────────────────────────────

    @Test
    fun extractsGitHubMultiLineVerificationCode() {
        val result =
            VerificationCodeExtractor.extract(
                subject = "[GitHub] Please verify your device",
                text =
                    """
                    Hey there,

                    Please enter the following verification code to sign in:

                    482910

                    This code will expire in 15 minutes.
                    """.trimIndent(),
            )
        assertEquals(ExtractedVerificationCode(code = "482910", expiryHint = "15 minutes"), result)
    }

    @Test
    fun extractsGoogleVerificationCodeWithGPrefix() {
        val result =
            VerificationCodeExtractor.extract(
                subject = "Google Verification Code",
                text = "G-482910 is your Google verification code.",
            )
        assertEquals(ExtractedVerificationCode(code = "482910", expiryHint = null), result)
    }

    @Test
    fun extractsOpenAiCodeAndShortExpiry() {
        val result =
            VerificationCodeExtractor.extract(
                subject = "Your OpenAI code",
                text = "Your OpenAI verification code is 928174. It expires in 10 min.",
            )
        assertEquals(ExtractedVerificationCode(code = "928174", expiryHint = "10 min"), result)
    }

    @Test
    fun extractsCodeBeforeKeyword() {
        val result =
            VerificationCodeExtractor.extract(
                text = "482910 is your OpenAI verification code.",
            )
        assertEquals(ExtractedVerificationCode(code = "482910", expiryHint = null), result)
    }

    @Test
    fun extractsLinearHyphenatedAndSpacedCodesNormalized() {
        val hyphenated =
            VerificationCodeExtractor.extract(
                subject = "Linear sign-in code",
                text = "Sign-in code: 482-910",
            )
        assertEquals(ExtractedVerificationCode(code = "482910", expiryHint = null), hyphenated)

        val spaced =
            VerificationCodeExtractor.extract(
                text = "Your one-time passcode is 482 910.",
            )
        assertEquals(ExtractedVerificationCode(code = "482910", expiryHint = null), spaced)
    }

    @Test
    fun extractsFourDigitAndEightDigitCodes() {
        val four = VerificationCodeExtractor.extract(text = "Your PIN code is 7391.")
        assertEquals("7391", four?.code)

        val eight = VerificationCodeExtractor.extract(text = "Your confirmation code: 83920145")
        assertEquals("83920145", eight?.code)
    }

    @Test
    fun extractsAlphanumericCode() {
        val result =
            VerificationCodeExtractor.extract(
                subject = "Your 2FA authentication code",
                text = "Use the following security code:\n\nA7K9M2\n\nValid for 10 minutes.",
            )
        assertEquals(ExtractedVerificationCode(code = "A7K9M2", expiryHint = "10 minutes"), result)
    }

    @Test
    fun extractsCodeFromSubjectAndExpiryFromBody() {
        val result =
            VerificationCodeExtractor.extract(
                subject = "[GitHub] 482910 is your verification code",
                text = "Enter this code on GitHub. Valid for 15 minutes.",
            )
        assertEquals(ExtractedVerificationCode(code = "482910", expiryHint = "15 minutes"), result)
    }

    // ── HTML-only bodies ─────────────────────────────────────────────────────

    @Test
    fun extractsFromHtmlOnlyBodyIgnoringStylesAndHexColors() {
        val html =
            """
            <!DOCTYPE html>
            <html>
            <head>
                <style>
                    body { color: #109BE6; max-width: 1200px; font-size: 16px; }
                    .code { background: #202699; }
                </style>
            </head>
            <body>
                <p>Hello,</p>
                <p>Your&nbsp;verification&nbsp;code&nbsp;is:</p>
                <div class="code"><strong>482&nbsp;910</strong></div>
                <p>This code expires in 10 minutes.</p>
                <footer>&copy; 2026 Example Corp</footer>
            </body>
            </html>
            """.trimIndent()

        val result =
            VerificationCodeExtractor.extract(
                subject = "Verify your email",
                text = null,
                html = html,
            )
        assertEquals(ExtractedVerificationCode(code = "482910", expiryHint = "10 minutes"), result)
    }

    // ── False-positive rejection ─────────────────────────────────────────────

    @Test
    fun rejectsNormalNewsletterAndOrderEmailsWithoutOtpKeywords() {
        assertNull(
            VerificationCodeExtractor.extract(
                subject = "Order #8849201 shipped!",
                text = "Your package will arrive on 2026-12-16 at 13:35. Total: $1234. © 2026 Store.",
            ),
        )
        assertNull(
            VerificationCodeExtractor.extract(
                subject = "Weekly Digest — Issue 4829",
                text = "Read 1024 new articles today. Unsubscribe at https://example.com/u/998877",
            ),
        )
    }

    @Test
    fun rejectsDatesTimesHexColorsUrlsPhonesAndStandaloneYearsEvenWithKeyword() {
        assertNull(
            VerificationCodeExtractor.extract(
                text = "Your verification code was sent on 2026-12-16 at 13:35.",
            ),
        )
        assertNull(
            VerificationCodeExtractor.extract(
                text = "您的验证码已于2026年12月16日发送。",
            ),
        )
        assertNull(
            VerificationCodeExtractor.extract(
                text = "Request a new verification code in 2026.",
            ),
        )
        assertNull(
            VerificationCodeExtractor.extract(
                text = "Verification code button color is #109BE6 with width 1200px.",
            ),
        )
        assertNull(
            VerificationCodeExtractor.extract(
                text = "Click https://example.com/verify?token=482910 for your verification code.",
            ),
        )
        assertNull(
            VerificationCodeExtractor.extract(
                text = "If you didn't request a verification code, call 400-800-1234 or 13800138000.",
            ),
        )
    }

    @Test
    fun rejectsSubstringNonKeywordAndTechTokens() {
        // "footpath" contains "otp" as a substring — must NOT match
        assertNull(
            VerificationCodeExtractor.extract(
                text = "Meet at footpath 482910 tomorrow.",
            ),
        )
        // Tech tokens like SHA256 / HTML5 / BASE64 must NOT be extracted as alphanumeric codes
        assertNull(
            VerificationCodeExtractor.extract(
                text = "Security code verification uses SHA256 and BASE64.",
            ),
        )
    }
}
