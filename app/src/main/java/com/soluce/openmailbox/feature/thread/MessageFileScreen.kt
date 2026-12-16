package com.soluce.openmailbox.feature.thread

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
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.HideImage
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.soluce.openmailbox.core.Attachment
import com.soluce.openmailbox.core.SavedMessage
import com.soluce.openmailbox.data.MailRepository
import com.soluce.openmailbox.feature.inbox.formatFileSize
import com.soluce.openmailbox.feature.inbox.formatFullDateTime
import com.soluce.openmailbox.feature.inbox.primarySenderEmail
import com.soluce.openmailbox.feature.inbox.primarySenderLabel
import com.soluce.openmailbox.theme.OpenMailboxSpacing
import com.soluce.openmailbox.ui.components.AccountAvatar
import com.soluce.openmailbox.ui.components.EmptyState
import com.soluce.openmailbox.ui.components.FullScreenExpressiveLoading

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
    var message by remember(filePath) { mutableStateOf<SavedMessage?>(null) }
    var isLoading by remember(filePath) { mutableStateOf(true) }
    var error by remember(filePath) { mutableStateOf<String?>(null) }
    var allowRemoteImages by remember(filePath) { mutableStateOf(false) }

    LaunchedEffect(filePath) {
        isLoading = true
        error = null
        runCatching { mailRepository.readMessageFile(filePath) }
            .onSuccess {
                message = it
                isLoading = false
            }
            .onFailure { err ->
                error = err.message ?: "Failed to read .eml file"
                isLoading = false
            }
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = {
                    Text(
                        text = "Message",
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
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
                isLoading -> FullScreenExpressiveLoading(message = "Opening message…")
                message == null -> EmptyState(
                    icon = Icons.Outlined.Description,
                    title = "Cannot open message",
                    subtitle = error,
                    actionLabel = "Go back",
                    onAction = onBack,
                    modifier = Modifier.fillMaxSize(),
                )
                else -> {
                    val saved = message!!
                    val senderName = primarySenderLabel(saved.from)
                    val senderEmail = primarySenderEmail(saved.from)

                    LazyColumn(
                        contentPadding = PaddingValues(OpenMailboxSpacing.lg),
                        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        item(key = "subject", contentType = "subject") {
                            Text(
                                text = saved.subject.ifBlank { "(No subject)" },
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }

                        item(key = "card", contentType = "card") {
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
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
                                                val formattedDate = remember(epoch) {
                                                    formatFullDateTime(epoch.toDouble())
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
                                                modifier = Modifier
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
                                                    text = "Remote images blocked",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                TextButton(onClick = { allowRemoteImages = true }) {
                                                    Text("Load")
                                                }
                                            }
                                        }
                                    }

                                    HtmlBodyWebView(
                                        html = saved.body.html,
                                        plainText = saved.body.text,
                                        allowRemoteImages = allowRemoteImages,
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
