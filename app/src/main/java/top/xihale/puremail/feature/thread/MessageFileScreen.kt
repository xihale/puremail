package top.xihale.puremail.feature.thread

import android.content.ActivityNotFoundException
import android.content.Context
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.xihale.puremail.R
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.core.SavedMessage
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.feature.inbox.formatFileSize
import top.xihale.puremail.feature.inbox.formatFullDateTime
import top.xihale.puremail.feature.inbox.primarySenderEmail
import top.xihale.puremail.feature.inbox.primarySenderLabel
import top.xihale.puremail.theme.LocalIs24HourClock
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.FullScreenExpressiveLoading
import top.xihale.puremail.ui.components.PureMailSnackbarHost
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryPaperCard
import top.xihale.puremail.ui.icons.AttachFile
import top.xihale.puremail.ui.icons.Description
import top.xihale.puremail.ui.icons.ExpandMore
import top.xihale.puremail.ui.icons.HideImage
import top.xihale.puremail.ui.icons.Print
import top.xihale.puremail.ui.motion.PureMailMotion
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.util.runSuspendCatching
import top.xihale.puremail.util.saveToDownloads
import java.io.File
import kotlin.math.roundToInt

private sealed interface MessageFileUiState {
    data object Loading : MessageFileUiState

    data class Error(
        val message: String?,
    ) : MessageFileUiState

    data class Content(
        val message: SavedMessage,
    ) : MessageFileUiState
}

