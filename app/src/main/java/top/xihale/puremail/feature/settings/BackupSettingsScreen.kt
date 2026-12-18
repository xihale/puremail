package top.xihale.puremail.feature.settings

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import top.xihale.puremail.R
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SecretStore
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.backup.BackupCryptoException
import top.xihale.puremail.data.backup.BackupFileValidationResult
import top.xihale.puremail.data.backup.BackupFileValidator
import top.xihale.puremail.data.backup.BackupImportResult
import top.xihale.puremail.data.backup.BackupManager
import top.xihale.puremail.data.backup.BackupPreview
import top.xihale.puremail.data.backup.ConflictPolicy
import top.xihale.puremail.util.runSuspendCatching
import top.xihale.puremail.data.backup.OAuthAccountHint
import top.xihale.puremail.feature.accounts.EmailProvider
import top.xihale.puremail.feature.accounts.launchCustomTab
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.EditorialHairline
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.stationeryTextFieldColors
import top.xihale.puremail.ui.components.thingsDialogContainerColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Backup & Restore settings screen supporting encrypted `.ombak` export and import via Android SAF.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupSettingsScreen(
    mailRepository: MailRepository,
    settingsRepository: SettingsRepository,
    secretStore: SecretStore,
    onNavigateBack: () -> Unit,
    onOpenAddAccount: (EmailProvider) -> Unit = {},
    fromOnboarding: Boolean = false,
    onRestoreCompletedWithAccounts: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val accounts by mailRepository.accounts.collectAsStateWithLifecycle()
    val backupManager = remember(mailRepository, settingsRepository, secretStore) {
        BackupManager(mailRepository, settingsRepository, secretStore)
    }

    // Export state
    var includeCredentials by rememberSaveable { mutableStateOf(true) }
    var exportPassphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var showExportPassphrase by remember { mutableStateOf(false) }
    var isExporting by remember { mutableStateOf(false) }

    // Import state
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var isValidatingFile by remember { mutableStateOf(false) }
    var showImportPassphraseDialog by remember { mutableStateOf(false) }
    var importPassphrase by remember { mutableStateOf("") }
    var showImportPassphrase by remember { mutableStateOf(false) }
    var importPassphraseError by remember { mutableStateOf<String?>(null) }
    var isDecrypting by remember { mutableStateOf(false) }

    var previewState by remember { mutableStateOf<BackupPreview?>(null) }
    var selectedPolicy by remember { mutableStateOf(ConflictPolicy.MERGE) }
    var isImporting by remember { mutableStateOf(false) }
    var importResult by remember { mutableStateOf<BackupImportResult?>(null) }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(BackupFileValidator.BACKUP_MIME_TYPE),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val passphraseSnapshot = exportPassphrase
        isExporting = true
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        backupManager.exportBackup(out, passphraseSnapshot, includeCredentials)
                    } ?: error(resources.getString(R.string.backup_error_open_dest))
                }
            }
            isExporting = false
            outcome.onSuccess {
                exportPassphrase = ""
                confirmPassphrase = ""
                snackbarHostState.showSnackbar(resources.getString(R.string.backup_export_success))
            }.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: resources.getString(R.string.backup_export_failed))
            }
        }
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        isValidatingFile = true
        scope.launch {
            val validation = withContext(Dispatchers.IO) {
                val displayName = queryDisplayName(context, uri)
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

    var autoLaunchedImport by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(fromOnboarding) {
        if (fromOnboarding && !autoLaunchedImport) {
            autoLaunchedImport = true
            openDocumentLauncher.launch(arrayOf(BackupFileValidator.BACKUP_MIME_TYPE))
        }
    }

    val passphrasesMatch = exportPassphrase.isNotEmpty() && exportPassphrase == confirmPassphrase
    val canExport = passphrasesMatch && !isExporting && !isImporting

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = {
                    Text(
                        text = if (fromOnboarding) {
                            stringResource(R.string.backup_import_title)
                        } else {
                            stringResource(R.string.settings_backup_title)
                        },
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.5).sp,
                        ),
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (fromOnboarding && accounts.isNotEmpty() && onRestoreCompletedWithAccounts != null) {
                                onRestoreCompletedWithAccounts()
                            } else {
                                onNavigateBack()
                            }
                        },
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState()),
        ) {
            // --- Export Card (hidden during initial Onboarding restore when no accounts exist) ---
            if (!fromOnboarding || accounts.isNotEmpty()) {
                SectionHeader(stringResource(R.string.backup_section_export))
                SectionCard(
                    itemCount = 2,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) { index ->
                when (index) {
                    0 -> SectionItem(
                        title = stringResource(R.string.backup_include_passwords_title),
                        subtitle = stringResource(R.string.backup_include_passwords_subtitle),
                        icon = Icons.Rounded.Key,
                        trailing = {
                            Switch(
                                checked = includeCredentials,
                                onCheckedChange = { includeCredentials = it },
                                enabled = !isExporting,
                            )
                        },
                    )
                    else -> Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(OpenMailboxSpacing.lg),
                        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                    ) {
                        Surface(
                            shape = StationeryInputShape,
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(OpenMailboxSpacing.md),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                                Text(
                                    text = stringResource(R.string.backup_passphrase_warning),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                            }
                        }

                        OutlinedTextField(
                            value = exportPassphrase,
                            onValueChange = { exportPassphrase = it },
                            label = { Text(stringResource(R.string.backup_passphrase_label)) },
                            singleLine = true,
                            enabled = !isExporting,
                            shape = StationeryInputShape,
                            colors = stationeryTextFieldColors(),
                            visualTransformation = if (showExportPassphrase) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Next,
                            ),
                            trailingIcon = {
                                IconButton(onClick = { showExportPassphrase = !showExportPassphrase }) {
                                    Icon(
                                        imageVector = if (showExportPassphrase) {
                                            Icons.Rounded.VisibilityOff
                                        } else {
                                            Icons.Rounded.Visibility
                                        },
                                        contentDescription = stringResource(
                                            if (showExportPassphrase) {
                                                R.string.backup_hide_passphrase_cd
                                            } else {
                                                R.string.backup_show_passphrase_cd
                                            },
                                        ),
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )

                        OutlinedTextField(
                            value = confirmPassphrase,
                            onValueChange = { confirmPassphrase = it },
                            label = { Text(stringResource(R.string.backup_confirm_passphrase_label)) },
                            singleLine = true,
                            enabled = !isExporting,
                            shape = StationeryInputShape,
                            colors = stationeryTextFieldColors(),
                            isError = confirmPassphrase.isNotEmpty() && exportPassphrase != confirmPassphrase,
                            supportingText = if (confirmPassphrase.isNotEmpty() && exportPassphrase != confirmPassphrase) {
                                { Text(stringResource(R.string.backup_passphrase_mismatch)) }
                            } else {
                                {
                                    Text(
                                        stringResource(R.string.backup_export_summary, accounts.size),
                                    )
                                }
                            },
                            visualTransformation = if (showExportPassphrase) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Button(
                            onClick = {
                                val dateTag = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
                                createDocumentLauncher.launch("puremail-backup-$dateTag.ombak")
                            },
                            enabled = canExport,
                            shape = CircleShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                        ) {
                            if (isExporting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                                Text(stringResource(R.string.backup_encrypting))
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.FileUpload,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                                Text(stringResource(R.string.backup_export_button))
                            }
                        }
                    }
                }
            }
            }

            // --- Import Card ---
            SectionHeader(stringResource(R.string.backup_section_restore))
            SectionCard(
                itemCount = 1,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                SectionItem(
                    title = stringResource(R.string.backup_import_item_title),
                    subtitle = stringResource(R.string.backup_import_item_subtitle),
                    icon = Icons.Rounded.FileDownload,
                    onClick = if (!isExporting && !isImporting && !isValidatingFile) {
                        { openDocumentLauncher.launch(arrayOf(BackupFileValidator.BACKUP_MIME_TYPE)) }
                    } else {
                        null
                    },
                )
            }

            // --- Last Import Result Summary (persisted on screen for easy OAuth 1-tap sign-in) ---
            importResult?.let { result ->
                SectionHeader(stringResource(R.string.backup_section_summary))
                SectionCard(
                itemCount = 1,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                    ImportResultSummaryContent(
                        result = result,
                        onSignInOAuth = { hint ->
                            when (hint.authentication) {
                                Authentication.GOOGLE, Authentication.MICROSOFT -> {
                                    scope.launch {
                                        runSuspendCatching {
                                            mailRepository.beginSignIn(
                                                provider = hint.authentication,
                                                loginHint = hint.email,
                                            )
                                        }.onSuccess { request ->
                                            launchCustomTab(context, request.url)
                                        }.onFailure { err ->
                                            snackbarHostState.showSnackbar(
                                                err.message ?: resources.getString(
                                                    R.string.backup_oauth_start_failed,
                                                    hint.email,
                                                ),
                                            )
                                        }
                                    }
                                }
                                Authentication.SERVER -> onOpenAddAccount(EmailProvider.CUSTOM)
                                Authentication.PASSWORD -> onOpenAddAccount(EmailProvider.CUSTOM)
                            }
                        },
                        onDismiss = { importResult = null },
                        onContinueToInbox = if (accounts.isNotEmpty() && onRestoreCompletedWithAccounts != null) {
                            onRestoreCompletedWithAccounts
                        } else {
                            null
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }

    // --- Passphrase Dialog for Import ---
    if (showImportPassphraseDialog && pendingImportUri != null) {
        AlertDialog(
            onDismissRequest = {
                if (!isDecrypting) {
                    showImportPassphraseDialog = false
                    importPassphrase = ""
                    importPassphraseError = null
                }
            },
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
                    OutlinedTextField(
                        value = importPassphrase,
                        onValueChange = {
                            importPassphrase = it
                            importPassphraseError = null
                        },
                        label = { Text(stringResource(R.string.backup_passphrase_short_label)) },
                        singleLine = true,
                        enabled = !isDecrypting,
                        isError = importPassphraseError != null,
                        supportingText = importPassphraseError?.let { err -> { Text(err) } },
                        shape = StationeryInputShape,
                        colors = stationeryTextFieldColors(),
                        visualTransformation = if (showImportPassphrase) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { showImportPassphrase = !showImportPassphrase }) {
                                Icon(
                                    imageVector = if (showImportPassphrase) {
                                        Icons.Rounded.VisibilityOff
                                    } else {
                                        Icons.Rounded.Visibility
                                    },
                                    contentDescription = stringResource(
                                        if (showImportPassphrase) {
                                            R.string.backup_hide_passphrase_cd
                                        } else {
                                            R.string.backup_show_passphrase_cd
                                        },
                                    ),
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = importPassphrase.isNotEmpty() && !isDecrypting,
                    onClick = {
                        val uri = pendingImportUri ?: return@TextButton
                        val pass = importPassphrase
                        isDecrypting = true
                        importPassphraseError = null
                        scope.launch {
                            val outcome = withContext(Dispatchers.IO) {
                                runCatching {
                                    context.contentResolver.openInputStream(uri)?.use { input ->
                                        backupManager.previewBackup(input, pass)
                                    } ?: error(resources.getString(R.string.backup_error_open_selected))
                                }
                            }
                            isDecrypting = false
                            outcome.onSuccess { preview ->
                                showImportPassphraseDialog = false
                                previewState = preview
                            }.onFailure { err ->
                                importPassphraseError = when (err) {
                                    is BackupCryptoException.InvalidPassphrase -> resources.getString(R.string.backup_error_invalid_passphrase)
                                    is BackupCryptoException.CorruptFile -> err.message
                                    else -> err.message ?: resources.getString(R.string.backup_error_decrypt_failed)
                                }
                            }
                        }
                    },
                ) {
                    if (isDecrypting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text(stringResource(R.string.backup_decrypt_button))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isDecrypting,
                    onClick = {
                        showImportPassphraseDialog = false
                        importPassphrase = ""
                        importPassphraseError = null
                    },
                ) {
                    Text(stringResource(R.string.settings_cancel))
                }
            },
        )
    }

    // --- Preview & Conflict Policy Dialog ---
    val activePreview = previewState
    if (activePreview != null && pendingImportUri != null) {
        val dateText = remember(activePreview.exportedAtEpochMs) {
            SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault())
                .format(Date(activePreview.exportedAtEpochMs))
        }
        val accountsLine = stringResource(
            R.string.backup_preview_accounts_line,
            activePreview.accountCount,
            activePreview.passwordAccountCount,
            activePreview.oauthAccountCount,
        )
        val credentialsLine = if (activePreview.includesCredentials) {
            stringResource(R.string.backup_preview_credentials_included)
        } else {
            stringResource(R.string.backup_preview_credentials_excluded)
        }
        val settingsLine = stringResource(R.string.backup_preview_settings_included)

        AlertDialog(
            onDismissRequest = {
                if (!isImporting) {
                    previewState = null
                    importPassphrase = ""
                }
            },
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
                        text = stringResource(R.string.backup_preview_exported_at, dateText, activePreview.schemaVersion),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "$accountsLine\n$credentialsLine\n$settingsLine",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (activePreview.oauthAccountCount > 0) {
                        Text(
                            text = stringResource(R.string.backup_preview_oauth_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }

                    EditorialHairline(
                        modifier = Modifier.padding(vertical = OpenMailboxSpacing.xs),
                        subtle = true,
                    )

                    Text(
                        text = stringResource(R.string.backup_conflict_handling_title),
                        style = MaterialTheme.typography.titleSmall,
                    )

                    val policies = listOf(
                        Triple(
                            ConflictPolicy.MERGE,
                            stringResource(R.string.backup_policy_merge_label),
                            stringResource(R.string.backup_policy_merge_desc),
                        ),
                        Triple(
                            ConflictPolicy.SKIP,
                            stringResource(R.string.backup_policy_skip_label),
                            stringResource(R.string.backup_policy_skip_desc),
                        ),
                        Triple(
                            ConflictPolicy.OVERWRITE,
                            stringResource(R.string.backup_policy_overwrite_label),
                            stringResource(R.string.backup_policy_overwrite_desc),
                        ),
                    )
                    policies.forEach { (policy, label, description) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isImporting) { selectedPolicy = policy }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selectedPolicy == policy,
                                onClick = { if (!isImporting) selectedPolicy = policy },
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
            },
            confirmButton = {
                TextButton(
                    enabled = !isImporting,
                    onClick = {
                        val uri = pendingImportUri ?: return@TextButton
                        val pass = importPassphrase
                        isImporting = true
                        scope.launch {
                            val outcome = withContext(Dispatchers.IO) {
                                runCatching {
                                    context.contentResolver.openInputStream(uri)?.use { input ->
                                        backupManager.importBackup(input, pass, selectedPolicy)
                                    } ?: error(resources.getString(R.string.backup_error_open_file))
                                }
                            }
                            isImporting = false
                            importPassphrase = ""
                            previewState = null
                            outcome.onSuccess { res ->
                                importResult = res
                                val hasRestoredAccounts = mailRepository.accounts.value.isNotEmpty()
                                if (hasRestoredAccounts && res.oauthHints.isEmpty() && onRestoreCompletedWithAccounts != null) {
                                    onRestoreCompletedWithAccounts()
                                } else {
                                    snackbarHostState.showSnackbar(resources.getString(R.string.backup_restore_complete))
                                }
                            }.onFailure { err ->
                                snackbarHostState.showSnackbar(err.message ?: resources.getString(R.string.backup_restore_failed))
                            }
                        }
                    },
                ) {
                    if (isImporting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text(stringResource(R.string.backup_restore_button))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isImporting,
                    onClick = {
                        previewState = null
                        importPassphrase = ""
                    },
                ) {
                    Text(stringResource(R.string.settings_cancel))
                }
            },
        )
    }
}

@Composable
private fun ImportResultSummaryContent(
    result: BackupImportResult,
    onSignInOAuth: (OAuthAccountHint) -> Unit,
    onDismiss: () -> Unit,
    onContinueToInbox: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(OpenMailboxSpacing.lg),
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
        val updatedText = if (result.updatedCount > 0) {
            stringResource(R.string.backup_result_updated, result.updatedCount)
        } else {
            ""
        }
        val skippedText = stringResource(R.string.backup_result_skipped, result.skippedCount)
        val settingsRestoredText = if (result.settingsRestored) {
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
            EditorialHairline(subtle = true)
            Text(
                text = stringResource(R.string.backup_result_oauth_header),
                style = MaterialTheme.typography.titleSmall,
            )
            result.oauthHints.forEach { hint ->
                val authLabel = when (hint.authentication) {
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
                    FilledTonalButton(onClick = { onSignInOAuth(hint) }) {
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

        if (result.errors.isNotEmpty()) {
            EditorialHairline(subtle = true)
            result.errors.forEach { error ->
                Text(
                    text = "• $error",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.backup_dismiss_button))
            }
            if (onContinueToInbox != null) {
                Button(onClick = onContinueToInbox) {
                    Text(stringResource(R.string.backup_continue_to_inbox))
                }
            }
        }
    }
}

private fun queryDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(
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
}
