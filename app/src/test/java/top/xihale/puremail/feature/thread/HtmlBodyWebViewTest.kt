package top.xihale.puremail.feature.thread

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlBodyWebViewTest {

    private val darkPalette = HtmlThemePalette(
        isDark = true,
        surfaceHex = "#242932",
        surfaceContainerLowHex = "#2C323D",
        onSurfaceHex = "#F2F4F8",
        onSurfaceVariantHex = "#9AA3B2",
        primaryHex = "#4C96FF",
        onPrimaryHex = "#002B66",
        primaryContainerHex = "#1E3252",
        onPrimaryContainerHex = "#BFD9FF",
        outlineVariantHex = "#313844",
    )

    private val lightPalette = HtmlThemePalette(
        isDark = false,
        surfaceHex = "#FFFFFF",
        surfaceContainerLowHex = "#F5F6F8",
        onSurfaceHex = "#1C2129",
        onSurfaceVariantHex = "#667085",
        primaryHex = "#2D7FF9",
        onPrimaryHex = "#FFFFFF",
        primaryContainerHex = "#E8F1FF",
        onPrimaryContainerHex = "#0B3D91",
        outlineVariantHex = "#E4E7EC",
    )

    @Test
    fun colorToCssHex_formatsRgbAndMasksAlpha() {
        assertEquals("#141218", colorToCssHex(0xFF141218.toInt()))
        assertEquals("#FFFFFF", colorToCssHex(0xFFFFFFFF.toInt()))
        assertEquals("#000000", colorToCssHex(0x80000000.toInt()))
        assertEquals("#0B57D0", colorToCssHex(0xFF0B57D0.toInt()))
    }

    @Test
    fun stripColorSchemeMeta_removesPayPalAndVariants() {
        val input = """
            <meta name="color-scheme" content="light dark">
            <meta name='supported-color-schemes' content='light dark' />
            <META CONTENT="light dark" NAME="color-scheme">
            <meta name=color-scheme content="dark">
            <meta name="viewport" content="width=device-width">
            <p>Your PayPal security code is 123456</p>
        """.trimIndent()

        val cleaned = stripColorSchemeMeta(input)
        assertFalse(cleaned.contains("color-scheme", ignoreCase = true))
        assertTrue(cleaned.contains("""<meta name="viewport" content="width=device-width">"""))
        assertTrue(cleaned.contains("Your PayPal security code is 123456"))
    }

    @Test
    fun stripClientPreheadersAndZeroWidth_removesHiddenPreheadersAndSpacerFloods() {
        val input = """
            <div style="display:none;max-height:0;overflow:hidden">Hidden preheader text</div>
            <span style="font-size:0px;opacity:0">Zero size preview</span>
            <p>Hello&zwnj;&nbsp;&zwnj;&nbsp;&zwnj;&nbsp;&zwnj;&nbsp;world</p>
        """.trimIndent()

        val cleaned = stripClientPreheadersAndZeroWidth(input)
        assertFalse(cleaned.contains("Hidden preheader text"))
        assertFalse(cleaned.contains("Zero size preview"))
        assertFalse(cleaned.contains("&zwnj;"))
        assertTrue(cleaned.contains("<p>Helloworld</p>"))
    }

    @Test
    fun collapseQuotedReplies_handlesGmailAppleOutlookAndLocalizedOnWrote() {
        val appleMail = """<p>Sounds good!</p><blockquote type="cite"><p>Previous message</p></blockquote>"""
        val appleCollapsed = collapseQuotedReplies(appleMail)
        assertTrue(appleCollapsed.contains("""<details class="om-quote">"""))
        assertTrue(appleCollapsed.indexOf("Sounds good!") < appleCollapsed.indexOf("""<details class="om-quote">"""))

        val outlook = """<p>Confirmed.</p><div id="divRplyFwdMsg"><p>From: Alice</p></div>"""
        assertTrue(collapseQuotedReplies(outlook).contains("""<details class="om-quote">"""))

        val enWrote = """<p>Thanks!</p><div>On Mon, Dec 18, 2026 at 10:00 AM Alice wrote:</div><blockquote>Hi</blockquote>"""
        assertTrue(collapseQuotedReplies(enWrote).contains("""<details class="om-quote">"""))

        val zhWrote = """<p>收到，谢谢！</p><div>在 2026年12月18日，Alice 写道：</div><blockquote>你好</blockquote>"""
        assertTrue(collapseQuotedReplies(zhWrote).contains("""<details class="om-quote">"""))

        // Never collapse when there is no visible content before the quote marker
        val quoteOnly = """<blockquote type="cite"><p>Only quoted content</p></blockquote>"""
        assertFalse(collapseQuotedReplies(quoteOnly).contains("""<details class="om-quote">"""))
    }

    @Test
    fun buildStyledHtmlDocument_cleanDark_injectsMd3PaletteCspAndCleanReaderRules() {
        val paypalBody = """
            <meta name="color-scheme" content="light dark">
            <div style="display:none">Secret preheader</div>
            <style>body { background: #ffffff !important; color: #000000 !important; }</style>
            <table bgcolor="#ffffff"><tr><td><p>Code: <b>987654</b></p></td></tr></table>
        """.trimIndent()

        val doc = buildStyledHtmlDocument(
            bodyHtml = paypalBody,
            allowRemoteImages = false,
            renderMode = HtmlRenderMode.CLEAN,
            palette = darkPalette,
        )

        assertTrue(doc.contains("script-src 'none'"))
        assertTrue(doc.contains("""data-om-mode="clean""""))
        assertTrue(doc.contains("""data-om-remote-images="0""""))
        assertTrue(doc.contains("""<meta name="color-scheme" content="dark" />"""))
        assertFalse(doc.contains("""content="light dark""""))
        assertFalse(doc.contains("Secret preheader"))
        assertTrue(doc.contains("""<style id="om-md3-theme">"""))
        assertTrue(doc.contains("background-color: #242932 !important;"))
        assertTrue(doc.contains("color: #F2F4F8 !important;"))
        assertTrue(doc.contains("background-color: transparent !important;"))
        assertTrue(doc.contains("background-image: none !important;"))
        assertTrue(doc.contains("color: inherit !important;"))
        assertTrue(doc.contains("border-color: #313844 !important;"))
        assertTrue(doc.contains("color: #4C96FF !important;"))
        assertTrue(doc.contains("background-color: #4C96FF !important;"))
        assertTrue(doc.contains("color: #002B66 !important;"))
        assertTrue(doc.contains("border-radius: 12px !important;"))
        assertTrue(doc.contains("padding: 10px 20px !important;"))
        assertTrue(doc.contains("table.om-layout-table"))
        assertTrue(doc.contains("table.om-data-table"))
        assertTrue(doc.contains("font-variant-numeric: tabular-nums !important;"))
        assertTrue(doc.contains("details:not(.om-quote):not(.om-footer-collapse)"))
        assertTrue(doc.contains("details.om-footer-collapse"))
        // Clean Reader override style must appear AFTER the email body so it wins the cascade.
        assertTrue(doc.indexOf("""<style id="om-md3-theme">""") > doc.indexOf("Code: <b>987654</b>"))
    }

    @Test
    fun buildStyledHtmlDocument_cleanLight_usesLightColorSchemeAndMd3Palette() {
        val doc = buildStyledHtmlDocument(
            bodyHtml = "<p>Hello light theme</p>",
            allowRemoteImages = true,
            renderMode = HtmlRenderMode.CLEAN,
            palette = lightPalette,
        )

        assertTrue(doc.contains("script-src 'none'"))
        assertTrue(doc.contains("""data-om-mode="clean""""))
        assertTrue(doc.contains("""data-om-remote-images="1""""))
        assertTrue(doc.contains("""<meta name="color-scheme" content="light" />"""))
        assertTrue(doc.contains("""<style id="om-md3-theme">"""))
        assertTrue(doc.contains("background-color: #FFFFFF !important;"))
        assertTrue(doc.contains("color: #1C2129 !important;"))
        assertTrue(doc.contains("background-color: #2D7FF9 !important;"))
        assertFalse(doc.contains("""img[src^="http://" i]"""))
    }

    @Test
    fun buildStyledHtmlDocument_originalMode_preservesOriginalStylingAndCspOnWhitePaper() {
        val doc = buildStyledHtmlDocument(
            bodyHtml = """<div style="background:#ffeeaa"><p>Newsletter</p></div>""",
            allowRemoteImages = false,
            renderMode = HtmlRenderMode.ORIGINAL,
            palette = darkPalette,
        )

        assertTrue(doc.contains("script-src 'none'"))
        assertTrue(doc.contains("""data-om-mode="original""""))
        assertTrue(doc.contains("""<meta name="color-scheme" content="light" />"""))
        assertTrue(doc.contains("margin: 0 !important;"))
        assertTrue(doc.contains("padding: 14px 16px !important;"))
        assertTrue(doc.contains("background-color: #ffffff;"))
        assertTrue(doc.contains("color: #1c1b1f;"))
        assertFalse(doc.contains("""<style id="om-md3-theme">"""))
        assertTrue(doc.contains("""img[src^="http://" i]"""))
        assertTrue(doc.contains("""<div style="background:#ffeeaa"><p>Newsletter</p></div>"""))
    }

    @Test
    fun buildStyledHtmlDocument_wrapsBodyInPuremailRootAndAvoidsHtmlPaddingRunaway() {
        val doc = buildStyledHtmlDocument(
            bodyHtml = """<table height="100%"><tr><td><pre>License key block</pre></td></tr></table>""",
            allowRemoteImages = false,
            renderMode = HtmlRenderMode.CLEAN,
            palette = darkPalette,
        )

        assertTrue(doc.contains("""<body><div id="puremail-body-root" data-om-mode="clean" data-om-remote-images="0">"""))
        assertTrue(doc.contains("display: flow-root !important;"))
        assertTrue(doc.contains("height: auto !important;"))
        assertTrue(doc.contains("min-height: 0 !important;"))
        // html must keep padding: 0 so root padding never inflates WebView height
        assertFalse(doc.contains("html, body {\n            margin: 0 !important;\n            padding: 12px 0 !important;"))
        // td/th must use break-word rather than anywhere to prevent 1-char vertical columns
        assertTrue(doc.contains("overflow-wrap: break-word;"))
        assertTrue(doc.contains("td:empty, th:empty"))
    }

    @Test
    fun layoutNormalizeAndMeasureJs_containsCleanReaderPassesAndHeightMeasurement() {
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("getElementById('puremail-body-root')"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("getAttribute('data-om-mode')"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("getBoundingClientRect().height"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("setProperty('display', 'none', 'important')"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("setProperty('padding-left'"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("setProperty('padding-right'"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("isAutoCentered"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("om-cta-btn"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("om-cta-wrap"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("om-layout-table"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("om-data-table"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("om-inline-icon"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("om-footer-collapse"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("root.dataset.omNormalized"))
    }

    @Test
    fun layoutNormalizeAndMeasureJs_guardsFooterCollapseCtaContrastAndThDataTables() {
        // 1. Steam receipt regression: footer collapse must enforce size/ratio/preceding-content
        //    guards and refuse inserting <details> into TABLE/TBODY/TR structural containers.
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("isTableStructTag"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("precedingTextLen >= 80"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("bText.length <= 360"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("totalDocTextLen * 0.35"))

        // 2. GitHub CI CTA contrast regression: harmonizeCta must strip inline background/color
        //    properties and enforce --om-primary / --om-on-primary with !important.
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("removeProperty('background-color')"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("removeProperty('color')"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("setProperty('background-color', 'var(--om-primary)', 'important')"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("setProperty('color', 'var(--om-on-primary)', 'important')"))

        // 3. GitHub CI <th> data table regression: allow div/p inside <th>-headed tables
        //    (avgCellLen <= 120) and check body <td> rows when pruning empty icon columns.
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("isThDataTable"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("avgCellLen <= 120"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("rowsToCheck"))

        // 4. Steam/MJML `td style="font-size:0pt; line-height:0pt"` wrapper regression:
        //    never hide table/structural/visible-child wrappers on font-size < 1.5, and never
        //    hide solely on Outlook-only `mso-hide:all`.
        assertFalse(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("mso-hide:all"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("isTableWrapper || hasStructuralChild || hasVisibleFontChild"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("pe.style.removeProperty('font-size')"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("pe.style.removeProperty('line-height')"))
    }

    @Test
    fun stripClientPreheadersAndZeroWidth_preservesSteamZeroPtTdWrapper() {
        val steamHtml = """
            <table><tr>
              <td class="td" style="width:775px; min-width:775px; font-size:0pt; line-height:0pt;">
                <table><tr><td style="font-size:16px">Thank you for your Steam purchase!</td></tr></table>
              </td>
            </tr></table>
        """.trimIndent()
        val cleaned = stripClientPreheadersAndZeroWidth(steamHtml)
        assertTrue(cleaned.contains("Thank you for your Steam purchase!"))
    }

    @Test
    fun buildStyledHtmlDocument_enablesHorizontalScrollAndAvoidsBluntInlineLinkPillSelector() {
        val doc = buildStyledHtmlDocument(
            bodyHtml = """<p><a href="https://gitguardian.com" style="padding:0;background:transparent">GitGuardian</a></p>""",
            allowRemoteImages = false,
            renderMode = HtmlRenderMode.CLEAN,
            palette = darkPalette,
        )

        assertTrue(doc.contains("a.om-cta-btn"))
        assertFalse(doc.contains("""a[style*="padding"]"""))
        assertFalse(doc.contains("""a[style*="background"]"""))
        assertTrue(doc.contains("overflow-x: auto !important;"))
        assertFalse(doc.contains("overflow-x: hidden !important;"))
    }

    @Test
    fun parseMeasuredCssHeight_handlesNumbersFloatsAndInvalidValues() {
        assertEquals(420, parseMeasuredCssHeight("420"))
        assertEquals(421, parseMeasuredCssHeight("420.2"))
        assertEquals(315, parseMeasuredCssHeight("\"314.8\""))
        assertEquals(0, parseMeasuredCssHeight("null"))
        assertEquals(0, parseMeasuredCssHeight("undefined"))
        assertEquals(0, parseMeasuredCssHeight("-12"))
        assertEquals(0, parseMeasuredCssHeight(null))
        assertEquals(MAX_MEASURED_HEIGHT_CSS_PX, parseMeasuredCssHeight("99999999"))
        assertEquals(0, parseMeasuredCssHeight("Infinity"))
        assertEquals(0, parseMeasuredCssHeight("NaN"))
    }

    @Test
    fun clampMeasuredHeightDp_enforcesMinAndMaxBounds() {
        assertEquals(48.dp, clampMeasuredHeightDp(0))
        assertEquals(48.dp, clampMeasuredHeightDp(12))
        assertEquals(640.dp, clampMeasuredHeightDp(640))
        assertEquals(20_000.dp, clampMeasuredHeightDp(250_000))
    }

    @Test
    fun jsLinkDisplayTextHelpers_quoteParseAndDetectPhishing() {
        assertEquals("\"https://a.test/?q=\\\"x\\\"\\n\"", quoteJsString("https://a.test/?q=\"x\"\n"))
        assertEquals("https://paypal.com", parseJsStringResult("\"https://paypal.com\""))
        assertEquals("Click \"here\"", parseJsStringResult("\"Click \\\"here\\\"\""))
        assertNull(parseJsStringResult("null"))
        assertNull(parseJsStringResult("undefined"))
        assertNull(parseJsStringResult("\"   \""))

        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("__omLastClickedLink"))
        val resolverJs = buildResolveClickedLinkTextJs("https://evil.example/login?x=\"1\"")
        assertTrue(resolverJs.contains("__omLastClickedLink"))
        assertTrue(resolverJs.contains("\\\"1\\\""))

        val extracted = parseJsStringResult("\"https://paypal.com/verify\"")
        assertTrue(HtmlSafetyPolicy.isSuspiciousLink(displayText = extracted, href = "https://evil.example/login"))
        assertFalse(HtmlSafetyPolicy.isSuspiciousLink(displayText = extracted, href = "https://paypal.com/verify"))
        assertTrue(HtmlSafetyPolicy.isSuspiciousLink(displayText = null, href = "https://xn--pple-43d.com/login"))
        assertFalse(HtmlSafetyPolicy.isSuspiciousLink(displayText = null, href = "https://example.com/safe"))
    }

    @Test
    fun shouldHandleExternalNavigation_requiresUserGesture() {
        assertTrue(shouldHandleExternalNavigation("https://example.com", hasGesture = true))
        assertFalse(shouldHandleExternalNavigation("https://example.com", hasGesture = false))
        assertFalse(shouldHandleExternalNavigation("javascript:alert(1)", hasGesture = true))
        assertFalse(shouldHandleExternalNavigation(null, hasGesture = true))
    }
}