/**
 * Standalone `.eml` message viewer reusing the sandboxed [HtmlBodyWebView] and
 * [CalendarInviteCard] components.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageFileScreen(
    mailRepository: MailRepository,
    filePath: String,
    onBack: () -> Unit,
    onOpenAttachment: (filePath: String, attachment: Attachment) -> Unit,
    modifier: Modifier = Modifier,
    settings: UserSettings = UserSettings(),
    exportToDownloads: (context: Context, sourcePath: String, filename: String, mimeType: String) -> Result<*> =
        { ctx, sourcePath, filename, mimeType ->
            saveToDownloads(
                context = ctx,
                sourcePath = sourcePath,
                filename = filename,
                mimeType = mimeType,
            )
        },
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val is24HourSystem = LocalIs24HourClock.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val printController =
        rememberEmailPrintController(
            snackbarHostState = snackbarHostState,
            concurrentPrintPolicy = ConcurrentPrintPolicy.REPLACE_ACTIVE,
        )

    var message by remember(filePath) { mutableStateOf<SavedMessage?>(null) }
    var isLoading by remember(filePath) { mutableStateOf(true) }
    var error by remember(filePath) { mutableStateOf<String?>(null) }
    var allowRemoteImages by remember(filePath, settings.loadRemoteImages) {
        mutableStateOf(settings.loadRemoteImages)
    }
    var showRecipients by remember(filePath) { mutableStateOf(false) }
    var renderMode by remember(filePath) { mutableStateOf(HtmlRenderMode.CLEAN) }
    var showPlainTextFallback by remember(filePath) { mutableStateOf(false) }
    var overflowExpanded by remember(filePath) { mutableStateOf(false) }
    var isSavingAllAttachments by remember(filePath) { mutableStateOf(false) }
    var retryCount by remember(filePath) { mutableIntStateOf(0) }
    val findState = rememberMessageFindState(key = filePath, initialMessageOrder = listOf(filePath))

    BackHandler(enabled = findState.isOpen) {
        findState.close()
    }

    LaunchedEffect(filePath, retryCount) {
        isLoading = true
        error = null
        runCatching { mailRepository.readMessageFile(filePath) }
            .onSuccess {
                message = it
                isLoading = false
            }.onFailure { err ->
                Log.w(MESSAGE_FILE_TAG, "Failed to read .eml file: ${err.message}", err)
                error =
                    UserFacingErrorMapper
                        .map(
                            err,
                            fallbackRes = R.string.thread_error_read_eml,
                        ).resolve(resources)
                isLoading = false
            }
    }

    val screenState: MessageFileUiState =
        when {
            isLoading -> MessageFileUiState.Loading
            message == null -> MessageFileUiState.Error(error)
            else -> MessageFileUiState.Content(message!!)
        }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val loadedMessage = (screenState as? MessageFileUiState.Content)?.message

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { PureMailSnackbarHost(hostState = snackbarHostState) },
        topBar = {
            if (findState.isOpen) {
                ThreadFindBar(
                    query = findState.query,
                    counterLabel = findState.counterLabel,
                    hasMatches = findState.hasMatches,
                    isZeroMatches = findState.isZeroMatches,
                    onQueryChange = findState::updateQuery,
                    onClearQuery = { findState.updateQuery("") },
                    onPrevious = findState::previousMatch,
                    onNext = findState::nextMatch,
                    onClose = findState::close,
                )
            } else {
                TopAppBar(
                    scrollBehavior = scrollBehavior,
                    title = {
                        Text(
                            text = stringResource(R.string.thread_message_title),
                            style = MaterialTheme.typography.titleLarge,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringResource(R.string.thread_cd_back),
                            )
                        }
                    },
                    actions = {
                        if (loadedMessage != null) {
                            val hasHtml = !loadedMessage.body.html.isNullOrBlank()
                            val hasFindOption = loadedMessage.body.text.isNotBlank() || hasHtml
                            val hasRenderModeOption = hasHtml
                            val hasPlainTextOption = hasHtml && loadedMessage.body.text.isNotBlank()
                            val hasTranslateOption = loadedMessage.body.text.isNotBlank() || hasHtml
                            val hasOverflowOptions =
                                hasFindOption || hasRenderModeOption || hasPlainTextOption || hasTranslateOption

                            IconButton(
                                onClick = {
                                    val printableSubject =
                                        loadedMessage.subject.ifBlank {
                                            resources.getString(R.string.thread_no_subject)
                                        }
                                    val printableMessages =
                                        listOf(
                                            PrintableMessage(
                                                subject = loadedMessage.subject,
                                                from = loadedMessage.from,
                                                to = loadedMessage.to,
                                                cc = loadedMessage.cc,
                                                receivedAt = loadedMessage.date?.toDouble() ?: 0.0,
                                                htmlBody = loadedMessage.body.html,
                                                textBody = loadedMessage.body.text,
                                            ),
                                        )
                                    printController.print(
                                        jobTitle = printableSubject,
                                        messages = printableMessages,
                                        allowRemoteImages = allowRemoteImages,
                                        timeFormat = settings.timeFormat,
                                        is24HourSystem = is24HourSystem,
                                    )
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Print,
                                    contentDescription = stringResource(R.string.thread_menu_print),
                                )
                            }

                            if (hasOverflowOptions) {
                                Box {
                                    IconButton(onClick = { overflowExpanded = true }) {
                                        Icon(
                                            imageVector = Icons.Outlined.MoreVert,
                                            contentDescription = stringResource(R.string.thread_cd_more_options),
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = overflowExpanded,
                                        onDismissRequest = { overflowExpanded = false },
                                    ) {
                                        if (hasFindOption) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.thread_menu_find_in_message)) },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = Icons.Outlined.Search,
                                                        contentDescription = null,
                                                    )
                                                },
                                                onClick = {
                                                    overflowExpanded = false
                                                    findState.open()
                                                },
                                            )
                                        }
                                        MessageReaderMenuItems(
                                            hasRenderModeOption = hasRenderModeOption,
                                            hasPlainTextOption = hasPlainTextOption,
                                            hasTranslateOption = hasTranslateOption,
                                            renderMode = renderMode,
                                            showPlainTextFallback = showPlainTextFallback,
                                            subject = loadedMessage.subject,
                                            bodyText = loadedMessage.body.text,
                                            bodyHtml = loadedMessage.body.html,
                                            onDismissMenu = { overflowExpanded = false },
                                            onRenderModeChange = { renderMode = it },
                                            onShowPlainTextFallbackChange = { showPlainTextFallback = it },
                                        )
                                    }
                                }
                            }
                        }
                    },
                    colors =
                        TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                )
            }
        },
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
        ) {
            Crossfade(
                targetState = screenState,
                animationSpec = PureMailMotion.fastEffectsSpec(),
                label = "message_file_state",
            ) { fileState ->
                when (fileState) {
                    MessageFileUiState.Loading -> {
                        FullScreenExpressiveLoading(message = stringResource(R.string.thread_opening_message))
                    }

                    is MessageFileUiState.Error -> {
                        EmptyState(
                            icon = Icons.Outlined.Description,
                            title = stringResource(R.string.thread_cannot_open_message),
                            subtitle = fileState.message,
                            actionLabel = stringResource(R.string.thread_retry),
                            onAction = { retryCount += 1 },
                            secondaryActionLabel = stringResource(R.string.thread_go_back),
                            onSecondaryAction = onBack,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    is MessageFileUiState.Content -> {
                        val saved = fileState.message
                        val unknownSender = stringResource(R.string.inbox_unknown_sender)
                        val meLabel = stringResource(R.string.thread_recipient_me)
                        val senderName =
                            remember(saved.from, unknownSender) {
                                primarySenderLabel(saved.from, unknownLabel = unknownSender)
                            }
                        val senderEmail = remember(saved.from) { primarySenderEmail(saved.from) }
                        val formattedDate =
                            remember(saved.date, settings.timeFormat, is24HourSystem) {
                                saved.date?.let { epoch ->
                                    formatFullDateTime(
                                        epochMillis = epoch.toDouble(),
                                        timeFormat = settings.timeFormat,
                                        is24HourSystem = is24HourSystem,
                                    )
                                }
                            }
                        val recipientsChevronRotation =
                            animateFloatAsState(
                                targetValue = if (showRecipients) 180f else 0f,
                                animationSpec = PureMailMotion.noBounceSpatialSpec(),
                                label = "messageFileRecipientsChevronRotation",
                            )
                        val calendarIcs = saved.body.calendar
                        val listState = rememberLazyListState()
                        val density = LocalDensity.current
                        val reduceMotion = LocalReduceMotion.current || settings.reduceMotion
                        val topMarginPx = with(density) { 48.dp.roundToPx() }
                        val bottomMarginPx = with(density) { 72.dp.roundToPx() }
                        var cardCoords by remember(filePath) { mutableStateOf<LayoutCoordinates?>(null) }
                        var bodyCoords by remember(filePath) { mutableStateOf<LayoutCoordinates?>(null) }
                        var reportedMatchOffset by remember(filePath) { mutableStateOf<Pair<Int, Int>?>(null) }
                        val activeFindMatchIndex =
                            if (findState.isOpen) {
                                findState.activeMatchIndexFor(filePath)
                            } else {
                                -1
                            }

                        LaunchedEffect(findState.isOpen, findState.query, activeFindMatchIndex, reportedMatchOffset) {
                            if (!findState.isOpen || findState.query.isBlank() || activeFindMatchIndex < 0) return@LaunchedEffect
                            val reported = reportedMatchOffset ?: return@LaunchedEffect
                            if (reported.first != activeFindMatchIndex) return@LaunchedEffect
                            val cardItemIndex = 1
                            val matchOffsetInCardPx = reported.second
                            val itemInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == cardItemIndex }
                            val viewportHeightPx =
                                (listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset)
                                    .coerceAtLeast(0)
                            if (
                                shouldScrollToFindMatch(
                                    itemOffsetPx = itemInfo?.offset,
                                    matchOffsetInItemPx = matchOffsetInCardPx,
                                    viewportHeightPx = viewportHeightPx,
                                    topMarginPx = topMarginPx,
                                    bottomMarginPx = bottomMarginPx,
                                )
                            ) {
                                val targetScrollOffset =
                                    computeFindMatchScrollOffsetPx(
                                        matchOffsetInItemPx = matchOffsetInCardPx,
                                        topMarginPx = topMarginPx,
                                    )
                                if (reduceMotion) {
                                    listState.scrollToItem(cardItemIndex, targetScrollOffset)
                                } else {
                                    listState.animateScrollToItem(cardItemIndex, targetScrollOffset)
                                }
                            }
                        }

                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(OpenMailboxSpacing.lg),
                            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            item(key = "subject", contentType = "subject") {
                                Text(
                                    text = saved.subject.ifBlank { stringResource(R.string.thread_no_subject) },
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }

                            item(key = "card", contentType = "card") {
                                StationeryPaperCard(
                                    shape = MaterialTheme.shapes.large,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .onGloballyPositioned { coords -> cardCoords = coords },
                                ) {
                                    Column(
                                        modifier = Modifier.padding(OpenMailboxSpacing.lg),
                                        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                                    ) {
                                        Row(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .clip(MaterialTheme.shapes.small)
                                                    .clickable { showRecipients = !showRecipients },
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                                        ) {
                                            AccountAvatar(
                                                name = senderName,
                                                email = senderEmail,
                                                size = 40.dp,
                                                showContactPicture = settings.contactPictures,
                                            )
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                                ) {
                                                    Text(
                                                        text = senderName,
                                                        style =
                                                            MaterialTheme.typography.titleMedium.copy(
                                                                fontSize = 15.5.sp,
                                                                fontWeight = FontWeight.SemiBold,
                                                            ),
                                                        color = MaterialTheme.colorScheme.onSurface,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    if (formattedDate != null) {
                                                        Text(
                                                            text = formattedDate,
                                                            style =
                                                                MaterialTheme.typography.labelMedium.copy(
                                                                    fontFeatureSettings = "tnum",
                                                                ),
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            maxLines = 1,
                                                        )
                                                    }
                                                }
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                                ) {
                                                    Text(
                                                        text =
                                                            stringResource(
                                                                R.string.thread_to_recipients,
                                                                recipientsSummary(saved.to, meLabel = meLabel),
                                                            ),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f, fill = false),
                                                    )
                                                    Icon(
                                                        imageVector = Icons.Outlined.ExpandMore,
                                                        contentDescription =
                                                            stringResource(R.string.thread_cd_toggle_recipients),
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier =
                                                            Modifier
                                                                .size(16.dp)
                                                                .graphicsLayer {
                                                                    rotationZ = recipientsChevronRotation.value
                                                                },
                                                    )
                                                }
                                            }
                                        }

                                        val effectiveSenderAuth = saved.senderAuth ?: saved.body.senderAuth
                                        val isReplyToMismatch =
                                            hasReplyToMismatch(
                                                from = saved.from,
                                                replyTo = saved.replyTo,
                                                listId = saved.listId,
                                            )
                                        val isSenderAuthFailed = hasSenderAuthFailure(effectiveSenderAuth)

                                        AnimatedVisibility(
                                            visible = showRecipients,
                                            enter = PureMailMotion.expandEnter(),
                                            exit = PureMailMotion.shrinkExit(),
                                        ) {
                                            Surface(
                                                shape = StationeryIconBadgeShape,
                                                color = MaterialTheme.colorScheme.surfaceContainer,
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Column(
                                                    modifier =
                                                        Modifier.padding(
                                                            horizontal = 16.dp,
                                                            vertical = 14.dp,
                                                        ),
                                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    HeaderDetailRow(
                                                        label = stringResource(R.string.thread_header_from),
                                                        value = formatAddressList(saved.from).ifBlank { unknownSender },
                                                    )
                                                    if (saved.replyTo.isNotEmpty()) {
                                                        ReplyToHeaderRow(
                                                            replyTo = saved.replyTo,
                                                            isMismatch = isReplyToMismatch,
                                                        )
                                                    }
                                                    if (saved.to.isNotEmpty()) {
                                                        HeaderDetailRow(
                                                            label = stringResource(R.string.thread_header_to),
                                                            value = formatAddressList(saved.to),
                                                        )
                                                    }
                                                    if (saved.cc.isNotEmpty()) {
                                                        HeaderDetailRow(
                                                            label = stringResource(R.string.thread_header_cc),
                                                            value = formatAddressList(saved.cc),
                                                        )
                                                    }
                                                    if (saved.body.bcc.isNotEmpty()) {
                                                        HeaderDetailRow(
                                                            label = stringResource(R.string.thread_header_bcc),
                                                            value = formatAddressList(saved.body.bcc),
                                                        )
                                                    }
                                                    if (formattedDate != null) {
                                                        HeaderDetailRow(
                                                            label = stringResource(R.string.thread_header_date),
                                                            value = formattedDate,
                                                            tabular = true,
                                                        )
                                                    }
                                                    if (effectiveSenderAuth != null) {
                                                        SenderAuthHeaderRows(senderAuth = effectiveSenderAuth)
                                                    }
                                                }
                                            }
                                        }

                                        if (isSenderAuthFailed || isReplyToMismatch) {
                                            SenderSecurityWarningStrip(
                                                from = saved.from,
                                                replyTo = saved.replyTo,
                                                authFailed = isSenderAuthFailed,
                                                replyToMismatch = isReplyToMismatch,
                                                detailsExpanded = showRecipients,
                                                onToggleDetails = { showRecipients = !showRecipients },
                                            )
                                        }

                                        if (saved.body.hasRemoteContent && !allowRemoteImages) {
                                            Surface(
                                                shape = StationeryIconBadgeShape,
                                                color = MaterialTheme.colorScheme.surfaceContainer,
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Row(
                                                    modifier =
                                                        Modifier
                                                            .fillMaxWidth()
                                                            .padding(
                                                                horizontal = OpenMailboxSpacing.md,
                                                                vertical = OpenMailboxSpacing.sm,
                                                            ),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Outlined.HideImage,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                    Text(
                                                        text = stringResource(R.string.thread_remote_images_blocked),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    TextButton(onClick = { allowRemoteImages = true }) {
                                                        Text(stringResource(R.string.thread_load_remote_images))
                                                    }
                                                }
                                            }
                                        }

                                        val activeFindQuery = if (findState.isOpen) findState.query else ""
                                        val onActiveMatchOffsetInBody: (Int) -> Unit = { offsetInBodyPx ->
                                            val card = cardCoords
                                            val body = bodyCoords
                                            val bodyTopInCardPx =
                                                if (card != null && body != null && card.isAttached && body.isAttached) {
                                                    card
                                                        .localPositionOf(body, Offset.Zero)
                                                        .y
                                                        .roundToInt()
                                                        .coerceAtLeast(0)
                                                } else {
                                                    0
                                                }
                                            if (activeFindMatchIndex >= 0) {
                                                reportedMatchOffset = activeFindMatchIndex to (bodyTopInCardPx + offsetInBodyPx)
                                            }
                                        }
                                        Box(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .onGloballyPositioned { coords -> bodyCoords = coords },
                                        ) {
                                            if (
                                                !saved.body.html.isNullOrBlank() &&
                                                showPlainTextFallback &&
                                                saved.body.text.isNotBlank()
                                            ) {
                                                PlainTextFindBody(
                                                    text = saved.body.text,
                                                    findQuery = activeFindQuery,
                                                    activeMatchIndex = activeFindMatchIndex,
                                                    onFindMatchCountChanged = { count ->
                                                        findState.updateMatchCount(filePath, count)
                                                    },
                                                    onActiveMatchOffsetChanged = onActiveMatchOffsetInBody,
                                                    contentPadding = PaddingValues(0.dp),
                                                )
                                            } else {
                                                HtmlBodyWebView(
                                                    html = saved.body.html,
                                                    plainText = saved.body.text,
                                                    allowRemoteImages = allowRemoteImages,
                                                    renderMode = renderMode,
                                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                                    findQuery = activeFindQuery,
                                                    activeMatchIndex = activeFindMatchIndex,
                                                    onFindMatchCountChanged = { count ->
                                                        findState.updateMatchCount(filePath, count)
                                                    },
                                                    onActiveMatchOffsetChanged = onActiveMatchOffsetInBody,
                                                )
                                            }
                                        }

                                        if (saved.body.attachments.isNotEmpty()) {
                                            if (saved.body.attachments.size >= 2) {
                                                MessageAttachmentsHeader(
                                                    attachments = saved.body.attachments,
                                                    isSavingAll = isSavingAllAttachments,
                                                    onSaveAll = {
                                                        if (isSavingAllAttachments) return@MessageAttachmentsHeader
                                                        isSavingAllAttachments = true
                                                        val appContext = context.applicationContext
                                                        val attachments = saved.body.attachments
                                                        coroutineScope.launch {
                                                            val runDir =
                                                                File(
                                                                    appContext.cacheDir,
                                                                    "eml_attachments_bulk_save/${System.nanoTime()}",
                                                                )
                                                            val extractedFiles = mutableListOf<File>()
                                                            try {
                                                                val (savedCount, failedCount) =
                                                                    withContext(Dispatchers.IO) {
                                                                        runDir.mkdirs()
                                                                        val batchResult =
                                                                            runSuspendCatching {
                                                                                mailRepository.saveAttachmentsFromFile(
                                                                                    path = filePath,
                                                                                    indices = attachments.map { it.index },
                                                                                    directory = runDir.absolutePath,
                                                                                )
                                                                            }
                                                                        val extractedResults = batchResult.getOrNull()
                                                                        if (extractedResults == null) {
                                                                            batchResult.exceptionOrNull()?.let { err ->
                                                                                Log.w(
                                                                                    MESSAGE_FILE_TAG,
                                                                                    "Failed to extract .eml attachments: ${err.message}",
                                                                                    err,
                                                                                )
                                                                            }
                                                                            return@withContext 0 to attachments.size
                                                                        }
                                                                        extractedResults.forEach { res ->
                                                                            res.path
                                                                                ?.takeIf { it.isNotBlank() }
                                                                                ?.let { extractedFiles += File(it) }
                                                                        }
                                                                        val resultsByIndex =
                                                                            extractedResults.associateBy { it.index }
                                                                        var savedTotal = 0
                                                                        var failedTotal = 0
                                                                        for (att in attachments) {
                                                                            val result = resultsByIndex[att.index]
                                                                            val extractedPath = result?.path
                                                                            if (result == null ||
                                                                                extractedPath.isNullOrBlank() ||
                                                                                result.error != null
                                                                            ) {
                                                                                Log.w(
                                                                                    MESSAGE_FILE_TAG,
                                                                                    "Failed to extract .eml attachment ${att.filename}: ${result?.error ?: "missing result"}",
                                                                                )
                                                                                failedTotal++
                                                                                continue
                                                                            }
                                                                            val exported =
                                                                                try {
                                                                                    exportToDownloads(
                                                                                        appContext,
                                                                                        extractedPath,
                                                                                        att.filename,
                                                                                        att.mimeType,
                                                                                    )
                                                                                } catch (cancelled: CancellationException) {
                                                                                    throw cancelled
                                                                                } catch (err: Throwable) {
                                                                                    Result.failure<Any>(err)
                                                                                }
                                                                            exported
                                                                                .onSuccess {
                                                                                    savedTotal++
                                                                                }.onFailure { err ->
                                                                                    Log.w(
                                                                                        MESSAGE_FILE_TAG,
                                                                                        "Failed to save .eml attachment ${att.filename} to Downloads: ${err.message}",
                                                                                        err,
                                                                                    )
                                                                                    failedTotal++
                                                                                }
                                                                        }
                                                                        savedTotal to failedTotal
                                                                    }
                                                                val feedback =
                                                                    when {
                                                                        savedCount > 0 && failedCount == 0 -> {
                                                                            resources.getQuantityString(
                                                                                R.plurals.attach_saved_all_to_downloads,
                                                                                savedCount,
                                                                                savedCount,
                                                                            )
                                                                        }

                                                                        savedCount > 0 && failedCount > 0 -> {
                                                                            resources.getQuantityString(
                                                                                R.plurals.attach_saved_all_partial,
                                                                                savedCount,
                                                                                savedCount,
                                                                                failedCount,
                                                                            )
                                                                        }

                                                                        else -> {
                                                                            resources.getString(
                                                                                R.string.attach_error_save_all_failed,
                                                                            )
                                                                        }
                                                                    }
                                                                snackbarHostState.showSnackbar(feedback)
                                                            } finally {
                                                                withContext(NonCancellable + Dispatchers.IO) {
                                                                    extractedFiles.forEach { file -> runCatching { file.delete() } }
                                                                    runCatching { runDir.deleteRecursively() }
                                                                }
                                                                isSavingAllAttachments = false
                                                            }
                                                        }
                                                    },
                                                )
                                            }
                                            LazyRow(
                                                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                            ) {
                                                items(
                                                    items = saved.body.attachments,
                                                    key = { it.index },
                                                    contentType = { "attachment" },
                                                ) { att ->
                                                    AssistChip(
                                                        onClick = { onOpenAttachment(filePath, att) },
                                                        label = {
                                                            Text(
                                                                text = "${att.filename} · ${formatFileSize(att.size)}",
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                        },
                                                        leadingIcon = {
                                                            Icon(
                                                                imageVector = Icons.Outlined.AttachFile,
                                                                contentDescription = null,
                                                                modifier = Modifier.size(16.dp),
                                                            )
                                                        },
                                                        shape = MaterialTheme.shapes.small,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (!calendarIcs.isNullOrBlank()) {
                                item(key = "calendar", contentType = "calendar") {
                                    CalendarInviteCard(
                                        icsContent = calendarIcs,
                                        showRsvpActions = false,
                                        timeFormat = settings.timeFormat,
                                        onAddToCalendar = { event ->
                                            try {
                                                context.startActivity(createCalendarInsertIntent(event))
                                            } catch (_: ActivityNotFoundException) {
                                                coroutineScope.launch {
                                                    snackbarHostState.showSnackbar(
                                                        resources.getString(R.string.thread_invite_no_calendar_app),
                                                    )
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val MESSAGE_FILE_TAG = "MessageFileScreen"
