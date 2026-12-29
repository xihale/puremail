package top.xihale.puremail.feature.thread

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import top.xihale.puremail.R
import top.xihale.puremail.theme.FindHighlightActiveBackgroundDark
import top.xihale.puremail.theme.FindHighlightActiveBackgroundLight
import top.xihale.puremail.theme.FindHighlightActiveTextDark
import top.xihale.puremail.theme.FindHighlightActiveTextLight
import top.xihale.puremail.theme.FindHighlightInactiveBackgroundDark
import top.xihale.puremail.theme.FindHighlightInactiveBackgroundLight
import top.xihale.puremail.ui.components.editorialHairlineColor
import top.xihale.puremail.ui.components.politeLiveRegion

internal const val FIND_QUERY_DEBOUNCE_MS = 150L

/**
 * Location of the active search match within a single message of a thread or `.eml` viewer.
 */
@Immutable
data class ActiveFindMatch(
    val messageId: String,
    val localIndex: Int,
)

/**
 * Theme-aware highlight colors for inactive and active in-message search matches.
 */
@Immutable
data class FindHighlightColors(
    val inactiveBackground: Color,
    val activeBackground: Color,
    val activeText: Color,
)

@Composable
fun rememberFindHighlightColors(): FindHighlightColors {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    return remember(isDark) {
        if (isDark) {
            FindHighlightColors(
                inactiveBackground = FindHighlightInactiveBackgroundDark,
                activeBackground = FindHighlightActiveBackgroundDark,
                activeText = FindHighlightActiveTextDark,
            )
        } else {
            FindHighlightColors(
                inactiveBackground = FindHighlightInactiveBackgroundLight,
                activeBackground = FindHighlightActiveBackgroundLight,
                activeText = FindHighlightActiveTextLight,
            )
        }
    }
}

/**
 * State holder for in-thread and in-message find bars.
 *
 * Tracks the search query, ordered message IDs, per-message match counts, and a 0-based
 * global active match index with wrap-around stepping.
 */
@Stable
class MessageFindState(
    initialMessageOrder: List<String> = emptyList(),
) {
    var isOpen: Boolean by mutableStateOf(false)
        private set

    var query: String by mutableStateOf("")
        private set

    private var messageOrder: List<String> by mutableStateOf(initialMessageOrder)
    private val matchCounts = mutableStateMapOf<String, Int>()
    private var activeGlobalIndex: Int by mutableIntStateOf(-1)

    val totalMatches: Int by derivedStateOf {
        if (messageOrder.isEmpty()) {
            matchCounts.values.sum()
        } else {
            messageOrder.sumOf { id -> matchCounts[id] ?: 0 }
        }
    }

    val hasMatches: Boolean by derivedStateOf { totalMatches > 0 }

    val activeLocation: ActiveFindMatch? by derivedStateOf {
        val total = totalMatches
        val target = activeGlobalIndex
        if (total <= 0 || target !in 0 until total) {
            return@derivedStateOf null
        }
        val orderedIds = if (messageOrder.isNotEmpty()) messageOrder else matchCounts.keys.toList()
        var remaining = target
        for (id in orderedIds) {
            val count = matchCounts[id] ?: 0
            if (count <= 0) continue
            if (remaining < count) {
                return@derivedStateOf ActiveFindMatch(messageId = id, localIndex = remaining)
            }
            remaining -= count
        }
        null
    }

    val counterLabel: String by derivedStateOf {
        if (query.isBlank()) {
            ""
        } else if (totalMatches <= 0 || activeGlobalIndex < 0) {
            "0/0"
        } else {
            "${activeGlobalIndex + 1}/$totalMatches"
        }
    }

    val isZeroMatches: Boolean by derivedStateOf {
        query.isNotBlank() && totalMatches == 0
    }

    fun activeMatchIndexFor(messageId: String): Int {
        val active = activeLocation ?: return -1
        return if (active.messageId == messageId) active.localIndex else -1
    }

    fun open(initialQuery: String = query) {
        isOpen = true
        if (initialQuery != query) {
            updateQuery(initialQuery)
        }
    }

    fun close() {
        isOpen = false
        query = ""
        matchCounts.clear()
        activeGlobalIndex = -1
    }

    fun updateQuery(newQuery: String) {
        if (newQuery == query) return
        query = newQuery
        matchCounts.clear()
        activeGlobalIndex = -1
    }

    fun updateMessageOrder(order: List<String>) {
        if (order == messageOrder) return
        messageOrder = order
        if (order.isNotEmpty()) {
            val validIds = order.toSet()
            val staleKeys = matchCounts.keys.filter { it !in validIds }
            for (key in staleKeys) {
                matchCounts.remove(key)
            }
        }
        clampActiveIndex()
    }

    fun updateMatchCount(
        messageId: String,
        count: Int,
    ) {
        val safeCount = count.coerceAtLeast(0)
        if (safeCount == 0) {
            if (matchCounts.containsKey(messageId)) {
                matchCounts.remove(messageId)
            }
        } else {
            matchCounts[messageId] = safeCount
        }
        clampActiveIndex()
    }

    fun nextMatch() {
        val total = totalMatches
        if (total <= 0) {
            activeGlobalIndex = -1
            return
        }
        activeGlobalIndex =
            if (activeGlobalIndex < 0) {
                0
            } else {
                (activeGlobalIndex + 1) % total
            }
    }

    fun previousMatch() {
        val total = totalMatches
        if (total <= 0) {
            activeGlobalIndex = -1
            return
        }
        activeGlobalIndex =
            if (activeGlobalIndex <= 0) {
                total - 1
            } else {
                activeGlobalIndex - 1
            }
    }

    private fun clampActiveIndex() {
        val total = totalMatches
        activeGlobalIndex =
            when {
                total <= 0 -> -1
                activeGlobalIndex < 0 -> 0
                activeGlobalIndex >= total -> total - 1
                else -> activeGlobalIndex
            }
    }
}

