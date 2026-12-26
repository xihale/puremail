package top.xihale.puremail.feature.settings

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SecretStore
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.backup.BackupArchive
import top.xihale.puremail.data.backup.BackupCryptoException
import top.xihale.puremail.data.backup.BackupFileValidationResult
import top.xihale.puremail.data.backup.BackupFileValidator
import top.xihale.puremail.data.backup.BackupImportResult
import top.xihale.puremail.data.backup.BackupManager
import top.xihale.puremail.data.backup.BackupPreview
import top.xihale.puremail.data.backup.ConflictPolicy
import top.xihale.puremail.data.backup.OAuthAccountHint
import top.xihale.puremail.feature.accounts.EmailProvider
import top.xihale.puremail.feature.accounts.launchCustomTab
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryTextField
import top.xihale.puremail.ui.components.stationeryTextFieldColors
import top.xihale.puremail.ui.components.thingsDialogContainerColor
import top.xihale.puremail.ui.icons.Backup
import top.xihale.puremail.ui.icons.OpenInBrowser
import top.xihale.puremail.ui.icons.Visibility
import top.xihale.puremail.ui.icons.VisibilityOff
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.util.asString
import top.xihale.puremail.util.runSuspendCatching
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal class BackupImportStateViewModel : ViewModel() {
    val importResultState: MutableState<BackupImportResult?> = mutableStateOf(null)
}

/**
 * Shared state holder driving encrypted `.ombak` file picking, validation, passphrase decryption,
 * preview/conflict confirmation, and restore execution — reusable on both Onboarding (in-place
 * dialogs without navigating to Settings) and Backup Settings.
 */
