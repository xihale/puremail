package top.xihale.puremail.feature.outbox

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import top.xihale.puremail.R
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.OutboxMessage
import top.xihale.puremail.core.OutboxStatus
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.feature.compose.ComposeAttachmentStaging
import top.xihale.puremail.feature.compose.ScheduleSendSheet
import top.xihale.puremail.feature.compose.formatScheduledSendTimestamp
import top.xihale.puremail.feature.inbox.formatThreadTimestamp
import top.xihale.puremail.theme.LocalIs24HourClock
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.ConfirmDialog
import top.xihale.puremail.ui.components.EmptyState
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryPillButton
import top.xihale.puremail.ui.components.horizontalCutoutPadding
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.haptics.rememberPureMailHaptics
import top.xihale.puremail.ui.icons.DeleteOutline
import top.xihale.puremail.ui.icons.ErrorOutline
import top.xihale.puremail.ui.icons.Key
import top.xihale.puremail.ui.icons.Schedule
import top.xihale.puremail.util.UserFacingErrorMapper

private val OutboxCardShape = RoundedCornerShape(16.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OutboxScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    onBack: () -> Unit,
    onOpenCompose: (accountId: String?) -> Unit,
    onEditDraft: (opId: String, draft: Draft) -> Unit,
    modifier: Modifier = Modifier,
    onReconnectAccount: (accountId: String) -> Unit = {},
    viewModel: OutboxViewModel =
        viewModel(
            factory = OutboxViewModel.factory(mailRepository, settingsRepository),
        ),
) {
    val messages by viewModel.outboxMessages.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val busyOpIds by viewModel.busyOpIds.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val resources = LocalResources.current
    val haptics = rememberPureMailHaptics(enabled = settings.hapticsEnabled)
    val snackbarHostState = remember { SnackbarHostState() }
    val is24HourSystem = LocalIs24HourClock.current

    var pendingCancelMessage by remember { mutableStateOf<OutboxMessage?>(null) }
    var reschedulingMessage by remember { mutableStateOf<OutboxMessage?>(null) }

    val accountById = remember(accounts) { accounts.associateBy { it.id } }
    val scheduledMessages =
        remember(messages) {
            messages
                .filter { it.status == OutboxStatus.SCHEDULED }
                .sortedBy { it.scheduledAt ?: Long.MAX_VALUE }
        }
    val otherMessages =
        remember(messages) {
            messages.filter { it.status != OutboxStatus.SCHEDULED }
        }
    val failedCount = remember(messages) { messages.count { it.status == OutboxStatus.FAILED } }
    val defaultAccountId = settings.defaultAccountId ?: accounts.firstOrNull()?.id

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collect { event ->
            snackbarHostState.showSnackbar(
                message = resources.getString(event.messageResId),
                duration = SnackbarDuration.Short,
            )
        }
    }

    reschedulingMessage?.let { target ->
        ScheduleSendSheet(
            timeFormat = settings.timeFormat,
            isReschedule = true,
            initialScheduledAtMillis = target.scheduledAt,
            onSelectScheduledAt = { newEpochMillis ->
                reschedulingMessage = null
                haptics.confirm()
                viewModel.reschedule(target.id, newEpochMillis)
            },
            onDismiss = { reschedulingMessage = null },
        )
    }

    pendingCancelMessage?.let { target ->
        val isScheduled = target.status == OutboxStatus.SCHEDULED
        ConfirmDialog(
            title =
                stringResource(
                    if (isScheduled) R.string.outbox_cancel_scheduled_dialog_title else R.string.outbox_cancel_dialog_title,
                ),
            message =
                stringResource(
                    if (isScheduled) R.string.outbox_cancel_scheduled_dialog_message else R.string.outbox_cancel_dialog_message,
                ),
            confirmLabel =
                stringResource(
                    if (isScheduled) R.string.outbox_cancel_scheduled_dialog_confirm else R.string.outbox_cancel_dialog_confirm,
                ),
            dismissLabel = stringResource(R.string.outbox_cancel_dialog_keep),
            icon = Icons.Rounded.DeleteOutline,
            isDestructive = !isScheduled,
            onConfirm = {
                pendingCancelMessage = null
                haptics.confirm()
                if (isScheduled) {
                    val attachmentDir = ComposeAttachmentStaging.outboxEditDir(context).absolutePath
                    viewModel.cancelScheduledToDraft(target.id, attachmentDir)
                } else {
                    viewModel.cancel(target.id)
                }
            },
            onDismiss = { pendingCancelMessage = null },
        )
    }

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .horizontalCutoutPadding(),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surface,
                    ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.outbox_back),
                        )
                    }
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.outbox_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (messages.isNotEmpty()) {
                            Text(
                                text = messages.size.toString(),
                                style =
                                    MaterialTheme.typography.titleMedium.copy(
                                        fontFeatureSettings = "tnum",
                                    ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    if (failedCount > 0) {
                        TextButton(
                            onClick = {
                                haptics.confirm()
                                viewModel.retryAll()
                            },
                            shape = CircleShape,
                        ) {
                            Text(
                                text = stringResource(R.string.outbox_retry_all),
                                style =
                                    MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    haptics.confirm()
                    onOpenCompose(defaultAccountId)
                },
                shape = CircleShape,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                elevation =
                    FloatingActionButtonDefaults.elevation(
                        defaultElevation = 4.dp,
                        pressedElevation = 6.dp,
                    ),
                modifier = Modifier.size(56.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = stringResource(R.string.inbox_compose),
                    modifier = Modifier.size(26.dp),
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
        ) {
            if (messages.isEmpty()) {
                EmptyState(
                    icon = Icons.AutoMirrored.Outlined.Send,
                    title = stringResource(R.string.outbox_empty_title),
                    subtitle = stringResource(R.string.outbox_empty_subtitle),
                    modifier = Modifier.align(Alignment.Center),
                )
            } else {
                val yesterdayLabel = stringResource(R.string.inbox_yesterday)
                val showAccountEmail = accounts.size > 1
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding =
                        PaddingValues(
                            start = OpenMailboxSpacing.lg,
                            end = OpenMailboxSpacing.lg,
                            top = OpenMailboxSpacing.sm,
                            bottom = 96.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (scheduledMessages.isNotEmpty()) {
                        item(key = "section_scheduled") {
                            OutboxSectionHeader(
                                title = stringResource(R.string.outbox_section_scheduled),
                                count = scheduledMessages.size,
                            )
                        }
                        items(
                            items = scheduledMessages,
                            key = { it.id },
                        ) { message ->
                            val isBusy = message.id in busyOpIds
                            val formattedTime =
                                remember(
                                    message.scheduledAt,
                                    message.createdAt,
                                    settings.timeFormat,
                                    is24HourSystem,
                                ) {
                                    formatScheduledSendTimestamp(
                                        epochMillis = message.scheduledAt ?: message.createdAt,
                                        timeFormat = settings.timeFormat,
                                        is24HourSystem = is24HourSystem,
                                    )
                                }
                            OutboxMessageCard(
                                message = message,
                                accountEmail = if (showAccountEmail) accountById[message.accountId]?.email else null,
                                formattedTime = formattedTime,
                                isBusy = isBusy,
                                onReschedule = {
                                    haptics.segmentTick()
                                    reschedulingMessage = message
                                },
                                onRetry = {
                                    haptics.confirm()
                                    viewModel.retry(message.id)
                                },
                                onReconnect = {
                                    haptics.confirm()
                                    onReconnectAccount(message.accountId)
                                },
                                onEdit = {
                                    haptics.segmentTick()
                                    val attachmentDir = ComposeAttachmentStaging.outboxEditDir(context).absolutePath
                                    viewModel.edit(
                                        opId = message.id,
                                        attachmentDir = attachmentDir,
                                        onDraftLoaded = onEditDraft,
                                    )
                                },
                                onCancel = {
                                    pendingCancelMessage = message
                                },
                            )
                        }
                    }

                    if (otherMessages.isNotEmpty()) {
                        if (scheduledMessages.isNotEmpty()) {
                            item(key = "section_queued_failed") {
                                OutboxSectionHeader(
                                    title = stringResource(R.string.outbox_section_queued_and_failed),
                                    count = otherMessages.size,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                        }
                        items(
                            items = otherMessages,
                            key = { it.id },
                        ) { message ->
                            val isBusy = message.id in busyOpIds
                            val formattedTime =
                                remember(
                                    message.createdAt,
                                    settings.timeFormat,
                                    is24HourSystem,
                                    yesterdayLabel,
                                ) {
                                    formatThreadTimestamp(
                                        epochMillis = message.createdAt.toDouble(),
                                        timeFormat = settings.timeFormat,
                                        is24HourSystem = is24HourSystem,
                                        yesterdayLabel = yesterdayLabel,
                                    )
                                }
                            OutboxMessageCard(
                                message = message,
                                accountEmail = if (showAccountEmail) accountById[message.accountId]?.email else null,
                                formattedTime = formattedTime,
                                isBusy = isBusy,
                                onReschedule = {},
                                onRetry = {
                                    haptics.confirm()
                                    viewModel.retry(message.id)
                                },
                                onReconnect = {
                                    haptics.confirm()
                                    onReconnectAccount(message.accountId)
                                },
                                onEdit = {
                                    haptics.segmentTick()
                                    val attachmentDir = ComposeAttachmentStaging.outboxEditDir(context).absolutePath
                                    viewModel.edit(
                                        opId = message.id,
                                        attachmentDir = attachmentDir,
                                        onDraftLoaded = onEditDraft,
                                    )
                                },
                                onCancel = {
                                    pendingCancelMessage = message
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
internal fun OutboxSectionHeader(
    title: String,
    count: Int,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { heading() }
                .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style =
                MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = count.toString(),
            style =
                MaterialTheme.typography.labelMedium.copy(
                    fontFeatureSettings = "tnum",
                ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OutboxMessageCard(
    message: OutboxMessage,
    accountEmail: String?,
    formattedTime: String,
    isBusy: Boolean,
    onReschedule: () -> Unit,
    onRetry: () -> Unit,
    onEdit: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    onReconnect: () -> Unit = {},
) {
    val isScheduled = message.status == OutboxStatus.SCHEDULED
    val isFailed = message.status == OutboxStatus.FAILED
    val isSending = message.status == OutboxStatus.SENDING
    val actionsEnabled = !isBusy && !message.inFlight
    val recipientsText =
        remember(message.recipients) {
            message.recipients.joinToString(", ")
        }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = OutboxCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    when (message.status) {
                        OutboxStatus.SCHEDULED -> {
                            Icon(
                                imageVector = Icons.Outlined.Schedule,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = stringResource(R.string.outbox_status_scheduled),
                                style =
                                    MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        OutboxStatus.FAILED -> {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = stringResource(R.string.outbox_status_failed),
                                style =
                                    MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }

                        OutboxStatus.SENDING -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = stringResource(R.string.outbox_status_sending),
                                style =
                                    MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.Medium,
                                    ),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        OutboxStatus.QUEUED -> {
                            Icon(
                                imageVector = Icons.Outlined.Schedule,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = stringResource(R.string.outbox_status_queued),
                                style =
                                    MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.Medium,
                                    ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                Text(
                    text = formattedTime,
                    style =
                        MaterialTheme.typography.labelMedium.copy(
                            fontFeatureSettings = "tnum",
                        ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text =
                        stringResource(
                            R.string.outbox_to_prefix,
                            recipientsText.ifBlank { stringResource(R.string.outbox_unknown_recipient) },
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = message.subject.ifBlank { stringResource(R.string.outbox_no_subject) },
                    style =
                        MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!accountEmail.isNullOrBlank()) {
                    Text(
                        text = accountEmail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            val mappedError =
                if (isFailed) {
                    remember(message.lastError) {
                        UserFacingErrorMapper.mapOutboxError(message.lastError)
                    }
                } else {
                    null
                }
            val isAuthFailure = mappedError?.messageRes == R.string.error_auth

            if (mappedError != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = StationeryIconBadgeShape,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(mappedError.messageRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
            ) {
                if (isScheduled) {
                    StationeryPillButton(
                        onClick = onReschedule,
                        enabled = actionsEnabled,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Schedule,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.outbox_action_reschedule),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                if (isFailed) {
                    if (isAuthFailure) {
                        StationeryPillButton(
                            onClick = onReconnect,
                            enabled = actionsEnabled,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Key,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.outbox_action_reconnect),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    } else {
                        StationeryPillButton(
                            onClick = onRetry,
                            enabled = actionsEnabled,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.outbox_action_retry),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }

                StationeryPillButton(
                    onClick = onEdit,
                    enabled = actionsEnabled && !isSending,
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.outbox_action_edit),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                StationeryPillButton(
                    onClick = onCancel,
                    enabled = actionsEnabled && !isSending,
                    containerColor = Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.error,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.outbox_action_cancel),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}
