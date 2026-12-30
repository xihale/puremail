package top.xihale.puremail.feature.attachment

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.xihale.puremail.R
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.feature.inbox.formatFileSize
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.ErrorState
import top.xihale.puremail.ui.components.FullScreenExpressiveLoading
import top.xihale.puremail.ui.components.StationeryTileShape
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.icons.Description
import top.xihale.puremail.ui.icons.Download
import top.xihale.puremail.ui.icons.ErrorOutline
import top.xihale.puremail.ui.icons.OpenInNew
import top.xihale.puremail.ui.motion.PureMailMotion
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.util.runSuspendCatching
import top.xihale.puremail.util.saveToDownloads
import java.io.File
import java.io.Reader

internal const val MAX_TEXT_PREVIEW_CHARS = 65_536
private const val IMAGE_MAX_SCALE = 5f
private const val IMAGE_DOUBLE_TAP_SCALE = 2.5f
private const val MAX_GALLERY_DOTS = 8

internal data class TextPreviewResult(
    val text: String,
    val isTruncated: Boolean,
)

internal fun readTextPreview(
    reader: Reader,
    maxChars: Int = MAX_TEXT_PREVIEW_CHARS,
): TextPreviewResult {
    val safeLimit = maxChars.coerceAtLeast(0)
    if (safeLimit == 0) {
        return TextPreviewResult(text = "", isTruncated = reader.read() != -1)
    }
    val buf = CharArray(safeLimit)
    var totalRead = 0
    while (totalRead < safeLimit) {
        val count = reader.read(buf, totalRead, safeLimit - totalRead)
        if (count <= 0) break
        totalRead += count
    }
    val isTruncated = totalRead == safeLimit && reader.read() != -1
    val text = if (totalRead > 0) String(buf, 0, totalRead) else ""
    return TextPreviewResult(text = text, isTruncated = isTruncated)
}

private fun resolveEffectiveMimeType(
    filename: String,
    mimeType: String,
): String {
    val isPdf = isPdfAttachment(filename, mimeType)
    val cleanMime = mimeType.substringBefore(';').trim()
    return if (isPdf && (cleanMime.isBlank() || cleanMime.equals("application/octet-stream", ignoreCase = true))) {
        "application/pdf"
    } else {
        mimeType
    }
}

private sealed interface AttachmentPreviewUiState {
    data object Loading : AttachmentPreviewUiState

    data class Error(
        val message: String?,
    ) : AttachmentPreviewUiState

    data class Content(
        val savedPath: String,
        val imagePath: String?,
        val textPreview: TextPreviewResult?,
        val isPdf: Boolean,
    ) : AttachmentPreviewUiState
}