@Stable
class BackupImportController internal constructor(
    private val context: Context,
    private val resources: android.content.res.Resources,
    private val scope: CoroutineScope,
    private val mailRepository: MailRepository,
    private val backupManager: BackupManager,
    private val snackbarHostState: SnackbarHostState,
    private val onRestoreCompletedWithAccounts: (() -> Unit)?,
    private val launchOpenDocument: (Array<String>) -> Unit,
    private val importResultState: MutableState<BackupImportResult?> = mutableStateOf(null),
) {
    internal val accounts: StateFlow<List<Account>>
        get() = mailRepository.accounts

    var pendingImportUri by mutableStateOf<Uri?>(null)
        internal set
    var isValidatingFile by mutableStateOf(false)
        internal set
    var showImportPassphraseDialog by mutableStateOf(false)
        internal set
    var importPassphrase by mutableStateOf("")
        internal set
    var showImportPassphrase by mutableStateOf(false)
        internal set
    var importPassphraseError by mutableStateOf<String?>(null)
        internal set
    var isDecrypting by mutableStateOf(false)
        internal set
    var previewState by mutableStateOf<BackupPreview?>(null)
        internal set
    var previewHasExistingAccounts by mutableStateOf(false)
        internal set
    internal var cachedArchive: BackupArchive? = null
    var selectedPolicy by mutableStateOf(ConflictPolicy.MERGE)
        internal set
    var isImporting by mutableStateOf(false)
        internal set
    var importResult: BackupImportResult?
        get() = importResultState.value
        internal set(value) {
            importResultState.value = value
        }

    val isBusy: Boolean
        get() = isValidatingFile || isDecrypting || isImporting

    fun launchPicker() {
        if (isBusy) return
        launchOpenDocument(arrayOf("*/*"))
    }

    internal fun onDocumentSelected(uri: Uri?) {
        if (uri == null) return
        isValidatingFile = true
        scope.launch {
            val validation =
                withContext(Dispatchers.IO) {
                    val displayName = queryBackupDisplayName(context, uri)
                    BackupFileValidator.validate(displayName) {
                        context.contentResolver.openInputStream(uri)
                    }
                }
            isValidatingFile = false
            when (validation) {
                BackupFileValidationResult.Valid -> {
                    pendingImportUri = uri
                    importPassphrase = ""
                    importPassphraseError = null
                    previewState = null
                    cachedArchive = null
                    showImportPassphraseDialog = true
                }

                is BackupFileValidationResult.InvalidExtension -> {
                    pendingImportUri = null
                    showImportPassphraseDialog = false
                    snackbarHostState.showSnackbar(resources.getString(R.string.backup_error_invalid_extension))
                }

                BackupFileValidationResult.InvalidMagicHeader -> {
                    pendingImportUri = null
                    showImportPassphraseDialog = false
                    snackbarHostState.showSnackbar(resources.getString(R.string.backup_error_invalid_magic))
                }

                BackupFileValidationResult.Unreadable -> {
                    pendingImportUri = null
                    showImportPassphraseDialog = false
                    snackbarHostState.showSnackbar(resources.getString(R.string.backup_error_unreadable))
                }
            }
        }
    }

    internal fun dismissPassphraseDialog() {
        if (isDecrypting) return
        showImportPassphraseDialog = false
        importPassphrase = ""
        importPassphraseError = null
        cachedArchive = null
    }

    internal fun decryptPreview() {
        val uri = pendingImportUri ?: return
        val pass = importPassphrase
        isDecrypting = true
        importPassphraseError = null
        scope.launch {
            val outcome =
                withContext(Dispatchers.IO) {
                    runCatching {
                        val input =
                            context.contentResolver.openInputStream(uri)
                                ?: throw BackupStreamOpenException(R.string.backup_error_open_selected)
                        input.use { stream ->
                            backupManager.decryptArchive(stream, pass)
                        }
                    }
                }
            isDecrypting = false
            outcome
                .onSuccess { archive ->
                    cachedArchive = archive
                    importPassphrase = ""
                    showImportPassphraseDialog = false
                    previewHasExistingAccounts = mailRepository.accounts.value.isNotEmpty()
                    previewState = backupManager.buildPreview(archive)
                }.onFailure { err ->
                    cachedArchive = null
                    Log.w(TAG, "Backup decrypt preview failed: ${err.message}", err)
                    importPassphraseError =
                        if (err is BackupStreamOpenException) {
                            resources.getString(err.messageRes)
                        } else {
                            UserFacingErrorMapper
                                .map(
                                    err,
                                    fallbackRes = R.string.backup_error_decrypt_failed,
                                ).resolve(resources)
                        }
                }
        }
    }

    internal fun dismissPreviewDialog() {
        if (isImporting) return
        previewState = null
        previewHasExistingAccounts = false
        importPassphrase = ""
        cachedArchive = null
    }

    internal fun executeImport() {
        val uri = pendingImportUri ?: return
        val pass = importPassphrase
        val archive = cachedArchive
        cachedArchive = null
        isImporting = true
        scope.launch {
            val outcome =
                withContext(Dispatchers.IO) {
                    runCatching {
                        if (archive != null) {
                            backupManager.importBackup(archive, selectedPolicy)
                        } else {
                            val input =
                                context.contentResolver.openInputStream(uri)
                                    ?: throw BackupStreamOpenException(R.string.backup_error_open_file)
                            input.use { stream ->
                                backupManager.importBackup(stream, pass, selectedPolicy)
                            }
                        }
                    }
                }
            isImporting = false
            importPassphrase = ""
            previewState = null
            previewHasExistingAccounts = false
            outcome
                .onSuccess { res ->
                    importResult = res
                    val hasRestoredAccounts = mailRepository.accounts.value.isNotEmpty()
                    if (hasRestoredAccounts && res.oauthHints.isEmpty() && onRestoreCompletedWithAccounts != null) {
                        onRestoreCompletedWithAccounts()
                    } else {
                        snackbarHostState.showSnackbar(resources.getString(R.string.backup_restore_complete))
                    }
                }.onFailure { err ->
                    Log.w(TAG, "Backup restore failed: ${err.message}", err)
                    val message =
                        if (err is BackupStreamOpenException) {
                            resources.getString(err.messageRes)
                        } else {
                            UserFacingErrorMapper
                                .map(
                                    err,
                                    fallbackRes = R.string.backup_restore_failed,
                                ).resolve(resources)
                        }
                    snackbarHostState.showSnackbar(message)
                }
        }
    }

    fun startOAuthSignIn(
        hint: OAuthAccountHint,
        onOpenAddAccount: (EmailProvider) -> Unit,
    ) {
        when (hint.authentication) {
            Authentication.GOOGLE, Authentication.MICROSOFT -> {
                val providerName =
                    if (hint.authentication == Authentication.MICROSOFT) {
                        EmailProvider.MICROSOFT.name
                    } else {
                        EmailProvider.GOOGLE.name
                    }
                scope.launch {
                    runSuspendCatching {
                        mailRepository.beginSignIn(
                            provider = hint.authentication,
                            loginHint = hint.email,
                        )
                    }.onSuccess { request ->
                        top.xihale.puremail.navigation.RouteLaunchState.pendingOAuthProviderName = providerName
                        top.xihale.puremail.navigation.RouteLaunchState.pendingOAuthReturnToCaller = true
                        launchCustomTab(context, request.url)
                    }.onFailure { err ->
                        top.xihale.puremail.navigation.RouteLaunchState.pendingOAuthReturnToCaller = false
                        Log.w(TAG, "Backup OAuth sign-in start failed for ${hint.email}: ${err.message}", err)
                        snackbarHostState.showSnackbar(
                            UserFacingErrorMapper
                                .map(
                                    err,
                                    fallbackRes = R.string.backup_oauth_start_failed,
                                    fallbackArgs = listOf(hint.email),
                                ).resolve(resources),
                        )
                    }
                }
            }

            Authentication.SERVER, Authentication.PASSWORD -> {
                onOpenAddAccount(EmailProvider.CUSTOM)
            }
        }
    }

    fun dismissResult() {
        importResult = null
    }
}

