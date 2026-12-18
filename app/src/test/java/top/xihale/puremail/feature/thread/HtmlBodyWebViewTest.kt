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
        surfaceHex = "#141218",
        surfaceContainerLowHex = "#1D1B20",
        onSurfaceHex = "#E6E0E9",
        onSurfaceVariantHex = "#CAC4D0",
        primaryHex = "#D0BCFF",
        primaryContainerHex = "#4F378B",
        onPrimaryContainerHex = "#EADDFF",
        outlineVariantHex = "#49454F",
    )

    private val lightPalette = HtmlThemePalette(
        isDark = false,
        surfaceHex = "#FEF7FF",
        surfaceContainerLowHex = "#F7F2FA",
        onSurfaceHex = "#1D1B20",
        onSurfaceVariantHex = "#49454F",
        primaryHex = "#6750A4",
        primaryContainerHex = "#EADDFF",
        onPrimaryContainerHex = "#21005D",
        outlineVariantHex = "#CAC4D0",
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
    fun buildStyledHtmlDocument_harmonizedDark_injectsMd3PaletteAndStripsBodyColorScheme() {
        val paypalBody = """
            <meta name="color-scheme" content="light dark">
            <style>body { background: #ffffff !important; color: #000000 !important; }</style>
            <table bgcolor="#ffffff"><tr><td><p>Code: <b>987654</b></p></td></tr></table>
        """.trimIndent()

        val doc = buildStyledHtmlDocument(
            bodyHtml = paypalBody,
            allowRemoteImages = false,
            forceLightMode = false,
            palette = darkPalette,
        )

        assertTrue(doc.contains("""<meta name="color-scheme" content="dark" />"""))
        assertFalse(doc.contains("""content="light dark""""))
        assertTrue(doc.contains("""<style id="om-md3-theme">"""))
        assertTrue(doc.contains("margin: 0 !important;"))
        assertTrue(doc.contains("padding: 12px 0 !important;"))
        assertTrue(doc.contains("width: 100% !important;"))
        assertTrue(doc.contains("max-width: 100% !important;"))
        assertTrue(doc.contains("box-sizing: border-box !important;"))
        assertTrue(doc.contains("background-color: #141218 !important;"))
        assertTrue(doc.contains("color: #E6E0E9 !important;"))
        assertTrue(doc.contains("background-color: transparent !important;"))
        assertTrue(doc.contains("background-image: none !important;"))
        assertTrue(doc.contains("color: inherit !important;"))
        assertTrue(doc.contains("border-color: #49454F !important;"))
        assertTrue(doc.contains("color: #D0BCFF !important;"))
        assertTrue(doc.contains("background-color: #4F378B !important;"))
        assertTrue(doc.contains("color: #EADDFF !important;"))
        assertTrue(doc.contains("background-color: #1D1B20 !important;"))
        // Harmonized override style must appear AFTER the email body so it wins the cascade.
        assertTrue(doc.indexOf("""<style id="om-md3-theme">""") > doc.indexOf("Code: <b>987654</b>"))
    }

    @Test
    fun buildStyledHtmlDocument_harmonizedLight_usesLightColorSchemeAndMd3Palette() {
        val doc = buildStyledHtmlDocument(
            bodyHtml = "<p>Hello light theme</p>",
            allowRemoteImages = true,
            forceLightMode = false,
            palette = lightPalette,
        )

        assertTrue(doc.contains("""<meta name="color-scheme" content="light" />"""))
        assertTrue(doc.contains("""<style id="om-md3-theme">"""))
        assertTrue(doc.contains("background-color: #FEF7FF !important;"))
        assertTrue(doc.contains("color: #1D1B20 !important;"))
        assertFalse(doc.contains("""img[src^="http://" i]"""))
    }

    @Test
    fun buildStyledHtmlDocument_forceLightMode_preservesOriginalStylingWithoutWrapperOverride() {
        val doc = buildStyledHtmlDocument(
            bodyHtml = """<div style="background:#ffeeaa"><p>Newsletter</p></div>""",
            allowRemoteImages = false,
            forceLightMode = true,
            palette = darkPalette,
        )

        assertTrue(doc.contains("""<meta name="color-scheme" content="light" />"""))
        assertTrue(doc.contains("margin: 0 !important;"))
        assertTrue(doc.contains("padding: 14px 16px !important;"))
        assertTrue(doc.contains("background-color: #ffffff;"))
        assertTrue(doc.contains("color: #1c1b1f;"))
        assertFalse(doc.contains("""<style id="om-md3-theme">"""))
        assertTrue(doc.contains("""img[src^="http://" i]"""))
    }

    @Test
    fun buildStyledHtmlDocument_wrapsBodyInPuremailRootAndAvoidsHtmlPaddingRunaway() {
        val doc = buildStyledHtmlDocument(
            bodyHtml = """<table height="100%"><tr><td><pre>License key block</pre></td></tr></table>""",
            allowRemoteImages = false,
            forceLightMode = false,
            palette = darkPalette,
        )

        assertTrue(doc.contains("""<body><div id="puremail-body-root">"""))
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
    fun layoutNormalizeAndMeasureJs_targetsRootBoundingRectAndClampsSpacersAndPadding() {
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("getElementById('puremail-body-root')"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("getBoundingClientRect().height"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("setProperty('display', 'none', 'important')"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("setProperty('padding-left'"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("setProperty('padding-right'"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("isAutoCentered"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("om-cta-btn"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("root.dataset.omNormalized"))
    }

    @Test
    fun buildStyledHtmlDocument_enablesHorizontalScrollAndAvoidsBluntInlineLinkPillSelector() {
        val doc = buildStyledHtmlDocument(
            bodyHtml = """<p><a href="https://gitguardian.com" style="padding:0;background:transparent">GitGuardian</a></p>""",
            allowRemoteImages = false,
            forceLightMode = false,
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
