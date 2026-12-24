package top.xihale.puremail.feature.thread

import android.util.Log
import androidx.compose.animation.Crossfade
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.core.SavedMessage
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.feature.inbox.formatFileSize
import top.xihale.puremail.feature.inbox.formatFullDateTime
import top.xihale.puremail.feature.inbox.primarySenderEmail
import top.xihale.puremail.feature.inbox.primarySenderLabel
import top.xihale.puremail.theme.LocalIs24HourClock
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.FullScreenExpressiveLoading
import top.xihale.puremail.ui.components.StationeryPaperCard
import top.xihale.puremail.ui.icons.AttachFile
import top.xihale.puremail.ui.icons.Description
import top.xihale.puremail.ui.icons.HideImage
import top.xihale.puremail.ui.motion.PureMailMotion
import top.xihale.puremail.util.UserFacingErrorMapper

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
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var message by remember(filePath) { mutableStateOf<SavedMessage?>(null) }
    var isLoading by remember(filePath) { mutableStateOf(true) }
    var error by remember(filePath) { mutableStateOf<String?>(null) }
    var allowRemoteImages by remember(filePath) { mutableStateOf(false) }
    var retryCount by remember(filePath) { mutableIntStateOf(0) }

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

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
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
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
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
                        val senderName = primarySenderLabel(saved.from, unknownLabel = unknownSender)
                        val senderEmail = primarySenderEmail(saved.from)

                        LazyColumn(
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
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(OpenMailboxSpacing.lg),
                                        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                                        ) {
                                            AccountAvatar(
                                                name = senderName,
                                                email = senderEmail,
                                                size = 40.dp,
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = senderName,
                                                    style = MaterialTheme.typography.titleMedium,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                )
                                                saved.date?.let { epoch ->
                                                    val is24HourSystem = LocalIs24HourClock.current
                                                    val formattedDate =
                                                        remember(epoch, is24HourSystem) {
                                                            formatFullDateTime(
                                                                epochMillis = epoch.toDouble(),
                                                                is24HourSystem = is24HourSystem,
                                                            )
                                                        }
                                                    Text(
                                                        text = formattedDate,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }

                                        if (saved.body.hasRemoteContent && !allowRemoteImages) {
                                            Surface(
                                                shape = MaterialTheme.shapes.small,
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

                                        HtmlBodyWebView(
                                            html = saved.body.html,
                                            plainText = saved.body.text,
                                            allowRemoteImages = allowRemoteImages,
                                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                        )

                                        if (saved.body.attachments.isNotEmpty()) {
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
                        }
                    }
                }
            }
        }
    }
}

private const val MESSAGE_FILE_TAG = "MessageFileScreen"
