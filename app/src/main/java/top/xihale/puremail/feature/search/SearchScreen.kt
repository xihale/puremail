package top.xihale.puremail.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import top.xihale.puremail.ui.icons.AttachFile
import androidx.compose.material.icons.outlined.Close
import top.xihale.puremail.ui.icons.History
import androidx.compose.material.icons.outlined.Search
import top.xihale.puremail.ui.icons.SearchOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.SearchHit
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.feature.inbox.cleanPreviewSnippet
import top.xihale.puremail.feature.inbox.formatThreadTimestamp
import top.xihale.puremail.feature.inbox.primarySenderEmail
import top.xihale.puremail.feature.inbox.primarySenderLabel
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.accountColorFromArgb
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.AdaptiveCenteredBox
import top.xihale.puremail.ui.components.AdaptiveCenteredRowContainer
import top.xihale.puremail.ui.components.AdaptiveReaderMaxWidth
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.ExpressiveLoadingIndicator
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.motion.PureMailMotion

/**
 * Full-screen offline SQLite FTS5 search screen with instant results,
 * query match highlighting, scope chips, and recent searches.
 */
@Composable
fun SearchScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    initialMailboxId: String? = null,
    onBack: () -> Unit,
    onOpenThread: (threadId: String, mailboxId: String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SearchViewModel = viewModel(
        factory = SearchViewModel.Factory(mailRepository, settingsRepository, initialMailboxId),
    ),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val mailboxes by viewModel.mailboxes.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    val focusRequester = remember { FocusRequester() }
    val accountColorById = remember(accounts) {
        accounts.associate { it.id to accountColorFromArgb(it.color) }
    }
    val initialMailboxName = remember(initialMailboxId, mailboxes) {
        initialMailboxId?.let { id -> mailboxes.firstOrNull { it.id == id }?.name }
    }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            AdaptiveCenteredRowContainer(maxWidth = AdaptiveReaderMaxWidth) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm),
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = thingsPaperBorder(),
                    shadowElevation = thingsPaperShadowElevation(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = OpenMailboxSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringResource(R.string.search_back),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = OpenMailboxSpacing.xs),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (uiState.query.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.search_placeholder),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            BasicTextField(
                                value = uiState.query,
                                onValueChange = viewModel::onQueryChange,
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(
                                    onSearch = { viewModel.submitQuery() },
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester),
                            )
                        }
                        if (uiState.query.isNotEmpty()) {
                            IconButton(onClick = viewModel::clearQuery) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = stringResource(R.string.search_clear),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (initialMailboxId != null && initialMailboxName != null) {
                    Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                    ) {
                        FilterChip(
                            selected = uiState.scopeToMailboxId == null,
                            onClick = { viewModel.setMailboxScope(null) },
                            label = { Text(stringResource(R.string.search_scope_all_mail)) },
                            shape = MaterialTheme.shapes.extraSmall,
                        )
                        FilterChip(
                            selected = uiState.scopeToMailboxId == initialMailboxId,
                            onClick = { viewModel.setMailboxScope(initialMailboxId) },
                            label = { Text(initialMailboxName) },
                            shape = MaterialTheme.shapes.extraSmall,
                        )
                    }
                }
            }
            }
        },
        modifier = modifier,
    ) { innerPadding ->
        AdaptiveCenteredBox(
            maxWidth = AdaptiveReaderMaxWidth,
            modifier = Modifier.padding(innerPadding),
        ) {
            when {
                uiState.isSearching -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        ExpressiveLoadingIndicator(size = 44.dp, contained = true)
                    }
                }

                uiState.query.isBlank() -> {
                    if (uiState.recentQueries.isEmpty()) {
                        EmptyState(
                            icon = Icons.Outlined.Search,
                            title = stringResource(R.string.search_empty_title),
                            subtitle = stringResource(R.string.search_empty_subtitle),
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        val reduceMotion = LocalReduceMotion.current
                        LazyColumn(
                            contentPadding = PaddingValues(vertical = OpenMailboxSpacing.sm),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            item(key = "recent_header", contentType = "recent_header") {
                                Text(
                                    text = stringResource(R.string.search_recent_header),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(
                                        horizontal = OpenMailboxSpacing.lg,
                                        vertical = OpenMailboxSpacing.sm,
                                    ),
                                )
                            }
                            items(
                                items = uiState.recentQueries,
                                key = { "recent_$it" },
                                contentType = { "recent_query" },
                            ) { recent ->
                                Row(
                                    modifier = Modifier
                                        .then(if (reduceMotion) Modifier else Modifier.animateItem())
                                        .fillMaxWidth()
                                        .clickable { viewModel.submitQuery(recent) }
                                        .padding(
                                            horizontal = OpenMailboxSpacing.lg,
                                            vertical = OpenMailboxSpacing.md,
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.History,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
                                    Text(
                                        text = recent,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(onClick = { viewModel.removeRecentQuery(recent) }) {
                                        Icon(
                                            imageVector = Icons.Outlined.Close,
                                            contentDescription = stringResource(R.string.search_remove_recent),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                uiState.results.isEmpty() -> {
                    EmptyState(
                        icon = Icons.Outlined.SearchOff,
                        title = stringResource(R.string.search_no_results_title),
                        subtitle = stringResource(R.string.search_no_results_subtitle, uiState.query),
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                else -> {
                    val showAccountDot = accounts.size > 1
                    val reduceMotion = LocalReduceMotion.current
                    val resultFadeSpec = PureMailMotion.fastEffectsSpec<Float>()
                    LazyColumn(
                        contentPadding = PaddingValues(bottom = OpenMailboxSpacing.xl),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(
                            items = uiState.results,
                            key = { "${it.mailboxId}:${it.email.id}" },
                            contentType = { "search_hit" },
                        ) { hit ->
                            val dotColor = if (showAccountDot) {
                                accountColorById[hit.email.accountId]
                            } else {
                                null
                            }
                            SearchHitRow(
                                hit = hit,
                                query = uiState.query,
                                accountDotColor = dotColor,
                                showContactPicture = settings.contactPictures,
                                timeFormat = settings.timeFormat,
                                onClick = {
                                    viewModel.recordRecentQuery(uiState.query)
                                    onOpenThread(hit.email.threadId, hit.mailboxId)
                                },
                                modifier = if (reduceMotion) {
                                    Modifier
                                } else {
                                    Modifier.animateItem(
                                        fadeInSpec = resultFadeSpec,
                                        placementSpec = null,
                                        fadeOutSpec = resultFadeSpec,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchHitRow(
    hit: SearchHit,
    query: String,
    accountDotColor: androidx.compose.ui.graphics.Color?,
    showContactPicture: Boolean,
    timeFormat: TimeFormatPreference,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val email = hit.email
    val isUnread = !email.isSeen
    val senderName = remember(email.from) { primarySenderLabel(email.from) }
    val senderEmail = remember(email.from) { primarySenderEmail(email.from) }
    val subject = email.subject?.takeIf { it.isNotBlank() } ?: stringResource(R.string.search_no_subject)
    val preview = remember(email.preview) { cleanPreviewSnippet(email.preview) }
    val timestamp = remember(email.receivedAt, timeFormat) {
        formatThreadTimestamp(email.receivedAt, timeFormat = timeFormat)
    }
    val highlightBg = MaterialTheme.colorScheme.primaryContainer
    val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer
    val highlightedSender = remember(senderName, query, highlightBg, highlightFg) {
        highlightQuery(senderName, query, highlightBg, highlightFg)
    }
    val highlightedSubject = remember(subject, query, highlightBg, highlightFg) {
        highlightQuery(subject, query, highlightBg, highlightFg)
    }
    val highlightedPreview = remember(preview, query, highlightBg, highlightFg) {
        if (preview.isNotBlank()) highlightQuery(preview, query, highlightBg, highlightFg) else null
    }

    val rowBackground = if (isUnread) {
        MaterialTheme.colorScheme.surfaceContainerLow
    } else {
        Color.Transparent
    }
    val unreadAccentColor = MaterialTheme.colorScheme.primary

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(rowBackground)
            .drawBehind {
                if (isUnread) {
                    val pillWidth = 3.dp.toPx()
                    val verticalInset = 8.dp.toPx()
                    val pillHeight = (size.height - verticalInset * 2).coerceAtLeast(0f)
                    drawRoundRect(
                        color = unreadAccentColor,
                        topLeft = Offset(0f, verticalInset),
                        size = Size(pillWidth, pillHeight),
                        cornerRadius = CornerRadius(pillWidth, pillWidth),
                    )
                }
            }
            .clickable(onClick = onClick)
            .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
        verticalAlignment = Alignment.Top,
    ) {
        AccountAvatar(
            name = senderName,
            email = senderEmail,
            size = 40.dp,
            accountDotColor = accountDotColor,
            showContactPicture = showContactPicture,
        )
        Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                if (isUnread) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
                Text(
                    text = highlightedSender,
                    style = if (isUnread) {
                        MaterialTheme.typography.titleMedium.copy(
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    } else {
                        MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    },
                    color = if (isUnread) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.76f)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = timestamp,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 12.sp,
                        fontWeight = if (isUnread) FontWeight.Bold else FontWeight.Normal,
                        fontFeatureSettings = "tnum",
                    ),
                    color = if (isUnread) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.80f)
                    },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
            ) {
                Text(
                    text = highlightedSubject,
                    style = if (isUnread) {
                        MaterialTheme.typography.titleSmall.copy(
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    } else {
                        MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Normal,
                        )
                    },
                    color = if (isUnread) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (email.hasAttachment) {
                    Icon(
                        imageVector = Icons.Outlined.AttachFile,
                        contentDescription = stringResource(R.string.search_has_attachment),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            if (highlightedPreview != null) {
                Text(
                    text = highlightedPreview,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Normal,
                        lineHeight = 18.sp,
                    ),
                    color = if (isUnread) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.68f)
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun highlightQuery(
    text: String,
    query: String,
    background: androidx.compose.ui.graphics.Color,
    foreground: androidx.compose.ui.graphics.Color,
): AnnotatedString {
    val needle = query.trim()
    if (needle.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        var cursor = 0
        while (cursor < text.length) {
            val match = text.indexOf(needle, startIndex = cursor, ignoreCase = true)
            if (match < 0) {
                append(text, cursor, text.length)
                break
            }
            if (match > cursor) {
                append(text, cursor, match)
            }
            withStyle(
                SpanStyle(
                    background = background,
                    color = foreground,
                    fontWeight = FontWeight.SemiBold,
                ),
            ) {
                append(text, match, match + needle.length)
            }
            cursor = match + needle.length
        }
    }
}
