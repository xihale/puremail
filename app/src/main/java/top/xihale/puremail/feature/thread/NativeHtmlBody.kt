package top.xihale.puremail.feature.thread

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import top.xihale.puremail.R
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.theme.OpenMailboxLightColorScheme
import top.xihale.puremail.ui.components.StationeryDialog
import top.xihale.puremail.ui.components.StationeryDialogDismissButton
import kotlin.math.roundToInt

internal const val BASE_READING_BODY_FONT_SIZE_SP: Float = 15.5f
internal const val BASE_READING_BODY_LINE_HEIGHT_SP: Float = 24f

internal fun scaledReadingFontSizeSp(scalePercent: Int): TextUnit = (BASE_READING_BODY_FONT_SIZE_SP * SettingsRepository.readingTextScaleMultiplier(scalePercent)).sp

internal fun scaledReadingLineHeightSp(scalePercent: Int): TextUnit = (BASE_READING_BODY_LINE_HEIGHT_SP * SettingsRepository.readingTextScaleMultiplier(scalePercent)).sp

/**
 * Native Compose renderer for simple rich-text HTML emails (zero WebView overhead).
 *
 * Uses [AnnotatedString.fromHtml] with Material 3 typography and link styling,
 * validates link schemes against [HtmlSafetyPolicy.isAllowedExternalScheme], and
 * intercepts suspicious/phishing links via [HtmlSafetyPolicy.isSuspiciousLink].
 */
@Composable
fun NativeHtmlBody(
    html: String,
    modifier: Modifier = Modifier,
    forceLightTheme: Boolean = false,
    readingTextScalePercent: Int = SettingsRepository.DEFAULT_READING_TEXT_SCALE_PERCENT,
    onSuspiciousLink: ((displayText: String?, url: String) -> Unit)? = null,
    findQuery: String = "",
    activeMatchIndex: Int = -1,
    onFindMatchCountChanged: ((Int) -> Unit)? = null,
    onActiveMatchOffsetChanged: ((Int) -> Unit)? = null,
) {
    val context = LocalContext.current
    val linkColor =
        if (forceLightTheme) {
            OpenMailboxLightColorScheme.primary
        } else {
            MaterialTheme.colorScheme.primary
        }
    val textColor =
        if (forceLightTheme) {
            OpenMailboxLightColorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurface
        }
    val currentOnSuspiciousLink by rememberUpdatedState(onSuspiciousLink)
    var pendingSuspiciousUrl by remember { mutableStateOf<Pair<String?, String>?>(null) }

    val annotatedText =
        remember(html, linkColor) {
            var parsed = AnnotatedString("")
            val listener =
                LinkInteractionListener { link ->
                    if (link is LinkAnnotation.Url) {
                        val href = link.url
                        if (!HtmlSafetyPolicy.isAllowedExternalScheme(href)) {
                            return@LinkInteractionListener
                        }
                        val displayText =
                            parsed
                                .getLinkAnnotations(0, parsed.length)
                                .firstOrNull { it.item === link || (it.item as? LinkAnnotation.Url)?.url == href }
                                ?.let { range -> parsed.text.substring(range.start, range.end) }

                        if (HtmlSafetyPolicy.isSuspiciousLink(displayText, href)) {
                            val callback = currentOnSuspiciousLink
                            if (callback != null) {
                                callback(displayText, href)
                            } else {
                                pendingSuspiciousUrl = displayText to href
                            }
                        } else {
                            openExternalUrl(context, href)
                        }
                    }
                }

            parsed =
                AnnotatedString.fromHtml(
                    htmlString = html,
                    linkStyles =
                        TextLinkStyles(
                            style =
                                SpanStyle(
                                    color = linkColor,
                                    textDecoration = TextDecoration.Underline,
                                ),
                        ),
                    linkInteractionListener = listener,
                )
            val trimmedEnd = parsed.text.indexOfLast { !it.isWhitespace() } + 1
            if (trimmedEnd < parsed.length) {
                parsed = parsed.subSequence(0, trimmedEnd)
            }
            parsed
        }

    val highlighted =
        rememberFindHighlightedTextWithRanges(
            source = annotatedText,
            query = findQuery,
            activeMatchIndex = activeMatchIndex,
            onMatchCountChanged = onFindMatchCountChanged,
        )
    var textLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    val currentOnActiveMatchOffsetChanged by rememberUpdatedState(onActiveMatchOffsetChanged)
    val density = LocalDensity.current
    val topPaddingPx = with(density) { if (forceLightTheme) 18.dp.roundToPx() else 14.dp.roundToPx() }

    LaunchedEffect(activeMatchIndex, highlighted.ranges, textLayoutResult, topPaddingPx) {
        val layout = textLayoutResult ?: return@LaunchedEffect
        val range = highlighted.ranges.getOrNull(activeMatchIndex) ?: return@LaunchedEffect
        val safeOffset = range.first.coerceIn(0, layout.layoutInput.text.length)
        val line = layout.getLineForOffset(safeOffset)
        val matchTopPx = topPaddingPx + layout.getLineTop(line).roundToInt()
        currentOnActiveMatchOffsetChanged?.invoke(matchTopPx)
    }

    val bodyTextContent: @Composable (Modifier) -> Unit = { containerModifier ->
        SelectionContainer(
            modifier =
                containerModifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(
                text = highlighted.text,
                style =
                    MaterialTheme.typography.bodyMedium.copy(
                        fontSize = scaledReadingFontSizeSp(readingTextScalePercent),
                        lineHeight = scaledReadingLineHeightSp(readingTextScalePercent),
                    ),
                color = textColor,
                onTextLayout = { textLayoutResult = it },
            )
        }
    }

    if (forceLightTheme) {
        Surface(
            modifier =
                modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            shape = RoundedCornerShape(16.dp),
            color = OpenMailboxLightColorScheme.surfaceContainerLow,
        ) {
            bodyTextContent(Modifier)
        }
    } else {
        bodyTextContent(modifier)
    }

    val suspicious = pendingSuspiciousUrl
    if (suspicious != null) {
        val (displayText, targetUrl) = suspicious
        SuspiciousLinkDialog(
            displayText = displayText,
            targetUrl = targetUrl,
            onConfirm = {
                pendingSuspiciousUrl = null
                openExternalUrl(context, targetUrl)
            },
            onDismiss = { pendingSuspiciousUrl = null },
        )
    }
}

@Composable
internal fun SuspiciousLinkDialog(
    displayText: String?,
    targetUrl: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    StationeryDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.thread_suspicious_link_title),
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        text = {
            val bodyIntro = stringResource(R.string.thread_suspicious_link_body)
            val shownLine =
                displayText?.takeIf { it.isNotBlank() }?.let {
                    stringResource(R.string.thread_suspicious_link_shown, it)
                }
            val actualLine = stringResource(R.string.thread_suspicious_link_actual, targetUrl)
            Text(
                text =
                    buildString {
                        append(bodyIntro)
                        append("\n\n")
                        if (shownLine != null) {
                            append(shownLine)
                            append("\n")
                        }
                        append(actualLine)
                    },
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            StationeryDialogDismissButton(onClick = onConfirm) {
                Text(stringResource(R.string.thread_suspicious_link_open))
            }
        },
        dismissButton = {
            StationeryDialogDismissButton(onClick = onDismiss) {
                Text(stringResource(R.string.thread_suspicious_link_cancel))
            }
        },
    )
}

internal fun openExternalUrl(
    context: Context,
    url: String,
) {
    runCatching {
        val intent =
            Intent(Intent.ACTION_VIEW, url.toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