@Composable
fun rememberMessageFindState(
    key: Any? = Unit,
    initialMessageOrder: List<String> = emptyList(),
): MessageFindState = remember(key) { MessageFindState(initialMessageOrder = initialMessageOrder) }

/**
 * Finds all non-overlapping case-insensitive occurrences of [query] in [text].
 */
fun findMatchRanges(
    text: String,
    query: String,
): List<IntRange> {
    if (query.isBlank() || text.isEmpty()) return emptyList()
    val ranges = mutableListOf<IntRange>()
    var startIndex = 0
    while (startIndex <= text.length - query.length) {
        val found = text.indexOf(query, startIndex = startIndex, ignoreCase = true)
        if (found < 0) break
        ranges.add(found until (found + query.length))
        startIndex = found + query.length
    }
    return ranges
}

/**
 * Layers background highlight [SpanStyle] spans over precomputed match [ranges] in [source]
 * while keeping all existing styles and [androidx.compose.ui.text.LinkAnnotation] spans intact.
 */
fun highlightMatches(
    source: AnnotatedString,
    ranges: List<IntRange>,
    activeMatchIndex: Int,
    inactiveHighlightColor: Color,
    activeHighlightColor: Color,
    activeTextColor: Color = Color.Unspecified,
): AnnotatedString {
    if (ranges.isEmpty() || source.isEmpty()) return source

    val inactiveStyle = SpanStyle(background = inactiveHighlightColor)
    val activeStyle =
        SpanStyle(
            background = activeHighlightColor,
            color = activeTextColor,
        )
    return buildAnnotatedString {
        append(source)
        ranges.forEachIndexed { index, range ->
            addStyle(
                style = if (index == activeMatchIndex) activeStyle else inactiveStyle,
                start = range.first,
                end = range.last + 1,
            )
        }
    }
}

/**
 * Builds a base [AnnotatedString] with inactive highlight [SpanStyle] spans for all [ranges]
 * while keeping all existing styles and [androidx.compose.ui.text.LinkAnnotation] spans intact.
 */
fun buildInactiveHighlights(
    source: AnnotatedString,
    ranges: List<IntRange>,
    inactiveHighlightColor: Color,
): AnnotatedString {
    if (ranges.isEmpty() || source.isEmpty()) return source

    val inactiveStyle = SpanStyle(background = inactiveHighlightColor)
    return buildAnnotatedString {
        append(source)
        for (range in ranges) {
            addStyle(
                style = inactiveStyle,
                start = range.first,
                end = range.last + 1,
            )
        }
    }
}

/**
 * Layers only the single active match [SpanStyle] onto a cached [baseHighlighted]
 * [AnnotatedString] without rescanning text or rebuilding inactive highlight spans.
 */
fun applyActiveHighlight(
    baseHighlighted: AnnotatedString,
    ranges: List<IntRange>,
    activeMatchIndex: Int,
    activeHighlightColor: Color,
    activeTextColor: Color = Color.Unspecified,
): AnnotatedString {
    if (activeMatchIndex !in ranges.indices || baseHighlighted.isEmpty()) return baseHighlighted

    val activeRange = ranges[activeMatchIndex]
    return buildAnnotatedString {
        append(baseHighlighted)
        addStyle(
            style =
                SpanStyle(
                    background = activeHighlightColor,
                    color = activeTextColor,
                ),
            start = activeRange.first,
            end = activeRange.last + 1,
        )
    }
}

