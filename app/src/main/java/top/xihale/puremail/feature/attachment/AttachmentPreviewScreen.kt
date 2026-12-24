package top.xihale.puremail.feature.attachment

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import java.io.File
import java.io.Reader

internal const val MAX_TEXT_PREVIEW_CHARS = 65_536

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
 * Attachment download, inline preview (images & text), and Android `FileProvider`
 * view/share screen.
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
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val reduceMotion = LocalReduceMotion.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    var savedFilePath by remember(emailId, emlFilePath, attachmentIndex) { mutableStateOf<String?>(null) }
    var imagePreviewPath by remember(emailId, emlFilePath, attachmentIndex) { mutableStateOf<String?>(null) }
    var textPreview by remember(emailId, emlFilePath, attachmentIndex) { mutableStateOf<TextPreviewResult?>(null) }
    var pdfFallback by remember(emailId, emlFilePath, attachmentIndex) { mutableStateOf<PdfOpenFailure?>(null) }
    var isLoading by remember(emailId, emlFilePath, attachmentIndex) { mutableStateOf(true) }
    var isSavingToDownloads by remember(emailId, emlFilePath, attachmentIndex) { mutableStateOf(false) }
    var errorMessage by remember(emailId, emlFilePath, attachmentIndex) { mutableStateOf<String?>(null) }
    var retryAttempt by remember(emailId, emlFilePath, attachmentIndex) { mutableIntStateOf(0) }

    val isPdf = remember(filename, mimeType) { isPdfAttachment(filename, mimeType) }
    val effectiveMimeType =
        remember(isPdf, mimeType) {
            val cleanMime = mimeType.substringBefore(';').trim()
            if (isPdf && (cleanMime.isBlank() || cleanMime.equals("application/octet-stream", ignoreCase = true))) {
                "application/pdf"
            } else {
                mimeType
            }
        }

    LaunchedEffect(emailId, emlFilePath, attachmentIndex, retryAttempt) {
        isLoading = true
        errorMessage = null
        pdfFallback = null
        val destDir = File(context.cacheDir, "attachments").apply { mkdirs() }
        runCatching {
            val path =
                when {
                    !emlFilePath.isNullOrBlank() -> {
                        mailRepository.saveAttachmentFromFile(
                            path = emlFilePath,
                            index = attachmentIndex,
                            directory = destDir.absolutePath,
                        )
                    }

                    !emailId.isNullOrBlank() -> {
                        mailRepository.saveAttachment(
                            emailId = emailId,
                            index = attachmentIndex,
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
            val file = File(path)
            val resolvedImage =
                if (mimeType.startsWith("image/", ignoreCase = true)) {
                    mailRepository.readableImage(path) ?: path
                } else {
                    null
                }
            val resolvedText =
                if (mimeType.startsWith("text/", ignoreCase = true) && file.exists()) {
                    withContext(Dispatchers.IO) {
                        file.inputStream().bufferedReader().use { reader ->
                            readTextPreview(reader)
                        }
                    }
                } else {
                    null
                }
            Triple(path, resolvedImage, resolvedText)
        }.onSuccess { (path, imgPath, txt) ->
            savedFilePath = path
            imagePreviewPath = imgPath
            textPreview = txt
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
            isLoading -> {
                AttachmentPreviewUiState.Loading
            }

            errorMessage != null || savedFilePath == null -> {
                AttachmentPreviewUiState.Error(errorMessage)
            }

            else -> {
                AttachmentPreviewUiState.Content(
                    savedPath = savedFilePath!!,
                    imagePath = imagePreviewPath,
                    textPreview = textPreview,
                    isPdf = isPdf,
                )
            }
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
                        Text(
                            text = filename.ifBlank { stringResource(R.string.attach_default_name) },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (sizeBytes > 0.0) {
                            Text(
                                text = "${mimeType.ifBlank { "application/octet-stream" }} · ${formatFileSize(sizeBytes)}",
                                style = MaterialTheme.typography.bodySmall,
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
                    savedFilePath?.let { path ->
                        val savingDescription = stringResource(R.string.attach_saving_to_downloads)
                        IconButton(
                            enabled = !isSavingToDownloads,
                            onClick = {
                                if (isSavingToDownloads) return@IconButton
                                isSavingToDownloads = true
                                coroutineScope.launch {
                                    val saved =
                                        try {
                                            withContext(Dispatchers.IO) {
                                                saveToDownloads(context, path, filename, effectiveMimeType)
                                            }
                                        } finally {
                                            isSavingToDownloads = false
                                        }
                                    saved
                                        .onSuccess { (displayName, uri) ->
                                            val result =
                                                snackbarHostState.showSnackbar(
                                                    message = resources.getString(R.string.attach_saved_to_downloads, displayName),
                                                    actionLabel = resources.getString(R.string.attach_open),
                                                    duration = SnackbarDuration.Short,
                                                )
                                            if (result == SnackbarResult.ActionPerformed) {
                                                openUriExternally(context, uri, effectiveMimeType)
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
                            if (isSavingToDownloads) {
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
                                Icon(Icons.Outlined.Download, contentDescription = stringResource(R.string.attach_save_to_downloads))
                            }
                        }
                        IconButton(
                            onClick = {
                                val ok = shareAttachmentFile(context, path, mimeType, filename)
                                if (!ok) {
                                    coroutineScope.launch {
                                        snackbarHostState.showSnackbar(resources.getString(R.string.attach_error_share_failed))
                                    }
                                }
                            },
                        ) {
                            Icon(Icons.Outlined.Share, contentDescription = stringResource(R.string.attach_share_attachment))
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
            Crossfade(
                targetState = previewState,
                animationSpec = PureMailMotion.fastEffectsSpec(),
                label = "attachment_preview_state",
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
                            val scale = remember(imagePath) { Animatable(1f) }
                            val offset = remember(imagePath) { Animatable(Offset.Zero, Offset.VectorConverter) }
                            var containerSize by remember { mutableStateOf(IntSize.Zero) }
                            var showOverlayActions by remember(imagePath) { mutableStateOf(true) }
                            var imageDecodeFailed by remember(imagePath) { mutableStateOf(false) }
                            val reduceMotion = LocalReduceMotion.current
                            val zoomSpec = PureMailMotion.fastSpatialSpec<Float>()
                            val offsetSpec = PureMailMotion.fastSpatialSpec<Offset>()

                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .clipToBounds()
                                        .onSizeChanged { containerSize = it }
                                        .pointerInput(imagePath, reduceMotion) {
                                            detectTapGestures(
                                                onTap = { showOverlayActions = !showOverlayActions },
                                                onDoubleTap = { tapOffset ->
                                                    if (scale.value > 1.05f) {
                                                        coroutineScope.launch {
                                                            if (reduceMotion) {
                                                                scale.snapTo(1f)
                                                                offset.snapTo(Offset.Zero)
                                                            } else {
                                                                launch { scale.animateTo(1f, animationSpec = zoomSpec) }
                                                                launch { offset.animateTo(Offset.Zero, animationSpec = offsetSpec) }
                                                            }
                                                        }
                                                    } else {
                                                        val targetScale = 2.5f
                                                        val centerX = containerSize.width / 2f
                                                        val centerY = containerSize.height / 2f
                                                        val rawX = (centerX - tapOffset.x) * (targetScale - 1f)
                                                        val rawY = (centerY - tapOffset.y) * (targetScale - 1f)
                                                        val maxX = (containerSize.width * (targetScale - 1f)) / 2f
                                                        val maxY = (containerSize.height * (targetScale - 1f)) / 2f
                                                        val targetOffset =
                                                            Offset(
                                                                x = rawX.coerceIn(-maxX, maxX),
                                                                y = rawY.coerceIn(-maxY, maxY),
                                                            )
                                                        coroutineScope.launch {
                                                            if (reduceMotion) {
                                                                scale.snapTo(targetScale)
                                                                offset.snapTo(targetOffset)
                                                            } else {
                                                                launch { scale.animateTo(targetScale, animationSpec = zoomSpec) }
                                                                launch { offset.animateTo(targetOffset, animationSpec = offsetSpec) }
                                                            }
                                                        }
                                                    }
                                                },
                                            )
                                        }.pointerInput(imagePath) {
                                            detectTransformGestures { _, pan, zoom, _ ->
                                                val newScale = (scale.value * zoom).coerceIn(1f, 5f)
                                                if (newScale <= 1.01f) {
                                                    coroutineScope.launch {
                                                        scale.snapTo(1f)
                                                        offset.snapTo(Offset.Zero)
                                                    }
                                                } else {
                                                    val maxX = (containerSize.width * (newScale - 1f)) / 2f
                                                    val maxY = (containerSize.height * (newScale - 1f)) / 2f
                                                    val nextOffset =
                                                        Offset(
                                                            x = (offset.value.x + pan.x).coerceIn(-maxX, maxX),
                                                            y = (offset.value.y + pan.y).coerceIn(-maxY, maxY),
                                                        )
                                                    coroutineScope.launch {
                                                        scale.snapTo(newScale)
                                                        offset.snapTo(nextOffset)
                                                    }
                                                }
                                            }
                                        },
                            ) {
                                AsyncImage(
                                    model = File(imagePath),
                                    contentDescription = filename,
                                    contentScale = ContentScale.Fit,
                                    onError = {
                                        imageDecodeFailed = true
                                        showOverlayActions = true
                                    },
                                    onSuccess = { imageDecodeFailed = false },
                                    modifier =
                                        Modifier
                                            .fillMaxSize()
                                            .graphicsLayer {
                                                scaleX = scale.value
                                                scaleY = scale.value
                                                translationX = offset.value.x
                                                translationY = offset.value.y
                                            },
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
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md),
                                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                                    ) {
                                        OutlinedButton(
                                            onClick = {
                                                val ok = shareAttachmentFile(context, path, mimeType, filename)
                                                if (!ok) {
                                                    coroutineScope.launch {
                                                        snackbarHostState.showSnackbar(resources.getString(R.string.attach_error_share_failed))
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
                                                val ok = openAttachmentExternally(context, path, mimeType)
                                                if (!ok) {
                                                    coroutineScope.launch {
                                                        snackbarHostState.showSnackbar(resources.getString(R.string.attach_error_no_app))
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
                                                                    val ok = openAttachmentExternally(context, path, effectiveMimeType)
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
                                                        text = filename.ifBlank { stringResource(R.string.attach_default_name) },
                                                        style = MaterialTheme.typography.titleMedium,
                                                        color = MaterialTheme.colorScheme.onSurface,
                                                    )
                                                    val binaryFileLabel = stringResource(R.string.attach_binary_file)
                                                    Text(
                                                        text =
                                                            buildString {
                                                                append(effectiveMimeType.ifBlank { binaryFileLabel })
                                                                if (sizeBytes > 0.0) {
                                                                    append(" · ")
                                                                    append(formatFileSize(sizeBytes))
                                                                }
                                                            },
                                                        style = MaterialTheme.typography.bodySmall,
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
                                            val ok = shareAttachmentFile(context, path, effectiveMimeType, filename)
                                            if (!ok) {
                                                coroutineScope.launch {
                                                    snackbarHostState.showSnackbar(resources.getString(R.string.attach_error_share_failed))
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
                                                    snackbarHostState.showSnackbar(resources.getString(R.string.attach_error_no_app))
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

private val UNSAFE_FILENAME_CHARS_REGEX = Regex("[\\\\/:*?\"<>|]")

private fun saveToDownloads(
    context: Context,
    sourcePath: String,
    filename: String,
    mimeType: String,
): Result<Pair<String, Uri>> =
    runCatching {
        val source = File(sourcePath)
        require(source.exists()) { context.getString(R.string.attach_error_file_not_found) }
        val safeName =
            filename
                .ifBlank { source.name.ifBlank { "attachment" } }
                .replace(UNSAFE_FILENAME_CHARS_REGEX, "_")
        val resolvedMime = mimeType.ifBlank { "application/octet-stream" }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values =
                ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, resolvedMime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
            val uri =
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error(context.getString(R.string.attach_error_create_download))
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    source.inputStream().use { input -> input.copyTo(out) }
                } ?: error(context.getString(R.string.attach_error_open_download_stream))
                val done =
                    ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                resolver.update(uri, done, null, null)
                safeName to uri
            } catch (err: Throwable) {
                resolver.delete(uri, null, null)
                throw err
            }
        } else {
            val dir =
                File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "attachments")
                    .apply { mkdirs() }
            var target = File(dir, safeName)
            if (target.exists()) {
                val dot = safeName.lastIndexOf('.')
                val base = if (dot > 0) safeName.substring(0, dot) else safeName
                val ext = if (dot > 0) safeName.substring(dot) else ""
                var n = 1
                while (target.exists()) {
                    target = File(dir, "$base ($n)$ext")
                    n++
                }
            }
            source.copyTo(target, overwrite = false)
            val uri =
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    target,
                )
            target.name to uri
        }
    }

private const val TAG = "AttachmentPreviewScreen"
