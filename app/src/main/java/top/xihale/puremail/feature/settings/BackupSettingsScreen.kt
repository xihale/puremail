package top.xihale.puremail.feature.settings

import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.xihale.puremail.R
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SecretStore
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.backup.BackupFileValidator
import top.xihale.puremail.data.backup.BackupManager
import top.xihale.puremail.feature.accounts.EmailProvider
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.SectionCard
import top.xihale.puremail.ui.components.SectionHeader
import top.xihale.puremail.ui.components.SectionItem
import top.xihale.puremail.ui.components.SectionSwitchItem
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryTextField
import top.xihale.puremail.ui.components.stationeryTextFieldColors
import top.xihale.puremail.ui.icons.FileDownload
import top.xihale.puremail.ui.icons.FileUpload
import top.xihale.puremail.ui.icons.Key
import top.xihale.puremail.ui.icons.Visibility
import top.xihale.puremail.ui.icons.VisibilityOff
import top.xihale.puremail.ui.icons.WarningAmber
import top.xihale.puremail.util.UserFacingErrorMapper
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val BACKUP_FILENAME_DATE_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyyMMdd", Locale.US)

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
    modifier: Modifier = Modifier,
    onOpenAddAccount: (EmailProvider) -> Unit = {},
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val accounts by mailRepository.accounts.collectAsStateWithLifecycle()
    val settings by settingsRepository.settings.collectAsStateWithLifecycle()
    val diagnosticLogStore =
        remember(context) {
            (context.applicationContext as? top.xihale.puremail.PureMailApp)?.container?.diagnosticLogStore
        }
    val backupManager =
        remember(mailRepository, settingsRepository, secretStore, diagnosticLogStore) {
            BackupManager(
                mailRepository = mailRepository,
                settingsRepository = settingsRepository,
                secretStore = secretStore,
                diagnosticLogStore = diagnosticLogStore,
            )
        }

    // Export state
    var includeCredentials by rememberSaveable { mutableStateOf(true) }
    var exportPassphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var showExportPassphrase by remember { mutableStateOf(false) }
    var isExporting by remember { mutableStateOf(false) }

    // Shared import flow
    val importController =
        rememberBackupImportController(
            mailRepository = mailRepository,
            settingsRepository = settingsRepository,
            secretStore = secretStore,
            snackbarHostState = snackbarHostState,
        )

    val createDocumentLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument(BackupFileValidator.BACKUP_MIME_TYPE),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val passphraseSnapshot = exportPassphrase
            isExporting = true
            scope.launch {
                val outcome =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val out =
                                context.contentResolver.openOutputStream(uri)
                                    ?: throw BackupExportOpenException()
                            out.use { stream ->
                                backupManager.exportBackup(stream, passphraseSnapshot, includeCredentials)
                            }
                        }
                    }
                isExporting = false
                outcome
                    .onSuccess {
                        exportPassphrase = ""
                        confirmPassphrase = ""
                        snackbarHostState.showSnackbar(resources.getString(R.string.backup_export_success))
                    }.onFailure { err ->
                        Log.w(BACKUP_SETTINGS_TAG, "Backup export failed: ${err.message}", err)
                        val message =
                            if (err is BackupExportOpenException) {
                                resources.getString(R.string.backup_error_open_dest)
                            } else {
                                UserFacingErrorMapper
                                    .map(
                                        err,
                                        fallbackRes = R.string.backup_export_failed,
                                    ).resolve(resources)
                            }
                        snackbarHostState.showSnackbar(message)
                    }
            }
        }

    val passphrasesMatch = exportPassphrase.isNotEmpty() && exportPassphrase == confirmPassphrase
    val canExport = passphrasesMatch && !isExporting && !importController.isImporting
    val signedInEmails =
        remember(accounts) {
            accounts.mapTo(HashSet()) { it.email.trim().lowercase(Locale.ROOT) }
        }
    val launchExport = {
        val dateTag = LocalDate.now().format(BACKUP_FILENAME_DATE_FORMATTER)
        createDocumentLauncher.launch("puremail-backup-$dateTag.ombak")
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = {
                    Text(
                        text = stringResource(R.string.settings_backup_title),
                        style =
                            MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = (-0.5).sp,
                            ),
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back),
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
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
                    .verticalScroll(rememberScrollState()),
        ) {
            // --- Export Card ---
            SectionHeader(stringResource(R.string.backup_section_export))
            SectionCard(
                itemCount = 2,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) { index ->
                when (index) {
                    0 -> {
                        SectionSwitchItem(
                            title = stringResource(R.string.backup_include_passwords_title),
                            subtitle = stringResource(R.string.backup_include_passwords_subtitle),
                            icon = Icons.Rounded.Key,
                            checked = includeCredentials,
                            onCheckedChange = { includeCredentials = it },
                            enabled = !isExporting,
                        )
                    }

                    else -> {
                        Column(
                            modifier =
                                Modifier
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

                            StationeryTextField(
                                value = exportPassphrase,
                                onValueChange = { exportPassphrase = it },
                                label = { Text(stringResource(R.string.backup_passphrase_label)) },
                                singleLine = true,
                                enabled = !isExporting,
                                shape = StationeryInputShape,
                                colors = stationeryTextFieldColors(),
                                obfuscationMode =
                                    if (showExportPassphrase) {
                                        TextObfuscationMode.Visible
                                    } else {
                                        TextObfuscationMode.Hidden
                                    },
                                keyboardOptions =
                                    KeyboardOptions(
                                        keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Next,
                                    ),
                                trailingIcon = {
                                    IconButton(onClick = { showExportPassphrase = !showExportPassphrase }) {
                                        Icon(
                                            imageVector =
                                                if (showExportPassphrase) {
                                                    Icons.Rounded.VisibilityOff
                                                } else {
                                                    Icons.Rounded.Visibility
                                                },
                                            contentDescription =
                                                stringResource(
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

                            StationeryTextField(
                                value = confirmPassphrase,
                                onValueChange = { confirmPassphrase = it },
                                label = { Text(stringResource(R.string.backup_confirm_passphrase_label)) },
                                singleLine = true,
                                enabled = !isExporting,
                                shape = StationeryInputShape,
                                colors = stationeryTextFieldColors(),
                                isError = confirmPassphrase.isNotEmpty() && exportPassphrase != confirmPassphrase,
                                supportingText =
                                    if (confirmPassphrase.isNotEmpty() && exportPassphrase != confirmPassphrase) {
                                        { Text(stringResource(R.string.backup_passphrase_mismatch)) }
                                    } else {
                                        {
                                            Text(
                                                pluralStringResource(R.plurals.backup_export_summary, accounts.size, accounts.size),
                                            )
                                        }
                                    },
                                obfuscationMode =
                                    if (showExportPassphrase) {
                                        TextObfuscationMode.Visible
                                    } else {
                                        TextObfuscationMode.Hidden
                                    },
                                keyboardOptions =
                                    KeyboardOptions(
                                        keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Done,
                                    ),
                                keyboardActions =
                                    KeyboardActions(
                                        onDone = {
                                            if (canExport) {
                                                launchExport()
                                            }
                                        },
                                    ),
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Button(
                                onClick = launchExport,
                                enabled = canExport,
                                shape = CircleShape,
                                modifier =
                                    Modifier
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
                    onClick =
                        if (!isExporting && !importController.isBusy) {
                            { importController.launchPicker() }
                        } else {
                            null
                        },
                )
            }

            // --- Last Import Result Summary (persisted on screen for easy OAuth 1-tap sign-in) ---
            importController.importResult?.let { result ->
                SectionHeader(stringResource(R.string.backup_section_summary))
                SectionCard(
                    itemCount = 1,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    ImportResultSummaryContent(
                        result = result,
                        onSignInOAuth = { hint ->
                            importController.startOAuthSignIn(hint, onOpenAddAccount)
                        },
                        onDismiss = importController::dismissResult,
                        signedInEmails = signedInEmails,
                    )
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xxl))
        }
    }

    BackupImportDialogs(
        controller = importController,
        hasExistingAccounts = accounts.isNotEmpty(),
        showResultInDialog = false,
        timeFormat = settings.timeFormat,
        onOpenAddAccount = onOpenAddAccount,
    )
}

private const val BACKUP_SETTINGS_TAG = "BackupSettingsScreen"

private class BackupExportOpenException : Exception()