/**
 * Layers background highlight [SpanStyle] spans over all case-insensitive occurrences of [query]
 * in [source] while keeping all existing styles and [androidx.compose.ui.text.LinkAnnotation]
 * spans intact.
 */
fun highlightMatches(
    source: AnnotatedString,
    query: String,
    activeMatchIndex: Int,
    inactiveHighlightColor: Color,
    activeHighlightColor: Color,
    activeTextColor: Color = Color.Unspecified,
): AnnotatedString {
    if (query.isBlank() || source.isEmpty()) return source
    val ranges = findMatchRanges(source.text, query)
    return highlightMatches(
        source = source,
        ranges = ranges,
        activeMatchIndex = activeMatchIndex,
        inactiveHighlightColor = inactiveHighlightColor,
        activeHighlightColor = activeHighlightColor,
        activeTextColor = activeTextColor,
    )
}

/**
 * Convenience overload for highlighting plain-text bodies.
 */
fun highlightMatches(
    text: String,
    query: String,
    activeMatchIndex: Int,
    inactiveHighlightColor: Color,
    activeHighlightColor: Color,
    activeTextColor: Color = Color.Unspecified,
): AnnotatedString =
    highlightMatches(
        source = AnnotatedString(text),
        query = query,
        activeMatchIndex = activeMatchIndex,
        inactiveHighlightColor = inactiveHighlightColor,
        activeHighlightColor = activeHighlightColor,
        activeTextColor = activeTextColor,
    )

/**
 * Scans [source] for [query] once per `(source, query)` pair off the main thread on
 * [scanDispatcher], cancels in-flight scans when inputs change, reports `ranges.size` via
 * [onMatchCountChanged], caches inactive highlight spans, and layers only the single active
 * match span when [activeMatchIndex] changes.
 */
@Composable
fun rememberFindHighlightedText(
    source: AnnotatedString,
    query: String,
    activeMatchIndex: Int,
    onMatchCountChanged: ((Int) -> Unit)? = null,
    scanDispatcher: CoroutineDispatcher = Dispatchers.Default,
): AnnotatedString {
    val currentOnMatchCountChanged by rememberUpdatedState(onMatchCountChanged)
    val highlightColors = rememberFindHighlightColors()
    val scanResult = remember(source, query) { mutableStateOf<List<IntRange>?>(null) }

    LaunchedEffect(source, query, scanDispatcher) {
        val computed =
            if (query.isBlank() || source.isEmpty()) {
                emptyList()
            } else {
                withContext(scanDispatcher) { findMatchRanges(source.text, query) }
            }
        scanResult.value = computed
        currentOnMatchCountChanged?.invoke(computed.size)
    }

    val ranges = scanResult.value ?: emptyList()
    val baseHighlighted =
        remember(source, ranges, highlightColors.inactiveBackground) {
            buildInactiveHighlights(
                source = source,
                ranges = ranges,
                inactiveHighlightColor = highlightColors.inactiveBackground,
            )
        }

    return remember(
        baseHighlighted,
        ranges,
        activeMatchIndex,
        highlightColors.activeBackground,
        highlightColors.activeText,
    ) {
        applyActiveHighlight(
            baseHighlighted = baseHighlighted,
            ranges = ranges,
            activeMatchIndex = activeMatchIndex,
            activeHighlightColor = highlightColors.activeBackground,
            activeTextColor = highlightColors.activeText,
        )
    }
}

/**
 * Renders a selectable plain-text message body with in-message find match highlighting
 * and match-count reporting. Scanning and span construction are offloaded to
 * [rememberFindHighlightedText].
 */
