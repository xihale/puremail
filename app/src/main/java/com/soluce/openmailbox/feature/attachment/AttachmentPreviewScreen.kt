package com.soluce.openmailbox.feature.attachment

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import com.soluce.openmailbox.data.MailRepository
import com.soluce.openmailbox.feature.inbox.formatFileSize
import com.soluce.openmailbox.theme.OpenMailboxSpacing
import com.soluce.openmailbox.ui.components.EmptyState
import com.soluce.openmailbox.ui.components.FullScreenExpressiveLoading
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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
    sizeBytes: Double = 0.0,
    emlFilePath: String? = null,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    var savedFilePath by remember(emailId, emlFilePath, attachmentIndex) { mutableStateOf<String?>(null) }
    var imagePreviewPath by remember(emailId, emlFilePath, attachmentIndex) { mutableStateOf<String?>(null) }
    var textPreview by remember(emailId, emlFilePath, attachmentIndex) { mutableStateOf<String?>(null) }
    var isLoading by remember(emailId, emlFilePath, attachmentIndex) { mutableStateOf(true) }
    var errorMessage by remember(emailId, emlFilePath, attachmentIndex) { mutableStateOf<String?>(null) }

    LaunchedEffect(emailId, emlFilePath, attachmentIndex) {
        isLoading = true
        errorMessage = null
        val destDir = File(context.cacheDir, "attachments").apply { mkdirs() }
        runCatching {
            val path = when {
                !emlFilePath.isNullOrBlank() -> mailRepository.saveAttachmentFromFile(
                    path = emlFilePath,
                    index = attachmentIndex,
                    directory = destDir.absolutePath,
                )
                !emailId.isNullOrBlank() -> mailRepository.saveAttachment(
                    emailId = emailId,
                    index = attachmentIndex,
                    directory = destDir.absolutePath,
                )
                else -> error("No emailId or emlFilePath provided")
            }
            val file = File(path)
            val resolvedImage = if (mimeType.startsWith("image/", ignoreCase = true)) {
                mailRepository.readableImage(path) ?: path
            } else {
                null
            }
            val resolvedText = if (mimeType.startsWith("text/", ignoreCase = true) && file.exists()) {
                withContext(Dispatchers.IO) {
                    file.inputStream().bufferedReader().use { reader ->
                        val buf = CharArray(65_536)
                        val count = reader.read(buf)
                        if (count > 0) String(buf, 0, count) else ""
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
            errorMessage = err.message ?: "Failed to download attachment"
            isLoading = false
        }
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                title = {
                    Column {
                        Text(
                            text = filename.ifBlank { "Attachment" },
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
                            contentDescription = "Back",
                        )
                    }
                },
                actions = {
                    savedFilePath?.let { path ->
                        IconButton(
                            onClick = {
                                coroutineScope.launch {
                                    val saved = withContext(Dispatchers.IO) {
                                        saveToDownloads(context, path, filename, mimeType)
                                    }
                                    saved.onSuccess { (displayName, uri) ->
                                        val result = snackbarHostState.showSnackbar(
                                            message = "Saved to Downloads: $displayName",
                                            actionLabel = "Open",
                                            duration = SnackbarDuration.Short,
                                        )
                                        if (result == SnackbarResult.ActionPerformed) {
                                            openUriExternally(context, uri, mimeType)
                                        }
                                    }.onFailure { err ->
                                        snackbarHostState.showSnackbar(
                                            err.message ?: "Failed to save to Downloads",
                                        )
                                    }
                                }
                            },
                        ) {
                            Icon(Icons.Outlined.Download, contentDescription = "Save to Downloads")
                        }
                        IconButton(
                            onClick = {
                                val ok = shareAttachmentFile(context, path, mimeType, filename)
                                if (!ok) {
                                    coroutineScope.launch {
                                        snackbarHostState.showSnackbar("Unable to share attachment")
                                    }
                                }
                            },
                        ) {
                            Icon(Icons.Outlined.Share, contentDescription = "Share attachment")
                        }
                    }
                },
            )
        },
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when {
                isLoading -> {
                    FullScreenExpressiveLoading(message = "Downloading attachment…")
                }

                errorMessage != null || savedFilePath == null -> {
                    EmptyState(
                        icon = Icons.Outlined.ErrorOutline,
                        title = "Couldn't open attachment",
                        subtitle = errorMessage,
                        actionLabel = "Go back",
                        onAction = onBack,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                else -> {
                    val path = savedFilePath!!
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(OpenMailboxSpacing.lg),
                        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.lg),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            when {
                                imagePreviewPath != null -> {
                                    Surface(
                                        shape = MaterialTheme.shapes.large,
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        modifier = Modifier.fillMaxSize(),
                                    ) {
                                        AsyncImage(
                                            model = File(imagePreviewPath!!),
                                            contentDescription = filename,
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(OpenMailboxSpacing.sm),
                                        )
                                    }
                                }

                                textPreview != null -> {
                                    Surface(
                                        shape = MaterialTheme.shapes.large,
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        modifier = Modifier.fillMaxSize(),
                                    ) {
                                        SelectionContainer(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .verticalScroll(rememberScrollState())
                                                .padding(OpenMailboxSpacing.lg),
                                        ) {
                                            Text(
                                                text = textPreview!!,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                    }
                                }

                                else -> {
                                    Surface(
                                        shape = MaterialTheme.shapes.large,
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(
                                            modifier = Modifier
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
                                                text = filename.ifBlank { "Attachment" },
                                                style = MaterialTheme.typography.titleMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            Text(
                                                text = buildString {
                                                    append(mimeType.ifBlank { "Binary file" })
                                                    if (sizeBytes > 0.0) {
                                                        append(" · ")
                                                        append(formatFileSize(sizeBytes))
                                                    }
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val ok = shareAttachmentFile(context, path, mimeType, filename)
                                    if (!ok) {
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar("Unable to share attachment")
                                        }
                                    }
                                },
                                shape = CircleShape,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Share,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.size(8.dp))
                                Text("Share")
                            }
                            Button(
                                onClick = {
                                    val ok = openAttachmentExternally(context, path, mimeType)
                                    if (!ok) {
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar("No app found to open this file")
                                        }
                                    }
                                },
                                shape = CircleShape,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.size(8.dp))
                                Text("Open with…")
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
): Boolean = runCatching {
    val file = File(filePath)
    val uri = FileProvider.getUriForFile(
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
): Boolean = runCatching {
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mimeType.ifBlank { "*/*" })
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (context !is Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
    context.startActivity(Intent.createChooser(intent, "Open attachment"))
    true
}.getOrDefault(false)

private fun shareAttachmentFile(
    context: Context,
    filePath: String,
    mimeType: String,
    filename: String,
): Boolean = runCatching {
    val file = File(filePath)
    val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        file,
    )
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType.ifBlank { "*/*" }
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, filename)
        clipData = ClipData.newRawUri(filename, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (context !is Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
    context.startActivity(Intent.createChooser(intent, "Share attachment"))
    true
}.getOrDefault(false)

private fun saveToDownloads(
    context: Context,
    sourcePath: String,
    filename: String,
    mimeType: String,
): Result<Pair<String, Uri>> = runCatching {
    val source = File(sourcePath)
    require(source.exists()) { "Attachment file not found" }
    val safeName = filename.ifBlank { source.name.ifBlank { "attachment" } }
        .replace(Regex("[\\\\/:*?\"<>|]"), "_")
    val resolvedMime = mimeType.ifBlank { "application/octet-stream" }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, safeName)
            put(MediaStore.Downloads.MIME_TYPE, resolvedMime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Unable to create download entry")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                source.inputStream().use { input -> input.copyTo(out) }
            } ?: error("Unable to open download stream")
            val done = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(uri, done, null, null)
            safeName to uri
        } catch (err: Throwable) {
            resolver.delete(uri, null, null)
            throw err
        }
    } else {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "attachments")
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
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            target,
        )
        target.name to uri
    }
}
