package top.xihale.puremail.feature.thread

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.theme.OpenMailboxDarkColorScheme

class HtmlBodyWebViewTest {
    private val darkPalette =
        HtmlThemePalette(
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

    private val lightPalette =
        HtmlThemePalette(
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
        val input =
            """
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
        val input =
            """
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

        val zhGmailWrote = """<p>好的</p><div>hale xi &lt;xihale210@gmail.com&gt; 于2026年12月20日周日 13:33写道：</div><blockquote>你好</blockquote>"""
        val zhGmailCollapsed = collapseQuotedReplies(zhGmailWrote)
        assertTrue(zhGmailCollapsed.contains("""<details class="om-quote">"""))
        assertTrue(zhGmailCollapsed.indexOf("好的") < zhGmailCollapsed.indexOf("""<details class="om-quote">"""))

        val modernQqQuote =
            """
            <div>Hi~ 后续我再优化更新一次版本~</div>
            <div><div style="font-size:12px;"><b>原始邮件</b></div><div><b>发件人:</b> xihale &lt;xihale.top@qq.com&gt;</div><div><b>发件时间:</b> 2026年12月16日 09:58</div></div>
            """.trimIndent()
        val modernQqCollapsed = collapseQuotedReplies(modernQqQuote)
        assertTrue(modernQqCollapsed.contains("""<details class="om-quote">"""))
        assertTrue(modernQqCollapsed.indexOf("优化更新一次版本") < modernQqCollapsed.indexOf("""<details class="om-quote">"""))

        val modernQqFlexTableQuote =
            """
            <div>谢谢</div>
            <div style="display:flex;align-items:center;"><div style="font-size:12px;">原始邮件</div><hr style="flex-grow:1;"></div>
            <table><tr><td><span>发件人</span>：</td><td>xihale &lt;xihale.top@qq.com&gt;</td></tr></table>
            """.trimIndent()
        val modernQqFlexCollapsed = collapseQuotedReplies(modernQqFlexTableQuote)
        assertTrue(modernQqFlexCollapsed.contains("""<details class="om-quote">"""))
        assertTrue(modernQqFlexCollapsed.indexOf("谢谢") < modernQqFlexCollapsed.indexOf("""<details class="om-quote">"""))

        val proseMentioningOriginal = """<p>请参考原始邮件里的附件说明，谢谢！</p>"""
        assertFalse(collapseQuotedReplies(proseMentioningOriginal).contains("""<details class="om-quote">"""))

        // Never collapse when there is no visible content before the quote marker
        val quoteOnly = """<blockquote type="cite"><p>Only quoted content</p></blockquote>"""
        assertFalse(collapseQuotedReplies(quoteOnly).contains("""<details class="om-quote">"""))
    }

    @Test
    fun buildStyledHtmlDocument_cleanDark_injectsMd3PaletteCspAndCleanReaderRules() {
        val paypalBody =
            """
            <meta name="color-scheme" content="light dark">
            <div style="display:none">Secret preheader</div>
            <style>body { background: #ffffff !important; color: #000000 !important; }</style>
            <table bgcolor="#ffffff"><tr><td><p>Code: <b>987654</b></p></td></tr></table>
            """.trimIndent()

        val doc =
            buildStyledHtmlDocument(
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
        val doc =
            buildStyledHtmlDocument(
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
    fun buildStyledHtmlDocument_originalModeLight_preservesOriginalStylingAndCspOnWhitePaper() {
        val doc =
            buildStyledHtmlDocument(
                bodyHtml = """<div style="background:#ffeeaa"><p>Newsletter</p></div>""",
                allowRemoteImages = false,
                renderMode = HtmlRenderMode.ORIGINAL,
                palette = lightPalette,
            )

        assertTrue(doc.contains("script-src 'none'"))
        assertTrue(doc.contains("""data-om-mode="original""""))
        assertTrue(doc.contains("""data-om-dark="0""""))
        assertTrue(doc.contains("""<meta name="color-scheme" content="light" />"""))
        assertTrue(doc.contains("margin: 0 !important;"))
        assertTrue(doc.contains("padding: 14px 16px !important;"))
        assertTrue(doc.contains("background-color: #ffffff;"))
        assertTrue(doc.contains("color: #1c1b1f;"))
        assertFalse(doc.contains("""<style id="om-md3-theme">"""))
        assertFalse(doc.contains("""<style id="om-original-dark">"""))
        assertTrue(doc.contains("""img[src^="http://" i]"""))
        assertTrue(doc.contains("""<div style="background:#ffeeaa"><p>Newsletter</p></div>"""))
    }

    @Test
    fun buildStyledHtmlDocument_originalModeDark_usesDarkColorSchemeAndSurfaceWithoutCleanOverride() {
        val doc =
            buildStyledHtmlDocument(
                bodyHtml = """<div style="background:#ffeeaa"><p>Newsletter</p></div>""",
                allowRemoteImages = false,
                renderMode = HtmlRenderMode.ORIGINAL,
                palette = darkPalette,
            )

        assertTrue(doc.contains("script-src 'none'"))
        assertTrue(doc.contains("""data-om-mode="original""""))
        assertTrue(doc.contains("""data-om-dark="1""""))
        assertTrue(doc.contains("""<meta name="color-scheme" content="dark" />"""))
        assertTrue(doc.contains("margin: 0 !important;"))
        assertTrue(doc.contains("padding: 14px 16px !important;"))
        assertTrue(doc.contains("background-color: #242932;"))
        assertTrue(doc.contains("color: #F2F4F8;"))
        assertFalse(doc.contains("""<style id="om-md3-theme">"""))
        assertTrue(doc.contains("""<style id="om-original-dark">"""))
        val originalDarkStyleStart = doc.indexOf("""<style id="om-original-dark">""")
        val originalDarkStyleEnd = doc.indexOf("</style>", originalDarkStyleStart)
        val originalDarkStyle = doc.substring(originalDarkStyleStart, originalDarkStyleEnd)
        assertTrue(originalDarkStyle.contains("color-scheme: dark;"))
        assertTrue(originalDarkStyle.contains("--om-surface: #242932;"))
        assertTrue(originalDarkStyle.contains("--om-on-surface: #F2F4F8;"))
        assertTrue(originalDarkStyle.contains("--om-primary: #4C96FF;"))
        assertTrue(originalDarkStyle.contains("--om-outline-variant: #313844;"))
        assertTrue(originalDarkStyle.contains("background-color: #242932 !important;"))
        assertTrue(originalDarkStyle.contains("color: #F2F4F8 !important;"))
        assertFalse(originalDarkStyle.contains("background-color: transparent !important;"))
        assertFalse(originalDarkStyle.contains("color: inherit !important;"))
        assertTrue(doc.contains("""img[src^="http://" i]"""))
        assertTrue(doc.contains("""<div style="background:#ffeeaa"><p>Newsletter</p></div>"""))
    }

    @Test
    fun buildStyledHtmlDocument_wrapsBodyInPuremailRootAndAvoidsHtmlPaddingRunaway() {
        val doc =
            buildStyledHtmlDocument(
                bodyHtml = """<table height="100%"><tr><td><pre>License key block</pre></td></tr></table>""",
                allowRemoteImages = false,
                renderMode = HtmlRenderMode.CLEAN,
                palette = darkPalette,
            )

        assertTrue(doc.contains("""<body><div id="puremail-body-root" data-om-mode="clean" data-om-remote-images="0" data-om-dark="1">"""))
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
        // 1. Steam receipt regression: footer collapse must enforce preceding-content
        //    guards and never insert <details> directly inside TABLE/TBODY/TR structural containers.
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("isTableStructTag"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("precedingTextLen >= 40"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("bText.length <= 600"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("anchor.parentElement.insertBefore(footerDetails"))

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
    fun cleanReader_promotesHierarchyCardsKvTablesMutedInkAndPrunesNoise() {
        val doc =
            buildStyledHtmlDocument(
                bodyHtml = """<div style="background:#f3f4f6"><p>Order summary</p></div>""",
                allowRemoteImages = false,
                renderMode = HtmlRenderMode.CLEAN,
                palette = lightPalette,
            )
        assertTrue(doc.contains("#puremail-body-root .om-muted"))
        assertTrue(doc.contains("#puremail-body-root .om-callout-card"))
        assertTrue(doc.contains("table.om-kv-table"))
        assertTrue(doc.contains(".om-footer-row"))

        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("isMutedGrayColor"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("om-callout-card"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("om-kv-table"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("isShortStandalone"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("leadingChromeRe"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("isLinkHeavyBar"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("omOrigText"))
        // Ensure 16px regular body paragraphs are NOT forced bold as headings
        assertFalse(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("else if (fs >= 16 || te.tagName === 'H3')"))
    }

    @Test
    fun stripClientPreheadersAndZeroWidth_preservesSteamZeroPtTdWrapper() {
        val steamHtml =
            """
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
        val doc =
            buildStyledHtmlDocument(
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

    @Test
    fun shouldWebViewClaimHorizontalDrag_claimsOnlyWhenHorizontalAndScrollableInDirection() {
        // Horizontal drag with remaining scroll room -> WebView claims gesture
        assertTrue(shouldWebViewClaimHorizontalDrag(dx = -30f, dy = 5f, canScrollInDragDirection = true))
        assertTrue(shouldWebViewClaimHorizontalDrag(dx = 30f, dy = -4f, canScrollInDragDirection = true))

        // Horizontal drag at horizontal scroll edge -> yield to HorizontalPager
        assertFalse(shouldWebViewClaimHorizontalDrag(dx = -30f, dy = 5f, canScrollInDragDirection = false))
        assertFalse(shouldWebViewClaimHorizontalDrag(dx = 30f, dy = 5f, canScrollInDragDirection = false))

        // Vertical drag -> never claim horizontal intercept
        assertFalse(shouldWebViewClaimHorizontalDrag(dx = 5f, dy = 40f, canScrollInDragDirection = true))
        assertFalse(shouldWebViewClaimHorizontalDrag(dx = 0f, dy = 0f, canScrollInDragDirection = true))
    }

    @Test
    fun phase2Fixes_wideTablesPreWrapCtaContrastCalloutGuardMutedInkKvRowsAndHr() {
        val doc =
            buildStyledHtmlDocument(
                bodyHtml =
                    """
                    <table><tr><th>Item</th><th>Current</th><th>New</th><th>Effective</th></tr>
                    <tr><td>Standard</td><td>$0.015</td><td>$0.0185</td><td>January 1, 2027</td></tr></table>
                    <pre>Download: https://example.com/libero</pre>
                    <hr style="background:#fff;height:1px" />
                    """.trimIndent(),
                allowRemoteImages = false,
                renderMode = HtmlRenderMode.CLEAN,
                palette = darkPalette,
            )

        // 1. P0: Wide multi-column data table horizontal scroll container & readable column widths
        assertTrue(doc.contains("#puremail-body-root .om-table-scroll"))
        assertTrue(doc.contains("width: max-content !important;"))
        assertTrue(doc.contains("min-width: 96px !important;"))
        assertTrue(doc.contains("word-break: normal !important;"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("om-table-scroll"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("visibleCols >= 3"))

        // 2. P0: <pre> wraps cleanly without right-edge clipping + bare URL auto-linkification
        assertTrue(doc.contains("white-space: pre-wrap !important;"))
        assertFalse(doc.contains("white-space: pre !important;"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("bareUrlRe"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("createTreeWalker"))

        // 3. P0 & P1: CTA contrast (-webkit-text-fill-color) and high-specificity non-CTA links
        assertTrue(doc.contains("#puremail-body-root a.om-cta-btn"))
        assertTrue(doc.contains("-webkit-text-fill-color: #002B66 !important;"))
        assertTrue(doc.contains("#puremail-body-root a[href]:not(.om-cta-btn)"))
        assertTrue(doc.contains("-webkit-text-fill-color: #4C96FF !important;"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("removeProperty('-webkit-text-fill-color')"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("setProperty('-webkit-text-fill-color', 'var(--om-on-primary)', 'important')"))

        // 4. P1: Callout de-fragmentation & raised muted-ink floor
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("bgFreq"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("promotedCardCount < 3"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("luma >= 128"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("isLeafishMutedCandidate"))

        // 5. P1: 2-column receipt rows preserved side-by-side (including empty spacer td hiding)
        assertTrue(doc.contains("table.om-layout-table tr.om-kv-inline-row"))
        assertTrue(doc.contains("td:not(.om-kv-inline-key):not(.om-kv-inline-val)"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("om-kv-inline-row"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("nonEmptyRowCells"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("lvCs && lvCs.textAlign"))

        // 6. P2: Subtle <hr> & border remapping, indent clamping, monospace, <br><br>, img load listener
        assertTrue(doc.contains("border: none !important;"))
        assertTrue(doc.contains("background-color: transparent !important;"))
        assertTrue(doc.contains("height: 0 !important;"))
        assertTrue(doc.contains("#puremail-body-root .om-mono"))
        assertTrue(doc.contains("#puremail-body-root hr"))
        assertTrue(doc.contains("border-top: 1px solid #313844 !important;"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("border-top-color"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("border-bottom-color"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("div, section, article, center, p, td, th"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("monoFontRe"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("addEventListener('load'"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("prev2.tagName === 'BR'"))
    }

    @Test
    fun layoutNormalizeAndMeasureJs_batchesDomReadsBeforeWritesAndDelegatesStaticCss() {
        val doc =
            buildStyledHtmlDocument(
                bodyHtml = """<div><p>Hello</p><hr /></div>""",
                allowRemoteImages = false,
                renderMode = HtmlRenderMode.CLEAN,
                palette = darkPalette,
            )
        assertTrue(doc.contains("#puremail-body-root .om-hidden"))
        assertTrue(doc.contains("div:not(.om-callout-card):not(.om-table-scroll)"))
        assertTrue(doc.contains("#puremail-body-root hr"))

        val js = LAYOUT_NORMALIZE_AND_MEASURE_JS
        // Strip JS line comments so comments never cause false positives.
        val codeOnly =
            js
                .lines()
                .joinToString("\n") { line ->
                    val idx = line.indexOf("//")
                    if (idx >= 0 && !line.substring(0, idx).contains("://")) line.substring(0, idx) else line
                }

        // Passes 6 and 7 must use in-memory hiddenSet / isHiddenEl with zero getComputedStyle calls.
        val pass6Start = js.indexOf("// 6.")
        val pass8Start = js.indexOf("// 8.")
        assertTrue("Expected Pass 6 and Pass 8 markers in JS", pass6Start > 0 && pass8Start > pass6Start)
        val passes6And7Code =
            js
                .substring(pass6Start, pass8Start)
                .lines()
                .joinToString("\n") { line ->
                    val idx = line.indexOf("//")
                    if (idx >= 0 && !line.substring(0, idx).contains("://")) line.substring(0, idx) else line
                }
        assertFalse(
            "Passes 6 and 7 must not call window.getComputedStyle",
            passes6And7Code.contains("getComputedStyle"),
        )
        assertTrue(passes6And7Code.contains("isHiddenEl("))

        // Pass 1 must use bottom-up propagation instead of nested querySelectorAll('*') + getComputedStyle.
        assertTrue(js.contains("hasVisibleFontDescendant"))
        assertTrue(js.contains("hiddenSet"))

        val mutationTokens =
            listOf(
                ".style.setProperty(",
                ".style.removeProperty(",
                ".classList.add(",
                ".classList.remove(",
                ".removeAttribute(",
                ".setAttribute(",
                ".insertBefore(",
                ".appendChild(",
                ".replaceChild(",
                "hideNode(",
                "harmonizeCta(",
            )

        // Every for/while loop body must not combine window.getComputedStyle with DOM/style mutations.
        val loopHeaderRegex = Regex("""\b(?:for|while)\s*\(""")
        for (match in loopHeaderRegex.findAll(codeOnly)) {
            // Find matching closing ')' of loop header
            var parenDepth = 0
            var i = match.range.last
            while (i < codeOnly.length) {
                when (codeOnly[i]) {
                    '(' -> {
                        parenDepth++
                    }

                    ')' -> {
                        parenDepth--
                        if (parenDepth == 0) break
                    }
                }
                i++
            }
            var bodyStart = i + 1
            while (bodyStart < codeOnly.length && codeOnly[bodyStart].isWhitespace()) bodyStart++
            if (bodyStart >= codeOnly.length || codeOnly[bodyStart] != '{') continue

            var braceDepth = 0
            var j = bodyStart
            while (j < codeOnly.length) {
                when (codeOnly[j]) {
                    '{' -> {
                        braceDepth++
                    }

                    '}' -> {
                        braceDepth--
                        if (braceDepth == 0) break
                    }
                }
                j++
            }
            val loopBody = codeOnly.substring(bodyStart, (j + 1).coerceAtMost(codeOnly.length))
            val hasComputedStyleRead = loopBody.contains("getComputedStyle(")
            if (hasComputedStyleRead) {
                val foundMutation = mutationTokens.firstOrNull { loopBody.contains(it) }
                assertNull(
                    "Loop calling getComputedStyle must not also mutate DOM/styles (found '$foundMutation'):\n" +
                        loopBody.take(300),
                    foundMutation,
                )
            }
        }
    }

    @Test
    fun layoutNormalizeAndMeasureJs_originalDarkModeContrastPassPreservesFillsAndFixesContrast() {
        val js = LAYOUT_NORMALIZE_AND_MEASURE_JS
        assertTrue(js.contains("getAttribute('data-om-dark') === '1'"))
        assertTrue(js.contains("if (mode === 'original' && isDark)"))
        assertTrue(js.contains("parseCssColor"))
        assertTrue(js.contains("compositeOver"))
        assertTrue(js.contains("contrastRatio"))
        assertTrue(js.contains("isNeutralWhiteBg"))
        assertTrue(js.contains("getAttribute('bgcolor')"))
        assertTrue(js.contains("webkitTextFillColor"))
        assertTrue(js.contains("contrastRatio(effFg, effBg) >= 4.5"))
        assertTrue(js.contains("oTag === 'SVG'"))
        assertTrue(js.contains("oTag === 'IMG'"))
        // Original dark pass must live after // 8. so Clean-mode passes 6 & 7 stay untouched.
        assertTrue(js.indexOf("if (mode === 'original' && isDark)") > js.indexOf("// 8."))
    }

    @Test
    fun cleanModeDark_scopesResetToPuremailRootAndStripsResidualBackgrounds() {
        val doc =
            buildStyledHtmlDocument(
                bodyHtml =
                    """
                    <style>.posthog-card { background-color: #ffffff !important; box-shadow: 0 2px 8px rgba(0,0,0,.1) !important; }</style>
                    <table class="posthog-card" bgcolor="#ffffff"><tr><td><p>Web analytics weekly digest</p></td></tr></table>
                    """.trimIndent(),
                allowRemoteImages = false,
                renderMode = HtmlRenderMode.CLEAN,
                palette = darkPalette,
            )

        assertTrue(doc.contains("#puremail-body-root table:not(.om-data-table):not(.om-kv-table)"))
        assertTrue(doc.contains("#puremail-body-root div:not(.om-callout-card):not(.om-table-scroll)"))
        assertTrue(doc.contains("#puremail-body-root span:not(.om-mono)"))
        assertTrue(doc.contains("#puremail-body-root table.om-data-table thead td"))
        assertTrue(doc.contains("#puremail-body-root table.om-kv-table td:first-child"))

        val js = LAYOUT_NORMALIZE_AND_MEASURE_JS
        assertTrue(js.contains("querySelectorAll('[bgcolor], [style*=\"background\" i], [style*=\"box-shadow\" i]')"))
        assertTrue(js.contains("bgEl.removeAttribute('bgcolor')"))
        assertTrue(js.contains("bgEl.style.removeProperty('background-color')"))
        assertTrue(js.contains("bgEl.style.removeProperty('box-shadow')"))
    }

    @Test
    fun findMatchOffsetHelpers_parseCssPxAndBuildTreeWalkerJs() {
        assertEquals(0, parseFindMatchOffsetCssPx("0"))
        assertEquals(184, parseFindMatchOffsetCssPx("184.4"))
        assertEquals(185, parseFindMatchOffsetCssPx("\"184.6\""))
        assertNull(parseFindMatchOffsetCssPx("-1"))
        assertNull(parseFindMatchOffsetCssPx("null"))
        assertNull(parseFindMatchOffsetCssPx("undefined"))
        assertNull(parseFindMatchOffsetCssPx("NaN"))
        assertNull(parseFindMatchOffsetCssPx(null))

        val js = buildFindMatchOffsetJs(query = "receipt \"#1\"", targetMatchIndex = 2)
        assertTrue(js.contains("createTreeWalker"))
        assertTrue(js.contains("createRange"))
        assertTrue(js.contains("getBoundingClientRect"))
        assertTrue(js.contains("targetIndex = 2"))
        assertTrue(js.contains("\\\"#1\\\""))
    }

    @Test
    fun forceLightTheme_resolvesLightPaperPaletteAndOmitsDarkStylingInCleanAndOriginalModes() {
        val forcedPalette =
            resolveHtmlThemePalette(
                colorScheme = OpenMailboxDarkColorScheme,
                containerColor = OpenMailboxDarkColorScheme.surface,
                forceLightTheme = true,
            )
        assertFalse(forcedPalette.isDark)
        assertEquals("#FFFFFF", forcedPalette.surfaceHex)
        assertEquals("#ECEFF3", forcedPalette.surfaceContainerLowHex)
        assertEquals("#1C2129", forcedPalette.onSurfaceHex)
        assertEquals("#1B66D8", forcedPalette.primaryHex)

        val darkDefaultPalette =
            resolveHtmlThemePalette(
                colorScheme = OpenMailboxDarkColorScheme,
                containerColor = OpenMailboxDarkColorScheme.surface,
                forceLightTheme = false,
            )
        assertTrue(darkDefaultPalette.isDark)

        val sampleHtml = """<div style="background:#ffffff;color:#111111"><p>Boarding Pass QR</p></div>"""

        val originalLightDoc =
            buildStyledHtmlDocument(
                bodyHtml = sampleHtml,
                allowRemoteImages = false,
                renderMode = HtmlRenderMode.ORIGINAL,
                palette = forcedPalette,
            )
        assertFalse(originalLightDoc.contains("color-scheme: dark"))
        assertFalse(originalLightDoc.contains("id=\"om-original-dark\""))
        assertTrue(originalLightDoc.contains("""<meta name="color-scheme" content="light" />"""))
        assertTrue(originalLightDoc.contains("""data-om-dark="0""""))

        val cleanLightDoc =
            buildStyledHtmlDocument(
                bodyHtml = sampleHtml,
                allowRemoteImages = false,
                renderMode = HtmlRenderMode.CLEAN,
                palette = forcedPalette,
            )
        assertFalse(cleanLightDoc.contains("color-scheme: dark"))
        assertFalse(cleanLightDoc.contains("id=\"om-original-dark\""))
        assertTrue(cleanLightDoc.contains("""<meta name="color-scheme" content="light" />"""))
        assertTrue(cleanLightDoc.contains("""data-om-dark="0""""))
        assertTrue(cleanLightDoc.contains("--om-surface: #FFFFFF"))
        assertTrue(cleanLightDoc.contains("--om-on-surface: #1C2129"))

        // Contrast check: dark palette without forceLightTheme still injects #om-original-dark in ORIGINAL mode
        val originalDarkDoc =
            buildStyledHtmlDocument(
                bodyHtml = sampleHtml,
                allowRemoteImages = false,
                renderMode = HtmlRenderMode.ORIGINAL,
                palette = darkDefaultPalette,
            )
        assertTrue(originalDarkDoc.contains("id=\"om-original-dark\""))
        assertTrue(originalDarkDoc.contains("color-scheme: dark"))
        assertTrue(originalDarkDoc.contains("""data-om-dark="1""""))
    }

    @Test
    fun buildStyledHtmlDocument_andNormalizationJs_useRelativeTypographyWithoutFixedPxFontSizes() {
        val doc =
            buildStyledHtmlDocument(
                bodyHtml = "<h1>Heading</h1><p style=\"font-size:14px\">Body copy</p><code>snippet()</code>",
                allowRemoteImages = false,
                renderMode = HtmlRenderMode.CLEAN,
                palette = lightPalette,
            )

        val fixedPxFontSizeRegex = Regex("""font-size\s*:\s*\d+(?:\.\d+)?px\s*!important""", RegexOption.IGNORE_CASE)
        assertFalse(
            "Expected no fixed px !important font-size rules in styled HTML CSS",
            fixedPxFontSizeRegex.containsMatchIn(doc),
        )
        assertTrue(doc.contains("font-size: 96.875%;"))
        assertTrue(doc.contains("font-size: 1rem;"))
        assertTrue(doc.contains("font-size: 1.35rem !important;"))
        assertTrue(doc.contains("font-size: 1.16rem !important;"))
        assertTrue(doc.contains("font-size: 1.03rem !important;"))
        assertTrue(doc.contains("font-size: 0.84rem !important;"))
        assertTrue(doc.contains("script-src 'none'"))
        assertTrue(doc.contains("""img[src^="http://" i]"""))

        assertFalse(
            "Expected no fixed px font-size assignments in DOM normalization JS",
            Regex("""setProperty\(\s*'font-size'\s*,\s*'\d+(?:\.\d+)?px'""").containsMatchIn(LAYOUT_NORMALIZE_AND_MEASURE_JS),
        )
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("setProperty('font-size', '1.35rem', 'important')"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("setProperty('font-size', '1rem', 'important')"))
        assertTrue(LAYOUT_NORMALIZE_AND_MEASURE_JS.contains("var rootFs = parseFloat(window.getComputedStyle(document.documentElement).fontSize)"))
    }

    @Test
    fun readingTextScaleHelpers_scaleFontSizeAndLineHeightProportionallyAndClamp() {
        assertEquals(15.5f, scaledReadingFontSizeSp(100).value, 0.01f)
        assertEquals(24f, scaledReadingLineHeightSp(100).value, 0.01f)

        assertEquals(15.5f * 1.3f, scaledReadingFontSizeSp(130).value, 0.01f)
        assertEquals(24f * 1.3f, scaledReadingLineHeightSp(130).value, 0.01f)

        // Clamping below 75% and above 200%
        assertEquals(15.5f * 0.75f, scaledReadingFontSizeSp(40).value, 0.01f)
        assertEquals(24f * 0.75f, scaledReadingLineHeightSp(40).value, 0.01f)
        assertEquals(15.5f * 2.0f, scaledReadingFontSizeSp(300).value, 0.01f)
        assertEquals(24f * 2.0f, scaledReadingLineHeightSp(300).value, 0.01f)
    }
}