@Composable
internal fun PlainTextFindBody(
    text: String,
    findQuery: String,
    activeMatchIndex: Int,
    onFindMatchCountChanged: ((Int) -> Unit)?,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
) {
    val highlightedPlainText =
        rememberFindHighlightedText(
            text = text,
            query = findQuery,
            activeMatchIndex = activeMatchIndex,
            onMatchCountChanged = onFindMatchCountChanged,
        )
    SelectionContainer(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(contentPadding),
    ) {
        Text(
            text = highlightedPlainText,
            style =
                MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 15.5.sp,
                    lineHeight = 24.sp,
                ),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * Plain-text convenience overload of [rememberFindHighlightedText].
 */
@Composable
fun rememberFindHighlightedText(
    text: String,
    query: String,
    activeMatchIndex: Int,
    onMatchCountChanged: ((Int) -> Unit)? = null,
    scanDispatcher: CoroutineDispatcher = Dispatchers.Default,
): AnnotatedString {
    val source = remember(text) { AnnotatedString(text) }
    return rememberFindHighlightedText(
        source = source,
        query = query,
        activeMatchIndex = activeMatchIndex,
        onMatchCountChanged = onMatchCountChanged,
        scanDispatcher = scanDispatcher,
    )
}

internal suspend fun collectDebouncedFindQueries(
    textFlow: Flow<String>,
    currentQuery: () -> String,
    onDispatchQuery: (String) -> Unit,
    debounceMillis: Long = FIND_QUERY_DEBOUNCE_MS,
) {
    textFlow
        .distinctUntilChanged()
        .collectLatest { currentText ->
            if (currentText == currentQuery()) return@collectLatest
            if (currentText.isEmpty()) {
                onDispatchQuery("")
            } else {
                delay(debounceMillis)
                if (currentText != currentQuery()) {
                    onDispatchQuery(currentText)
                }
            }
        }
}

internal fun flushOrAdvanceFindQuery(
    inputText: String,
    currentQuery: String,
    hasMatches: Boolean,
    onDispatchQuery: (String) -> Unit,
    onNext: () -> Unit,
): Boolean {
    if (inputText != currentQuery) {
        onDispatchQuery(inputText)
        return true
    }
    if (hasMatches) {
        onNext()
    }
    return false
}

/**
 * Material 3 inline top find bar replacing the screen's `TopAppBar` while find mode is active.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThreadFindBar(
    query: String,
    counterLabel: String,
    hasMatches: Boolean,
    isZeroMatches: Boolean,
    onQueryChange: (String) -> Unit,
    onClearQuery: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = TopAppBarDefaults.windowInsets,
) {
    val focusRequester = remember { FocusRequester() }
    val textFieldState = rememberTextFieldState(initialText = query)
    val currentQuery by rememberUpdatedState(query)
    val currentOnQueryChange by rememberUpdatedState(onQueryChange)
    var lastDispatchedQuery by remember { mutableStateOf(query) }
    val hasInputText by remember(textFieldState) {
        derivedStateOf { textFieldState.text.isNotEmpty() }
    }
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }
    LaunchedEffect(query) {
        if (query != lastDispatchedQuery && textFieldState.text.toString() != query) {
            textFieldState.setTextAndPlaceCursorAtEnd(query)
        }
        lastDispatchedQuery = query
    }
    LaunchedEffect(textFieldState) {
        collectDebouncedFindQueries(
            textFlow = snapshotFlow { textFieldState.text.toString() },
            currentQuery = { currentQuery },
            onDispatchQuery = { dispatched ->
                if (dispatched != lastDispatchedQuery || dispatched != currentQuery) {
                    lastDispatchedQuery = dispatched
                    currentOnQueryChange(dispatched)
                }
            },
        )
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(windowInsets)
                        .heightIn(min = 64.dp)
                        .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = stringResource(R.string.thread_find_close),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (!hasInputText) {
                        Text(
                            text = stringResource(R.string.thread_find_hint),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        state = textFieldState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        textStyle =
                            MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        onKeyboardAction = {
                            flushOrAdvanceFindQuery(
                                inputText = textFieldState.text.toString(),
                                currentQuery = currentQuery,
                                hasMatches = hasMatches,
                                onDispatchQuery = { dispatched ->
                                    lastDispatchedQuery = dispatched
                                    currentOnQueryChange(dispatched)
                                },
                                onNext = onNext,
                            )
                        },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester),
                    )
                }

                if (hasInputText) {
                    IconButton(
                        onClick = {
                            lastDispatchedQuery = ""
                            if (textFieldState.text.isNotEmpty()) {
                                textFieldState.setTextAndPlaceCursorAtEnd("")
                            }
                            onClearQuery()
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.thread_find_clear),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                if (counterLabel.isNotEmpty()) {
                    Text(
                        text = counterLabel,
                        style =
                            MaterialTheme.typography.labelMedium.copy(
                                fontFeatureSettings = "tnum",
                            ),
                        color =
                            if (isZeroMatches) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        maxLines = 1,
                        modifier =
                            Modifier
                                .padding(horizontal = 6.dp)
                                .politeLiveRegion(),
                    )
                }

                IconButton(
                    onClick = onPrevious,
                    enabled = hasMatches,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.thread_find_previous),
                    )
                }

                IconButton(
                    onClick = onNext,
                    enabled = hasMatches,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.thread_find_next),
                    )
                }
            }
            HorizontalDivider(
                thickness = 0.5.dp,
                color = editorialHairlineColor(subtle = true),
            )
        }
    }
}
