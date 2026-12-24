package top.xihale.puremail.feature.thread

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlSecurityAndClassifierTest {
    // ---- HtmlComplexityClassifier ----

    @Test
    fun classifier_allowsBlankAndSimpleRichTextHtml() {
        assertTrue(HtmlComplexityClassifier.canRenderNatively(""))
        assertTrue(HtmlComplexityClassifier.canRenderNatively("   "))
        assertTrue(
            HtmlComplexityClassifier.canRenderNatively(
                """
                <div dir="ltr">
                  <h1>Release Notes</h1>
                  <p>Hello <b>world</b>, <strong>bold</strong>, <i>italic</i>, <em>emphasis</em>,
                  <u>underline</u>, <s>strike</s>.</p>
                  <p>Visit <a href="https://example.com">our site</a>.<br/>Line two.</p>
                  <blockquote>Quoted message text</blockquote>
                  <ul><li>Item 1</li><li>Item 2</li></ul>
                  <ol><li>First</li></ol>
                  <span>Plain span</span>
                </div>
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun classifier_rejectsComplexLayoutAndMediaTags() {
        val complexSnippets =
            listOf(
                "<table><tr><td>Cell</td></tr></table>",
                "<TABLE class=\"layout\"><tr><td>Newsletter</td></tr></TABLE>",
                "<p>See photo: <img src=\"https://example.com/a.png\"></p>",
                "<IMG src=\"cid:logo\" />",
                "<style>body { color: red; }</style><p>Hi</p>",
                "<svg viewBox=\"0 0 10 10\"><circle cx=\"5\" cy=\"5\" r=\"4\"/></svg>",
                "<canvas id=\"c\"></canvas>",
                "<video src=\"https://example.com/v.mp4\"></video>",
                "<audio src=\"https://example.com/a.mp3\"></audio>",
                "<center>Centered heading</center>",
                "<pre>const x = 1;</pre>",
                "<code>inline()</code>",
                "<hr/>",
                "<font color=\"#000000\">Dark text</font>",
                "<font face=\"Arial\" COLOR=\"#333\">Legacy font</font>",
                "<div align=\"center\">Aligned</div>",
            )
        for (snippet in complexSnippets) {
            assertFalse("Expected false for: $snippet", HtmlComplexityClassifier.canRenderNatively(snippet))
        }
    }

    @Test
    fun classifier_rejectsInlineStyleAndBackgroundAttributesAndEmbeddedImages() {
        val complexSnippets =
            listOf(
                "<p style=\"color: red;\">Styled</p>",
                "<div STYLE = \"padding: 8px\">Styled with spaces</div>",
                "<body bgcolor=\"#ffffff\"><p>Hi</p></body>",
                "<div background=\"https://example.com/bg.png\">Hi</div>",
                "<p>Inline data:image/png;base64,iVBORw0KGgo=</p>",
                "<p>Inline cid:12345@mail.example.com</p>",
            )
        for (snippet in complexSnippets) {
            assertFalse("Expected false for: $snippet", HtmlComplexityClassifier.canRenderNatively(snippet))
        }
    }

    // ---- HtmlSafetyPolicy.buildCspHeader ----

    @Test
    fun cspHeader_blocksRemoteImagesWhenDisabled() {
        val csp = HtmlSafetyPolicy.buildCspHeader(allowRemoteImages = false)
        assertEquals(
            "default-src 'none'; script-src 'none'; object-src 'none'; frame-src 'none'; " +
                "form-action 'none'; base-uri 'none'; style-src 'unsafe-inline'; " +
                "img-src data: cid:; font-src 'none'; media-src 'none'; connect-src 'none';",
            csp,
        )
        assertFalse(csp.contains("https:"))
    }

    @Test
    fun cspHeader_allowsOnlyHttpsImagesWhenEnabled() {
        val csp = HtmlSafetyPolicy.buildCspHeader(allowRemoteImages = true)
        assertEquals(
            "default-src 'none'; script-src 'none'; object-src 'none'; frame-src 'none'; " +
                "form-action 'none'; base-uri 'none'; style-src 'unsafe-inline'; " +
                "img-src data: cid: https:; font-src 'none'; media-src 'none'; connect-src 'none';",
            csp,
        )
        assertTrue(csp.contains("script-src 'none'"))
        assertTrue(csp.contains("img-src data: cid: https:;"))
    }

    // ---- HtmlSafetyPolicy.shouldAllowSubresourceRequest ----

    @Test
    fun subresourceFirewall_alwaysAllowsInlineAndAboutBlank() {
        val alwaysAllowed =
            listOf(
                "about:blank",
                "ABOUT:BLANK",
                "data:image/png;base64,abc123",
                "cid:inline-logo@example.com",
            )
        for (url in alwaysAllowed) {
            assertTrue("Should allow when blocked: $url", HtmlSafetyPolicy.shouldAllowSubresourceRequest(url, false))
            assertTrue("Should allow when enabled: $url", HtmlSafetyPolicy.shouldAllowSubresourceRequest(url, true))
        }
    }

    @Test
    fun subresourceFirewall_deniesNullBlankAndAllNetworkWhenBlocked() {
        assertFalse(HtmlSafetyPolicy.shouldAllowSubresourceRequest(null, false))
        assertFalse(HtmlSafetyPolicy.shouldAllowSubresourceRequest("", false))
        assertFalse(HtmlSafetyPolicy.shouldAllowSubresourceRequest("   ", true))

        val deniedWhenBlocked =
            listOf(
                "https://cdn.example.com/photo.jpg",
                "http://cdn.example.com/photo.jpg",
                "file:///etc/passwd",
                "content://com.android.contacts/data",
                "ftp://example.com/file.png",
                "javascript:alert(1)",
            )
        for (url in deniedWhenBlocked) {
            assertFalse("Should deny when blocked: $url", HtmlSafetyPolicy.shouldAllowSubresourceRequest(url, false))
        }
    }

    @Test
    fun subresourceFirewall_whenRemoteImagesAllowed_permitsOnlyHttpsImageResources() {
        assertTrue(HtmlSafetyPolicy.shouldAllowSubresourceRequest("https://cdn.example.com/photo.jpg", true))
        assertTrue(HtmlSafetyPolicy.shouldAllowSubresourceRequest("https://cdn.example.com/img?id=99#top", true))
        assertTrue(HtmlSafetyPolicy.shouldAllowSubresourceRequest("https://images.example.com/banner.webp?w=600", true))

        val deniedSchemes =
            listOf(
                "http://cdn.example.com/photo.jpg",
                "file:///data/data/top.xihale.puremail/files/secret",
                "content://top.xihale.puremail.provider/item",
                "ftp://cdn.example.com/photo.jpg",
                "javascript:alert(1)",
                "https://",
            )
        for (url in deniedSchemes) {
            assertFalse("Should deny scheme: $url", HtmlSafetyPolicy.shouldAllowSubresourceRequest(url, true))
        }

        val deniedNonImageExtensions =
            listOf(
                "https://cdn.example.com/tracker.js",
                "https://cdn.example.com/module.mjs?v=2",
                "https://cdn.example.com/styles.CSS#hash",
                "https://cdn.example.com/font.woff",
                "https://cdn.example.com/font.woff2",
                "https://cdn.example.com/font.ttf",
                "https://cdn.example.com/font.otf",
                "https://cdn.example.com/clip.mp4",
                "https://cdn.example.com/clip.webm",
                "https://cdn.example.com/audio.mp3",
                "https://cdn.example.com/payload.wasm",
            )
        for (url in deniedNonImageExtensions) {
            assertFalse("Should deny non-image extension: $url", HtmlSafetyPolicy.shouldAllowSubresourceRequest(url, true))
        }
    }

    // ---- HtmlSafetyPolicy.isSuspiciousLink & isAllowedExternalScheme ----

    @Test
    fun suspiciousLink_detectsPunycodeHosts() {
        assertTrue(HtmlSafetyPolicy.isSuspiciousLink("Apple", "https://xn--pple-43d.com/login"))
        assertTrue(HtmlSafetyPolicy.isSuspiciousLink(null, "https://sub.xn--80ak6aa92e.com/"))
        assertTrue(HtmlSafetyPolicy.isSuspiciousLink("Sign in", "https://XN--PAYPAL-123.com/verify"))
    }

    @Test
    fun suspiciousLink_detectsMismatchedDisplayUrlHost() {
        assertTrue(
            HtmlSafetyPolicy.isSuspiciousLink(
                displayText = "https://paypal.com/security",
                href = "https://evil-phish.example/login",
            ),
        )
        assertTrue(
            HtmlSafetyPolicy.isSuspiciousLink(
                displayText = "paypal.com/verify",
                href = "https://paypal.com.evil.example/verify",
            ),
        )
        assertTrue(
            HtmlSafetyPolicy.isSuspiciousLink(
                displayText = "www.bank.com",
                href = "https://login-bank.evil.org",
            ),
        )
    }

    @Test
    fun suspiciousLink_allowsLegitimateLinks() {
        assertFalse(HtmlSafetyPolicy.isSuspiciousLink("Click here", "https://example.com/docs"))
        assertFalse(HtmlSafetyPolicy.isSuspiciousLink("Read the report.", "https://example.com/report"))
        assertFalse(HtmlSafetyPolicy.isSuspiciousLink("https://example.com/path", "https://example.com/other"))
        assertFalse(HtmlSafetyPolicy.isSuspiciousLink("example.com", "https://www.example.com/home"))
        assertFalse(HtmlSafetyPolicy.isSuspiciousLink("support@example.com", "mailto:support@example.com"))
        assertFalse(HtmlSafetyPolicy.isSuspiciousLink(null, "https://example.com"))
    }

    @Test
    fun externalSchemeValidation_allowsOnlyHttpHttpsMailto() {
        assertTrue(HtmlSafetyPolicy.isAllowedExternalScheme("https://example.com"))
        assertTrue(HtmlSafetyPolicy.isAllowedExternalScheme("http://example.com"))
        assertTrue(HtmlSafetyPolicy.isAllowedExternalScheme("mailto:user@example.com"))

        assertFalse(HtmlSafetyPolicy.isAllowedExternalScheme("javascript:alert(1)"))
        assertFalse(HtmlSafetyPolicy.isAllowedExternalScheme("file:///etc/passwd"))
        assertFalse(HtmlSafetyPolicy.isAllowedExternalScheme("content://media/external"))
        assertFalse(HtmlSafetyPolicy.isAllowedExternalScheme("intent://scan/#Intent;end"))
        assertFalse(HtmlSafetyPolicy.isAllowedExternalScheme(null))
        assertFalse(HtmlSafetyPolicy.isAllowedExternalScheme(""))
    }
}