@Composable
fun rememberBackupImportController(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    secretStore: SecretStore,
    snackbarHostState: SnackbarHostState,
    onRestoreCompletedWithAccounts: (() -> Unit)? = null,
): BackupImportController {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val backupManager =
        remember(mailRepository, settingsRepository, secretStore) {
            BackupManager(mailRepository, settingsRepository, secretStore)
        }

    val viewModelStoreOwner = LocalViewModelStoreOwner.current
    val stateViewModel =
        if (viewModelStoreOwner != null) {
            viewModel<BackupImportStateViewModel>(viewModelStoreOwner = viewModelStoreOwner)
        } else {
            null
        }
    val importResultState =
        stateViewModel?.importResultState ?: remember { mutableStateOf<BackupImportResult?>(null) }

    var controllerRef by remember { mutableStateOf<BackupImportController?>(null) }
    val openDocumentLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            controllerRef?.onDocumentSelected(uri)
        }

    val controller =
        remember(
            context,
            resources,
            scope,
            mailRepository,
            backupManager,
            snackbarHostState,
            onRestoreCompletedWithAccounts,
            openDocumentLauncher,
            importResultState,
        ) {
            BackupImportController(
                context = context,
                resources = resources,
                scope = scope,
                mailRepository = mailRepository,
                backupManager = backupManager,
                snackbarHostState = snackbarHostState,
                onRestoreCompletedWithAccounts = onRestoreCompletedWithAccounts,
                launchOpenDocument = { mimes -> openDocumentLauncher.launch(mimes) },
                importResultState = importResultState,
            )
        }
    controllerRef = controller
    return controller
}

