package top.xihale.puremail.feature.thread

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageTranslationHelperTest {
    @Test
    fun extractTranslationText_prefersPlainTextAndPrependsSubject() {
        val result =
            MessageTranslationHelper.extractTranslationText(
                subject = "Weekly Update",
                bodyText = "Hello team,\nHere is our summary.",
                bodyHtml = "<p>Ignored HTML body</p>",
            )
        assertEquals("Weekly Update\n\nHello team,\nHere is our summary.", result)
    }

    @Test
    fun extractTranslationText_stripsHtmlAndDecodesEntities() {
        val result =
            MessageTranslationHelper.extractTranslationText(
                subject = null,
                bodyText = "   ",
                bodyHtml =
                    """
                    <html><head><style>body{color:red;}</style></head>
                    <body><script>alert(1)</script><p>Hello &amp; welcome!</p><div>Line 2 &quot;quoted&quot;</div></body></html>
                    """.trimIndent(),
            )
        assertFalse(result.contains("color:red"))
        assertFalse(result.contains("alert(1)"))
        assertTrue(result.contains("Hello & welcome!"))
        assertTrue(result.contains("Line 2 \"quoted\""))
    }

    @Test
    fun extractTranslationText_returnsEmptyWhenNoBodyContent() {
        val result =
            MessageTranslationHelper.extractTranslationText(
                subject = "Only subject",
                bodyText = "",
                bodyHtml = "<style>p{}</style>",
            )
        assertEquals("", result)
    }

    @Test
    fun extractTranslationText_truncatesToMaxChars() {
        val longText = "a".repeat(MessageTranslationHelper.MAX_TRANSLATION_CHARS + 500)
        val result =
            MessageTranslationHelper.extractTranslationText(
                subject = null,
                bodyText = longText,
                bodyHtml = null,
            )
        assertEquals(MessageTranslationHelper.MAX_TRANSLATION_CHARS, result.length)
    }

    @Test
    fun selectUniqueTranslateActivities_deduplicatesAgainstExistingAndSelf() {
        val extras =
            MessageTranslationHelper.selectUniqueTranslateActivities(
                translatePackagesAndNames =
                    listOf(
                        "com.google.android.apps.translate" to ".TranslateActivity",
                        "com.example.onlytranslate" to ".MainActivity",
                        "com.example.onlytranslate" to ".AltActivity",
                        "org.example.translator" to ".RunActivity",
                    ),
                existingPackages =
                    setOf(
                        "com.google.android.apps.translate",
                        "com.deepl.mobiletranslator",
                    ),
            )
        assertEquals(
            listOf(
                "com.example.onlytranslate" to ".MainActivity",
                "org.example.translator" to ".RunActivity",
            ),
            extras,
        )
    }
}