/**
 * Attachment download, inline preview (images, PDFs & text), horizontal swipe gallery,
 * and Android `FileProvider` view/share screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachmentPreviewScreen(
    mailRepository: MailRepository,
    emailId: String?,
    attachmentIndex: Int,
    filename: String,
    mimeType: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    sizeBytes: Double = 0.0,
    emlFilePath: String? = null,
    queue: AttachmentNavQueue? = null,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val reduceMotion = LocalReduceMotion.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    val resolvedQueue =
        remember(queue, emailId, emlFilePath, attachmentIndex, filename, mimeType, sizeBytes) {
            resolveAttachmentQueue(
                registeredQueue = queue,
                fallbackItem =
                    AttachmentQueueItem(
                        emailId = emailId,
                        emlFilePath = emlFilePath,
                        attachmentIndex = attachmentIndex,
                        filename = filename,
                        mimeType = mimeType,
                        sizeBytes = sizeBytes,
                    ),
            )
        }
    val items = resolvedQueue.items
    val isGallery = items.size > 1

    val pagerState =
        rememberPagerState(
            initialPage = resolvedQueue.safeInitialIndex,
            pageCount = { items.size },
        )
    val flingBehavior =
        if (reduceMotion) {
            PagerDefaults.flingBehavior(
                state = pagerState,
                snapAnimationSpec = snap(),
            )
        } else {
            PagerDefaults.flingBehavior(state = pagerState)
        }

    val pageZoomedStates = remember(resolvedQueue) { mutableStateMapOf<Int, Boolean>() }
    val pageLoadedContents =
        remember(resolvedQueue) {
            mutableStateMapOf<String, AttachmentPreviewUiState.Content>()
        }
    val savingItemKeys = remember(resolvedQueue) { mutableStateMapOf<String, Boolean>() }

    val settledPageIndex by remember(pagerState, items.size) {
        derivedStateOf { pagerState.settledPage.coerceIn(0, (items.size - 1).coerceAtLeast(0)) }
    }
    val activeItem = items[settledPageIndex]
    val activeEffectiveMimeType =
        remember(activeItem.filename, activeItem.mimeType) {
            resolveEffectiveMimeType(activeItem.filename, activeItem.mimeType)
        }
    val activeSavedPath = pageLoadedContents[activeItem.key]?.savedPath
    val isSavingActiveToDownloads = savingItemKeys[activeItem.key] == true

    val isCurrentPageZoomed by remember(pagerState, pageZoomedStates) {
        derivedStateOf { pageZoomedStates[pagerState.currentPage] == true }
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                title = {
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                        ) {
                            Text(
                                text = activeItem.filename.ifBlank { stringResource(R.string.attach_default_name) },
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (isGallery) {
                                val positionCd =
                                    stringResource(
                                        R.string.attach_gallery_position_cd,
                                        settledPageIndex + 1,
                                        items.size,
                                    )
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier =
                                        Modifier.semantics(mergeDescendants = true) {
                                            contentDescription = positionCd
                                        },
                                ) {
                                    Text(
                                        text =
                                            stringResource(
                                                R.string.attach_gallery_counter,
                                                settledPageIndex + 1,
                                                items.size,
                                            ),
                                        style =
                                            MaterialTheme.typography.labelSmall.copy(
                                                fontWeight = FontWeight.Medium,
                                                fontFeatureSettings = "tnum",
                                            ),
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                        if (activeItem.sizeBytes > 0.0) {
                            Text(
                                text =
                                    "${activeItem.mimeType.ifBlank { "application/octet-stream" }} · " +
                                        formatFileSize(activeItem.sizeBytes),
                                style =
                                    MaterialTheme.typography.bodySmall.copy(
                                        fontFeatureSettings = "tnum",
                                    ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.attach_back),
                        )
                    }
                },
                actions = {
                    activeSavedPath?.let { path ->
                        val savingDescription = stringResource(R.string.attach_saving_to_downloads)
                        val targetItem = activeItem
                        val targetEffectiveMime = activeEffectiveMimeType
                        IconButton(
                            enabled = !isSavingActiveToDownloads,
                            onClick = {
                                if (savingItemKeys[targetItem.key] == true) return@IconButton
                                savingItemKeys[targetItem.key] = true
                                coroutineScope.launch {
                                    val saved =
                                        try {
                                            withContext(Dispatchers.IO) {
                                                saveToDownloads(
                                                    context,
                                                    path,
                                                    targetItem.filename,
                                                    targetEffectiveMime,
                                                )
                                            }
                                        } finally {
                                            savingItemKeys.remove(targetItem.key)
                                        }
                                    saved
                                        .onSuccess { (displayName, uri) ->
                                            val result =
                                                snackbarHostState.showSnackbar(
                                                    message =
                                                        resources.getString(
                                                            R.string.attach_saved_to_downloads,
                                                            displayName,
                                                        ),
                                                    actionLabel = resources.getString(R.string.attach_open),
                                                    duration = SnackbarDuration.Short,
                                                )
                                            if (result == SnackbarResult.ActionPerformed) {
                                                openUriExternally(context, uri, targetEffectiveMime)
                                            }
                                        }.onFailure { err ->
                                            Log.w(TAG, "Attachment save to Downloads failed: ${err.message}", err)
                                            snackbarHostState.showSnackbar(
                                                UserFacingErrorMapper
                                                    .map(
                                                        err,
                                                        fallbackRes = R.string.attach_error_save_failed,
                                                    ).resolve(resources),
                                            )
                                        }
                                }
                            },
                        ) {
                            if (isSavingActiveToDownloads) {
                                if (reduceMotion) {
                                    CircularProgressIndicator(
                                        progress = { 0.65f },
                                        modifier =
                                            Modifier
                                                .size(20.dp)
                                                .semantics { contentDescription = savingDescription },
                                        strokeWidth = 2.25.dp,
                                        strokeCap = StrokeCap.Round,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                } else {
                                    CircularProgressIndicator(
                                        modifier =
                                            Modifier
                                                .size(20.dp)
                                                .semantics { contentDescription = savingDescription },
                                        strokeWidth = 2.25.dp,
                                        strokeCap = StrokeCap.Round,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            } else {
                                Icon(
                                    Icons.Outlined.Download,
                                    contentDescription = stringResource(R.string.attach_save_to_downloads),
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                val ok =
                                    shareAttachmentFile(
                                        context,
                                        path,
                                        targetEffectiveMime,
                                        targetItem.filename,
                                    )
                                if (!ok) {
                                    coroutineScope.launch {
                                        snackbarHostState.showSnackbar(
                                            resources.getString(R.string.attach_error_share_failed),
                                        )
                                    }
                                }
                            },
                        ) {
                            Icon(
                                Icons.Outlined.Share,
                                contentDescription = stringResource(R.string.attach_share_attachment),
                            )
                        }
                    }
                },
            )
        },
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
        ) {
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                flingBehavior = flingBehavior,
                userScrollEnabled = isGallery && !isCurrentPageZoomed,
                key = { index -> items[index].key },
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val item = items[page]
                val isActivePage = page == pagerState.currentPage
                AttachmentGalleryPage(
                    mailRepository = mailRepository,
                    item = item,
                    cachedContent = pageLoadedContents[item.key],
                    isActivePage = isActivePage,
                    pageIndex = page,
                    totalCount = items.size,
                    snackbarHostState = snackbarHostState,
                    onBack = onBack,
                    onContentLoaded = { content ->
                        pageLoadedContents[item.key] = content
                    },
                    onZoomedChanged = { zoomed ->
                        if (zoomed) {
                            pageZoomedStates[page] = true
                        } else {
                            pageZoomedStates.remove(page)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun AttachmentGalleryPage(
    mailRepository: MailRepository,
    item: AttachmentQueueItem,
    cachedContent: AttachmentPreviewUiState.Content?,
    isActivePage: Boolean,
    pageIndex: Int,
    totalCount: Int,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onContentLoaded: (AttachmentPreviewUiState.Content) -> Unit,
    onZoomedChanged: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val coroutineScope = rememberCoroutineScope()

    var loadedContent by remember(item.key) { mutableStateOf(cachedContent) }
    var pdfFallback by remember(item.key) { mutableStateOf<PdfOpenFailure?>(null) }
    var isLoading by remember(item.key) { mutableStateOf(cachedContent == null) }
    var errorMessage by remember(item.key) { mutableStateOf<String?>(null) }
    var retryAttempt by remember(item.key) { mutableIntStateOf(0) }

    val isPdf = remember(item.filename, item.mimeType) { isPdfAttachment(item.filename, item.mimeType) }
    val effectiveMimeType =
        remember(item.filename, item.mimeType) {
            resolveEffectiveMimeType(item.filename, item.mimeType)
        }

    LaunchedEffect(item.emailId, item.emlFilePath, item.attachmentIndex, retryAttempt) {
        val existing = loadedContent ?: cachedContent
        if (existing != null && retryAttempt == 0 && File(existing.savedPath).exists()) {
            loadedContent = existing
            isLoading = false
            return@LaunchedEffect
        }
        isLoading = true
        errorMessage = null
        pdfFallback = null
        runSuspendCatching {
            val destDir =
                withContext(Dispatchers.IO) {
                    File(context.cacheDir, "attachments").apply { mkdirs() }
                }
            val path =
                when {
                    !item.emlFilePath.isNullOrBlank() -> {
                        mailRepository.saveAttachmentFromFile(
                            path = item.emlFilePath,
                            index = item.attachmentIndex,
                            directory = destDir.absolutePath,
                        )
                    }

                    !item.emailId.isNullOrBlank() -> {
                        mailRepository.saveAttachment(
                            emailId = item.emailId,
                            index = item.attachmentIndex,
                            directory = destDir.absolutePath,
                        )
                    }

                    else -> {
                        error(resources.getString(R.string.attach_error_missing_source))
                    }
                }
            (context.applicationContext as? top.xihale.puremail.PureMailApp)
                ?.container
                ?.cacheManager
                ?.touchAttachmentFile(path)
            val resolvedImage =
                if (item.mimeType.startsWith("image/", ignoreCase = true)) {
                    mailRepository.readableImage(path) ?: path
                } else {
                    null
                }
            val resolvedText =
                if (item.mimeType.startsWith("text/", ignoreCase = true)) {
                    withContext(Dispatchers.IO) {
                        val file = File(path)
                        if (file.exists()) {
                            file.inputStream().bufferedReader().use { reader ->
                                readTextPreview(reader)
                            }
                        } else {
                            null
                        }
                    }
                } else {
                    null
                }
            AttachmentPreviewUiState.Content(
                savedPath = path,
                imagePath = resolvedImage,
                textPreview = resolvedText,
                isPdf = isPdf,
            )
        }.onSuccess { content ->
            loadedContent = content
            onContentLoaded(content)
            isLoading = false
        }.onFailure { err ->
            Log.w(TAG, "Attachment download/preview failed: ${err.message}", err)
            errorMessage =
                UserFacingErrorMapper
                    .map(
                        err,
                        fallbackRes = R.string.attach_error_download_failed,
                    ).resolve(resources)
            isLoading = false
        }
    }

    val previewState: AttachmentPreviewUiState =
        when {
            isLoading -> AttachmentPreviewUiState.Loading
            errorMessage != null || loadedContent == null -> AttachmentPreviewUiState.Error(errorMessage)
            else -> loadedContent!!
        }

    Crossfade(
        targetState = previewState,
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "attachment_preview_state",
        modifier = Modifier.fillMaxSize(),
    ) { screenState ->
        when (screenState) {
            AttachmentPreviewUiState.Loading -> {
                FullScreenExpressiveLoading(message = stringResource(R.string.attach_downloading))
            }

            is AttachmentPreviewUiState.Error -> {
                ErrorState(
                    icon = Icons.Outlined.ErrorOutline,
                    title = stringResource(R.string.attach_error_open_title),
                    message = screenState.message,
                    onRetry = { retryAttempt += 1 },
                    secondaryActionLabel = stringResource(R.string.attach_go_back),
                    onSecondaryAction = onBack,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            is AttachmentPreviewUiState.Content -> {
                val path = screenState.savedPath
                val imagePath = screenState.imagePath
                if (imagePath != null) {
                    // Free edge-to-edge zoomable image canvas (no outer box/card)
                    val zoomPanState = rememberAttachmentZoomPanState(imagePath)
                    var containerSize by remember { mutableStateOf(IntSize.Zero) }
                    var showOverlayActions by remember(imagePath) { mutableStateOf(true) }
                    var imageDecodeFailed by remember(imagePath) { mutableStateOf(false) }

                    val isZoomed by remember(zoomPanState) {
                        derivedStateOf { isAttachmentZoomLocked(zoomPanState.scale) }
                    }

                    LaunchedEffect(isZoomed) {
                        onZoomedChanged(isZoomed)
                    }

                    DisposableEffect(imagePath) {
                        onDispose { onZoomedChanged(false) }
                    }

                    LaunchedEffect(isActivePage) {
                        if (!isActivePage && isAttachmentZoomLocked(zoomPanState.scale)) {
                            zoomPanState.snapTo(
                                targetScale = ATTACHMENT_MIN_SCALE,
                                targetOffset = Offset.Zero,
                            )
                        }
                    }

                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .clipToBounds()
                                .onSizeChanged { containerSize = it }
                                .pointerInput(imagePath) {
                                    detectTapGestures(
                                        onTap = { showOverlayActions = !showOverlayActions },
                                        onDoubleTap = { tapOffset ->
                                            val target =
                                                computeAttachmentDoubleTapTarget(
                                                    currentScale = zoomPanState.scale,
                                                    tapOffset = tapOffset,
                                                    containerWidthPx = containerSize.width,
                                                    containerHeightPx = containerSize.height,
                                                    doubleTapScale = IMAGE_DOUBLE_TAP_SCALE,
                                                )
                                            zoomPanState.animateTo(
                                                targetScale = target.scale,
                                                targetOffset = target.offset,
                                            )
                                        },
                                    )
                                }.pointerInput(imagePath) {
                                    awaitEachGesture {
                                        awaitFirstDown(requireUnconsumed = false)
                                        do {
                                            val event = awaitPointerEvent()
                                            val pointerCount = event.changes.count { it.pressed }
                                            val zoomed = isAttachmentZoomLocked(zoomPanState.scale)
                                            if (pointerCount >= 2 || zoomed) {
                                                val zoomChange = event.calculateZoom()
                                                val panChange = event.calculatePan()
                                                val hasTransform = zoomChange != 1f || panChange != Offset.Zero
                                                if (hasTransform) {
                                                    val update =
                                                        computeAttachmentZoomPanUpdate(
                                                            currentScale = zoomPanState.scale,
                                                            currentOffset = zoomPanState.offset,
                                                            zoomChange = zoomChange,
                                                            panChange = panChange,
                                                            containerWidthPx = containerSize.width,
                                                            containerHeightPx = containerSize.height,
                                                            maxScale = IMAGE_MAX_SCALE,
                                                        )
                                                    zoomPanState.snapTo(
                                                        targetScale = update.scale,
                                                        targetOffset = update.offset,
                                                    )
                                                    event.changes.forEach { change ->
                                                        if (change.positionChanged()) {
                                                            change.consume()
                                                        }
                                                    }
                                                }
                                            }
                                        } while (event.changes.any { it.pressed })
                                    }
                                },
                    ) {
                        AsyncImage(
                            model = File(imagePath),
                            contentDescription = item.filename,
                            contentScale = ContentScale.Fit,
                            onError = {
                                imageDecodeFailed = true
                                showOverlayActions = true
                            },
                            onSuccess = { imageDecodeFailed = false },
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .attachmentZoomPanGraphicsLayer(zoomPanState),
                        )

                        if (imageDecodeFailed) {
                            Text(
                                text = stringResource(R.string.attach_pdf_preview_unavailable),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier =
                                    Modifier
                                        .align(Alignment.Center)
                                        .padding(horizontal = OpenMailboxSpacing.lg),
                            )
                        }

                        AnimatedVisibility(
                            visible = showOverlayActions,
                            enter = PureMailMotion.fadeEnter(),
                            exit = PureMailMotion.fadeExit(),
                            modifier =
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth(),
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (totalCount in 2..MAX_GALLERY_DOTS) {
                                    AttachmentGalleryDots(
                                        currentPage = pageIndex,
                                        totalCount = totalCount,
                                    )
                                }
                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(
                                                horizontal = OpenMailboxSpacing.lg,
                                                vertical = OpenMailboxSpacing.md,
                                            ),
                                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            val ok =
                                                shareAttachmentFile(
                                                    context,
                                                    path,
                                                    effectiveMimeType,
                                                    item.filename,
                                                )
                                            if (!ok) {
                                                coroutineScope.launch {
                                                    snackbarHostState.showSnackbar(
                                                        resources.getString(R.string.attach_error_share_failed),
                                                    )
                                                }
                                            }
                                        },
                                        shape = CircleShape,
                                        modifier =
                                            Modifier
                                                .weight(1f)
                                                .height(52.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Share,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.size(8.dp))
                                        Text(stringResource(R.string.attach_share))
                                    }
                                    Button(
                                        onClick = {
                                            val ok = openAttachmentExternally(context, path, effectiveMimeType)
                                            if (!ok) {
                                                coroutineScope.launch {
                                                    snackbarHostState.showSnackbar(
                                                        resources.getString(R.string.attach_error_no_app),
                                                    )
                                                }
                                            }
                                        },
                                        shape = CircleShape,
                                        modifier =
                                            Modifier
                                                .weight(1f)
                                                .height(52.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.size(8.dp))
                                        Text(stringResource(R.string.attach_open_with))
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val showInlinePdf = screenState.isPdf && pdfFallback == null
                    Column(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .padding(
                                    start = if (showInlinePdf) 0.dp else OpenMailboxSpacing.lg,
                                    end = if (showInlinePdf) 0.dp else OpenMailboxSpacing.lg,
                                    top = if (showInlinePdf) 0.dp else OpenMailboxSpacing.lg,
                                    bottom = OpenMailboxSpacing.lg,
                                ),
                        verticalArrangement =
                            Arrangement.spacedBy(
                                if (showInlinePdf) OpenMailboxSpacing.sm else OpenMailboxSpacing.lg,
                            ),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            when {
                                showInlinePdf -> {
                                    PdfPreviewPane(
                                        filePath = path,
                                        onFallback = { failure -> pdfFallback = failure },
                                        isActivePage = isActivePage,
                                        onZoomedChanged = onZoomedChanged,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }

                                screenState.textPreview != null -> {
                                    Column(
                                        modifier = Modifier.fillMaxSize(),
                                        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                    ) {
                                        if (screenState.textPreview.isTruncated) {
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = MaterialTheme.colorScheme.secondaryContainer,
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Row(
                                                    modifier =
                                                        Modifier
                                                            .fillMaxWidth()
                                                            .padding(
                                                                start = OpenMailboxSpacing.md,
                                                                end = OpenMailboxSpacing.xs,
                                                                top = OpenMailboxSpacing.xs,
                                                                bottom = OpenMailboxSpacing.xs,
                                                            ),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Outlined.Info,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                                                    Text(
                                                        text = stringResource(R.string.attach_text_truncated_notice),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    TextButton(
                                                        onClick = {
                                                            val ok =
                                                                openAttachmentExternally(
                                                                    context,
                                                                    path,
                                                                    effectiveMimeType,
                                                                )
                                                            if (!ok) {
                                                                coroutineScope.launch {
                                                                    snackbarHostState.showSnackbar(
                                                                        resources.getString(R.string.attach_error_no_app),
                                                                    )
                                                                }
                                                            }
                                                        },
                                                    ) {
                                                        Text(
                                                            text = stringResource(R.string.attach_open_with),
                                                            style = MaterialTheme.typography.labelLarge,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        Surface(
                                            shape = StationeryTileShape,
                                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                                            border = thingsPaperBorder(),
                                            shadowElevation = thingsPaperShadowElevation(),
                                            modifier =
                                                Modifier
                                                    .weight(1f)
                                                    .fillMaxWidth(),
                                        ) {
                                            SelectionContainer(
                                                modifier =
                                                    Modifier
                                                        .fillMaxSize()
                                                        .verticalScroll(rememberScrollState())
                                                        .padding(OpenMailboxSpacing.lg),
                                            ) {
                                                Text(
                                                    text = screenState.textPreview.text,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                )
                                            }
                                        }
                                    }
                                }

                                else -> {
                                    Surface(
                                        shape = StationeryTileShape,
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        border = thingsPaperBorder(),
                                        shadowElevation = thingsPaperShadowElevation(),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .padding(OpenMailboxSpacing.xl),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Description,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(48.dp),
                                            )
                                            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))
                                            Text(
                                                text =
                                                    item.filename.ifBlank {
                                                        stringResource(R.string.attach_default_name)
                                                    },
                                                style = MaterialTheme.typography.titleMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            val binaryFileLabel = stringResource(R.string.attach_binary_file)
                                            Text(
                                                text =
                                                    buildString {
                                                        append(effectiveMimeType.ifBlank { binaryFileLabel })
                                                        if (item.sizeBytes > 0.0) {
                                                            append(" · ")
                                                            append(formatFileSize(item.sizeBytes))
                                                        }
                                                    },
                                                style =
                                                    MaterialTheme.typography.bodySmall.copy(
                                                        fontFeatureSettings = "tnum",
                                                    ),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            val hintRes =
                                                when (pdfFallback) {
                                                    PdfOpenFailure.Encrypted -> R.string.attach_pdf_encrypted_hint
                                                    PdfOpenFailure.Unsupported -> R.string.attach_pdf_preview_unavailable
                                                    null -> null
                                                }
                                            if (hintRes != null) {
                                                Text(
                                                    text = stringResource(hintRes),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (totalCount in 2..MAX_GALLERY_DOTS) {
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                AttachmentGalleryDots(
                                    currentPage = pageIndex,
                                    totalCount = totalCount,
                                )
                            }
                        }

                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        horizontal = if (showInlinePdf) OpenMailboxSpacing.lg else 0.dp,
                                    ),
                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val ok =
                                        shareAttachmentFile(
                                            context,
                                            path,
                                            effectiveMimeType,
                                            item.filename,
                                        )
                                    if (!ok) {
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar(
                                                resources.getString(R.string.attach_error_share_failed),
                                            )
                                        }
                                    }
                                },
                                shape = CircleShape,
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .height(52.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Share,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.size(8.dp))
                                Text(stringResource(R.string.attach_share))
                            }
                            Button(
                                onClick = {
                                    val ok = openAttachmentExternally(context, path, effectiveMimeType)
                                    if (!ok) {
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar(
                                                resources.getString(R.string.attach_error_no_app),
                                            )
                                        }
                                    }
                                },
                                shape = CircleShape,
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .height(52.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.size(8.dp))
                                Text(stringResource(R.string.attach_open_with))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachmentGalleryDots(
    currentPage: Int,
    totalCount: Int,
    modifier: Modifier = Modifier,
) {
    val pagesCd = stringResource(R.string.attach_gallery_pages_cd, currentPage + 1, totalCount)
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            modifier.semantics(mergeDescendants = true) {
                contentDescription = pagesCd
            },
    ) {
        repeat(totalCount) { index ->
            val isSelected = index == currentPage
            Box(
                modifier =
                    Modifier
                        .size(if (isSelected) 8.dp else 6.dp)
                        .clip(CircleShape)
                        .background(
                            if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                        ),
            )
        }
    }
}

private fun openAttachmentExternally(
    context: Context,
    filePath: String,
    mimeType: String,
): Boolean =
    runCatching {
        val file = File(filePath)
        val uri =
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
        openUriExternally(context, uri, mimeType)
    }.getOrDefault(false)

private fun openUriExternally(
    context: Context,
    uri: Uri,
    mimeType: String,
): Boolean =
    runCatching {
        val intent =
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.attach_chooser_open)))
        true
    }.getOrDefault(false)

private fun shareAttachmentFile(
    context: Context,
    filePath: String,
    mimeType: String,
    filename: String,
): Boolean =
    runCatching {
        val file = File(filePath)
        val uri =
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
        val intent =
            Intent(Intent.ACTION_SEND).apply {
                type = mimeType.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TITLE, filename)
                clipData = ClipData.newRawUri(filename, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.attach_share_attachment)))
        true
    }.getOrDefault(false)

private const val TAG = "AttachmentPreviewScreen"