@Composable
fun BackupImportDialogs(
    controller: BackupImportController,
    hasExistingAccounts: Boolean,
    showResultInDialog: Boolean = false,
    onOpenAddAccount: (EmailProvider) -> Unit = {},
    onContinueToInbox: (() -> Unit)? = null,
) {
    // --- Passphrase Dialog for Import ---
    if (controller.showImportPassphraseDialog && controller.pendingImportUri != null) {
        AlertDialog(
            onDismissRequest = controller::dismissPassphraseDialog,
            shape = MaterialTheme.shapes.extraLarge,
            containerColor = thingsDialogContainerColor(),
            icon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
            title = {
                Text(
                    text = stringResource(R.string.backup_decrypt_dialog_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                    Text(
                        text = stringResource(R.string.backup_decrypt_dialog_message),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    StationeryTextField(
                        value = controller.importPassphrase,
                        onValueChange = {
                            controller.importPassphrase = it
                            controller.importPassphraseError = null
                        },
                        label = { Text(stringResource(R.string.backup_passphrase_short_label)) },
                        singleLine = true,
                        enabled = !controller.isDecrypting,
                        isError = controller.importPassphraseError != null,
                        supportingText = controller.importPassphraseError?.let { err -> { Text(err) } },
                        shape = StationeryInputShape,
                        colors = stationeryTextFieldColors(),
                        obfuscationMode =
                            if (controller.showImportPassphrase) {
                                TextObfuscationMode.Visible
                            } else {
                                TextObfuscationMode.Hidden
                            },
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    controller.showImportPassphrase = !controller.showImportPassphrase
                                },
                            ) {
                                Icon(
                                    imageVector =
                                        if (controller.showImportPassphrase) {
                                            Icons.Rounded.VisibilityOff
                                        } else {
                                            Icons.Rounded.Visibility
                                        },
                                    contentDescription =
                                        stringResource(
                                            if (controller.showImportPassphrase) {
                                                R.string.backup_hide_passphrase_cd
                                            } else {
                                                R.string.backup_show_passphrase_cd
                                            },
                                        ),
                                )
                            }
                        },
                        keyboardOptions =
                            KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done,
                            ),
                        keyboardActions =
                            KeyboardActions(
                                onDone = {
                                    if (controller.importPassphrase.isNotEmpty() && !controller.isDecrypting) {
                                        controller.decryptPreview()
                                    }
                                },
                            ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    shape = CircleShape,
                    enabled = controller.importPassphrase.isNotEmpty() && !controller.isDecrypting,
                    onClick = controller::decryptPreview,
                ) {
                    if (controller.isDecrypting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Text(stringResource(R.string.backup_decrypt_button))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    shape = CircleShape,
                    enabled = !controller.isDecrypting,
                    onClick = controller::dismissPassphraseDialog,
                ) {
                    Text(stringResource(R.string.settings_cancel))
                }
            },
        )
    }

    // --- Preview & Conflict Policy Dialog ---
    val activePreview = controller.previewState
    if (activePreview != null && controller.pendingImportUri != null) {
        val dateText =
            remember(activePreview.exportedAtEpochMs) {
                Instant
                    .ofEpochMilli(activePreview.exportedAtEpochMs)
                    .atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("MMM d, yyyy · HH:mm", Locale.getDefault()))
            }
        val accountsLine =
            pluralStringResource(
                R.plurals.backup_preview_accounts_line,
                activePreview.accountCount,
                activePreview.accountCount,
            )
        val credentialsLine =
            if (activePreview.includesCredentials) {
                stringResource(R.string.backup_preview_credentials_included)
            } else {
                stringResource(R.string.backup_preview_credentials_excluded)
            }

        AlertDialog(
            onDismissRequest = controller::dismissPreviewDialog,
            shape = MaterialTheme.shapes.extraLarge,
            containerColor = thingsDialogContainerColor(),
            icon = { Icon(Icons.Rounded.Backup, contentDescription = null) },
            title = {
                Text(
                    text = stringResource(R.string.backup_preview_dialog_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    Text(
                        text = stringResource(R.string.backup_preview_exported_at, dateText),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "$accountsLine · $credentialsLine",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (activePreview.oauthAccountCount > 0) {
                        Text(
                            text = stringResource(R.string.backup_preview_oauth_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (controller.previewHasExistingAccounts) {
                        Surface(
                            shape = StationeryInputShape,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(top = OpenMailboxSpacing.xs),
                        ) {
                            Column(
                                modifier = Modifier.padding(OpenMailboxSpacing.md),
                                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                            ) {
                                Text(
                                    text = stringResource(R.string.backup_conflict_handling_title),
                                    style = MaterialTheme.typography.titleSmall,
                                )

                                val policies =
                                    listOf(
                                        Triple(
                                            ConflictPolicy.MERGE,
                                            stringResource(R.string.backup_policy_merge_label),
                                            stringResource(R.string.backup_policy_merge_desc),
                                        ),
                                        Triple(
                                            ConflictPolicy.OVERWRITE,
                                            stringResource(R.string.backup_policy_overwrite_label),
                                            stringResource(R.string.backup_policy_overwrite_desc),
                                        ),
                                    )
                                policies.forEach { (policy, label, description) ->
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .selectable(
                                                    selected = controller.selectedPolicy == policy,
                                                    enabled = !controller.isImporting,
                                                    role = Role.RadioButton,
                                                    onClick = { controller.selectedPolicy = policy },
                                                ).padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        RadioButton(
                                            selected = controller.selectedPolicy == policy,
                                            onClick = null,
                                        )
                                        Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(label, style = MaterialTheme.typography.bodyMedium)
                                            Text(
                                                description,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    shape = CircleShape,
                    enabled = !controller.isImporting,
                    onClick = controller::executeImport,
                ) {
                    if (controller.isImporting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Text(stringResource(R.string.backup_restore_button))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    shape = CircleShape,
                    enabled = !controller.isImporting,
                    onClick = controller::dismissPreviewDialog,
                ) {
                    Text(stringResource(R.string.settings_cancel))
                }
            },
        )
    }

    // --- Optional In-Place Import Summary Dialog (used on Onboarding) ---
    val activeResult = controller.importResult
    if (showResultInDialog && activeResult != null) {
        val liveAccounts by controller.accounts.collectAsStateWithLifecycle()
        val signedInEmails =
            remember(liveAccounts) {
                liveAccounts.mapTo(HashSet()) { it.email.trim().lowercase(Locale.ROOT) }
            }
        val continueAction =
            if (hasExistingAccounts && onContinueToInbox != null) {
                {
                    controller.dismissResult()
                    onContinueToInbox()
                }
            } else {
                null
            }
        AlertDialog(
            onDismissRequest = controller::dismissResult,
            shape = MaterialTheme.shapes.extraLarge,
            containerColor = thingsDialogContainerColor(),
            text = {
                ImportResultSummaryContent(
                    result = activeResult,
                    onSignInOAuth = { hint ->
                        controller.startOAuthSignIn(hint, onOpenAddAccount)
                    },
                    onDismiss = controller::dismissResult,
                    signedInEmails = signedInEmails,
                    showActions = false,
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                if (continueAction != null) {
                    Button(
                        shape = CircleShape,
                        onClick = continueAction,
                    ) {
                        Text(stringResource(R.string.backup_continue_to_inbox))
                    }
                } else {
                    TextButton(
                        shape = CircleShape,
                        onClick = controller::dismissResult,
                    ) {
                        Text(stringResource(R.string.backup_dismiss_button))
                    }
                }
            },
            dismissButton =
                if (continueAction != null) {
                    {
                        TextButton(
                            shape = CircleShape,
                            onClick = controller::dismissResult,
                        ) {
                            Text(stringResource(R.string.backup_dismiss_button))
                        }
                    }
                } else {
                    null
                },
        )
    }
}

@Composable
internal fun ImportResultSummaryContent(
    result: BackupImportResult,
    onSignInOAuth: (OAuthAccountHint) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onContinueToInbox: (() -> Unit)? = null,
    signedInEmails: Set<String> = emptySet(),
    showActions: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(OpenMailboxSpacing.lg),
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
            Text(
                text = stringResource(R.string.backup_result_finished),
                style = MaterialTheme.typography.titleMedium,
            )
        }

        val addedText = stringResource(R.string.backup_result_added, result.importedCount)
        val updatedText =
            if (result.updatedCount > 0) {
                stringResource(R.string.backup_result_updated, result.updatedCount)
            } else {
                ""
            }
        val skippedText = stringResource(R.string.backup_result_skipped, result.skippedCount)
        val settingsRestoredText =
            if (result.settingsRestored) {
                "\n" + stringResource(R.string.backup_result_settings_restored)
            } else {
                ""
            }

        Text(
            text = "$addedText$updatedText$skippedText$settingsRestoredText",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (result.oauthHints.isNotEmpty()) {
            Surface(
                shape = StationeryInputShape,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(OpenMailboxSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    Text(
                        text = stringResource(R.string.backup_result_oauth_header),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    result.oauthHints.forEach { hint ->
                        val isSignedIn = hint.email.trim().lowercase(Locale.ROOT) in signedInEmails
                        val authLabel =
                            when (hint.authentication) {
                                Authentication.GOOGLE -> stringResource(R.string.account_auth_type_google)
                                Authentication.MICROSOFT -> stringResource(R.string.account_auth_type_microsoft)
                                Authentication.PASSWORD -> stringResource(R.string.account_auth_type_password)
                                Authentication.SERVER -> stringResource(R.string.account_auth_type_server)
                            }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(hint.email, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = authLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                            if (isSignedIn) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = stringResource(R.string.backup_signed_in_label),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            } else {
                                FilledTonalButton(
                                    shape = CircleShape,
                                    onClick = { onSignInOAuth(hint) },
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.OpenInBrowser,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
                                    Text(stringResource(R.string.backup_sign_in_button))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (result.errors.isNotEmpty()) {
            Surface(
                shape = StationeryInputShape,
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(OpenMailboxSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                ) {
                    result.errors.forEach { restoreError ->
                        val reason = restoreError.error.toUiText().asString()
                        Text(
                            text =
                                "• " +
                                    stringResource(
                                        R.string.backup_restore_error_item,
                                        restoreError.email,
                                        reason,
                                    ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
        }

        if (showActions) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    shape = CircleShape,
                    onClick = onDismiss,
                ) {
                    Text(stringResource(R.string.backup_dismiss_button))
                }
                if (onContinueToInbox != null) {
                    Button(
                        shape = CircleShape,
                        onClick = onContinueToInbox,
                    ) {
                        Text(stringResource(R.string.backup_continue_to_inbox))
                    }
                }
            }
        }
    }
}

internal fun queryBackupDisplayName(
    context: Context,
    uri: Uri,
): String? =
    runCatching {
        context.contentResolver
            .query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && !cursor.isNull(idx)) cursor.getString(idx) else null
                } else {
                    null
                }
            }
    }.getOrNull()

private const val TAG = "BackupImportFlow"

private class BackupStreamOpenException(
    @androidx.annotation.StringRes val messageRes: Int,
) : Exception()
