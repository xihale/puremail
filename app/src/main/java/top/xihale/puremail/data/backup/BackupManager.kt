package top.xihale.puremail.data.backup

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.data.AccountIdentity
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SecretStore
import top.xihale.puremail.data.SettingsRepository
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.data.diagnostics.DiagnosticCategory
import top.xihale.puremail.data.diagnostics.DiagnosticLevel
import top.xihale.puremail.data.diagnostics.DiagnosticLogStore
import top.xihale.puremail.util.UserFacingError
import top.xihale.puremail.util.UserFacingErrorMapper
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Arrays

/**
 * Orchestrates encrypted `.ombak` account & settings export, preview, and restore.
 */
class BackupManager(
    private val mailRepository: MailRepository,
    private val settingsRepository: SettingsRepository,
    private val secretStore: SecretStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val diagnosticLogStore: DiagnosticLogStore? = null,
) {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    /**
     * Exports current [UserSettings], accounts, and (when [includeCredentials] is true) password
     * credentials into an encrypted `.ombak` stream.
     */
    suspend fun exportBackup(
        outputStream: OutputStream,
        passphrase: String,
        includeCredentials: Boolean,
    ) {
        val chars = passphrase.toCharArray()
        try {
            exportBackup(outputStream, chars, includeCredentials)
        } finally {
            Arrays.fill(chars, '\u0000')
        }
    }

    /**
     * Exports current [UserSettings], accounts, and optional password credentials into [outputStream].
     * Zeroizes [passphrase] after key derivation.
     */
    suspend fun exportBackup(
        outputStream: OutputStream,
        passphrase: CharArray,
        includeCredentials: Boolean,
    ) {
        val currentSettings = settingsRepository.settings.value
        val accounts = mailRepository.accounts.value.ifEmpty { mailRepository.gateway.listAccounts() }
        val idToEmail = accounts.associate { it.id to it.email.lowercase() }

        val accountBackups =
            withContext(ioDispatcher) {
                accounts.map { account ->
                    val canExportPassword = includeCredentials && account.authentication == Authentication.PASSWORD
                    AccountBackup.from(
                        account = account,
                        password = if (canExportPassword) secretStore.getAccountSecret(account.id) else null,
                        smtpPassword = if (canExportPassword) secretStore.getSmtpSecret(account.id) else null,
                    )
                }
            }

        val emailKeyedSignatures =
            accounts
                .mapNotNull { account ->
                    val email = account.email.lowercase()
                    val sig =
                        currentSettings
                            .resolvePrimaryIdentity(
                                accountId = account.id,
                                accountEmail = account.email,
                                accountDisplayName = account.displayName,
                            ).signature
                    sig.takeIf { it.isNotBlank() }?.let { email to it }
                }.toMap()
        val emailKeyedAccountNames =
            currentSettings.accountNames
                .mapNotNull { (id, name) -> idToEmail[id]?.let { email -> email to name } }
                .toMap()
        val emailKeyedIdentities =
            currentSettings.identities
                .mapNotNull { (id, ids) -> idToEmail[id]?.let { email -> email to ids } }
                .toMap()
        val defaultAccountEmail = currentSettings.defaultAccountId?.let { idToEmail[it] }
        val silencedAccountEmails =
            currentSettings.silencedAccountIds
                .mapNotNull { idToEmail[it] }
                .toSet()
        val accountOrderEmails =
            currentSettings.accountOrder
                .mapNotNull { idToEmail[it] }
        val templateBackups =
            mailRepository
                .listTemplates(accountId = null)
                .map { template ->
                    TemplateBackup(
                        title = template.title,
                        subject = template.subject,
                        body = template.body,
                        accountEmail = template.accountId?.let { idToEmail[it] },
                        usageCount = template.usageCount,
                        createdAt = template.createdAt,
                        updatedAt = template.updatedAt,
                    )
                }

        val archive =
            BackupArchive(
                schemaVersion = BackupArchive.CURRENT_SCHEMA_VERSION,
                exportedAtEpochMs = clock(),
                settings = currentSettings,
                accounts = accountBackups,
                emailKeyedSignatures = emailKeyedSignatures,
                emailKeyedAccountNames = emailKeyedAccountNames,
                emailKeyedIdentities = emailKeyedIdentities,
                defaultAccountEmail = defaultAccountEmail,
                silencedAccountEmails = silencedAccountEmails,
                accountOrderEmails = accountOrderEmails,
                templates = templateBackups,
            )

        withContext(ioDispatcher) {
            val plaintext = json.encodeToString(archive).toByteArray(Charsets.UTF_8)
            try {
                val encrypted = BackupCrypto.encrypt(plaintext, passphrase)
                outputStream.write(encrypted)
                outputStream.flush()
                diagnosticLogStore?.record(
                    category = DiagnosticCategory.BACKUP,
                    level = DiagnosticLevel.DEBUG,
                    message = "Backup exported (${accountBackups.size} accounts, credentials=$includeCredentials)",
                )
            } catch (err: Throwable) {
                diagnosticLogStore?.record(
                    category = DiagnosticCategory.BACKUP,
                    level = DiagnosticLevel.ERROR,
                    message = "Backup export failed: ${err.message ?: err.javaClass.simpleName}",
                )
                throw err
            } finally {
                Arrays.fill(plaintext, 0)
            }
        }
    }

    /**
     * Decrypts an `.ombak` archive and returns a summary without modifying local state.
     */
    suspend fun previewBackup(
        inputStream: InputStream,
        passphrase: String,
    ): BackupPreview {
        val chars = passphrase.toCharArray()
        try {
            return previewBackup(inputStream, chars)
        } finally {
            Arrays.fill(chars, '\u0000')
        }
    }

    /**
     * Decrypts and parses an `.ombak` archive so callers can both preview and import it without
     * running PBKDF2 key derivation twice.
     */
    suspend fun decryptArchive(
        inputStream: InputStream,
        passphrase: String,
    ): BackupArchive {
        val chars = passphrase.toCharArray()
        try {
            return decryptArchive(inputStream, chars)
        } finally {
            Arrays.fill(chars, '\u0000')
        }
    }

    /**
     * Decrypts and parses an `.ombak` archive. Zeroizes [passphrase] after key derivation.
     */
    suspend fun decryptArchive(
        inputStream: InputStream,
        passphrase: CharArray,
    ): BackupArchive = readArchive(inputStream, passphrase)

    /**
     * Builds a [BackupPreview] from an already-decrypted [archive].
     */
    fun buildPreview(archive: BackupArchive): BackupPreview {
        val oauthAccounts =
            archive.accounts
                .filter { it.authentication != Authentication.PASSWORD }
                .map { OAuthAccountHint(it.email, it.authentication, it.displayName) }
        val passwordCount = archive.accounts.size - oauthAccounts.size
        val includesCredentials =
            archive.accounts.any {
                !it.password.isNullOrEmpty() || !it.smtpPassword.isNullOrEmpty()
            }

        return BackupPreview(
            schemaVersion = archive.schemaVersion,
            exportedAtEpochMs = archive.exportedAtEpochMs,
            accountCount = archive.accounts.size,
            passwordAccountCount = passwordCount,
            oauthAccountCount = oauthAccounts.size,
            includesCredentials = includesCredentials,
            includesSettings = true,
            accountEmails = archive.accounts.map { it.email },
            oauthAccounts = oauthAccounts,
        )
    }

    /**
     * Decrypts an `.ombak` archive and returns a summary without modifying local state.
     * Zeroizes [passphrase] after key derivation.
     */
    suspend fun previewBackup(
        inputStream: InputStream,
        passphrase: CharArray,
    ): BackupPreview = buildPreview(readArchive(inputStream, passphrase))

    /**
     * Restores settings and accounts from an `.ombak` archive using [conflictPolicy].
     */
    suspend fun importBackup(
        inputStream: InputStream,
        passphrase: String,
        conflictPolicy: ConflictPolicy,
    ): BackupImportResult {
        val chars = passphrase.toCharArray()
        try {
            return importBackup(inputStream, chars, conflictPolicy)
        } finally {
            Arrays.fill(chars, '\u0000')
        }
    }

    /**
     * Restores settings and accounts from an `.ombak` archive using [conflictPolicy].
     * Zeroizes [passphrase] after key derivation.
     */
    suspend fun importBackup(
        inputStream: InputStream,
        passphrase: CharArray,
        conflictPolicy: ConflictPolicy,
    ): BackupImportResult =
        try {
            val result = importBackup(readArchive(inputStream, passphrase), conflictPolicy)
            diagnosticLogStore?.record(
                category = DiagnosticCategory.BACKUP,
                level = if (result.errors.isEmpty()) DiagnosticLevel.DEBUG else DiagnosticLevel.WARN,
                message = "Backup restore completed (imported=${result.importedCount}, updated=${result.updatedCount}, errors=${result.errors.size})",
            )
            result
        } catch (err: Throwable) {
            diagnosticLogStore?.record(
                category = DiagnosticCategory.BACKUP,
                level = DiagnosticLevel.ERROR,
                message = "Backup restore failed: ${err.message ?: err.javaClass.simpleName}",
            )
            throw err
        }

    /**
     * Restores settings and accounts from an already-decrypted [archive] using [conflictPolicy].
     * Password accounts are validated and imported with bounded concurrency; repository refreshes
     * and push-relay sync are deferred until all accounts finish.
     */
    suspend fun importBackup(
        archive: BackupArchive,
        conflictPolicy: ConflictPolicy,
    ): BackupImportResult {
        val currentAccounts = mailRepository.accounts.value.ifEmpty { mailRepository.gateway.listAccounts() }
        val existingByEmail = currentAccounts.associateBy { it.email.lowercase() }
        val emailToAccountId = existingByEmail.mapValues { it.value.id }.toMutableMap()
        val newlyImportedEmails = mutableSetOf<String>()

        val semaphore = Semaphore(IMPORT_CONCURRENCY)
        val outcomes =
            coroutineScope {
                archive.accounts
                    .map { accBackup ->
                        async(ioDispatcher) {
                            semaphore.withPermit {
                                importSingleAccount(
                                    accBackup = accBackup,
                                    existing = existingByEmail[accBackup.email.lowercase()],
                                    conflictPolicy = conflictPolicy,
                                )
                            }
                        }
                    }.awaitAll()
            }

        var importedCount = 0
        var updatedCount = 0
        var skippedCount = 0
        val oauthNeedingReauth = mutableListOf<String>()
        val oauthHints = mutableListOf<OAuthAccountHint>()
        val errors = mutableListOf<BackupRestoreError>()
        val newPasswordAccounts = mutableListOf<Account>()

        for (outcome in outcomes) {
            if (outcome.imported) {
                importedCount++
                outcome.importedAccount?.let { created ->
                    emailToAccountId[outcome.emailKey] = created.id
                    newlyImportedEmails += outcome.emailKey
                    newPasswordAccounts += created
                }
            }
            if (outcome.updated) updatedCount++
            if (outcome.skipped) skippedCount++
            outcome.oauthReauthEmail?.let { oauthNeedingReauth += it }
            outcome.oauthHint?.let { oauthHints += it }
            outcome.error?.let { errors += it }
        }

        restoreSettings(
            archive = archive,
            emailToAccountId = emailToAccountId,
            newlyImportedEmails = newlyImportedEmails,
            conflictPolicy = conflictPolicy,
        )

        restoreTemplates(
            archive = archive,
            emailToAccountId = emailToAccountId,
            conflictPolicy = conflictPolicy,
        )

        mailRepository.refreshAccountsAndMailboxes()
        if (newPasswordAccounts.isNotEmpty()) {
            mailRepository.scheduleAutoSyncNewAccountsToPushRelay(newPasswordAccounts)
        }

        return BackupImportResult(
            importedCount = importedCount,
            updatedCount = updatedCount,
            skippedCount = skippedCount,
            settingsRestored = true,
            oauthAccountsNeedingReauth = oauthNeedingReauth,
            oauthHints = oauthHints,
            errors = errors,
        )
    }

    private suspend fun importSingleAccount(
        accBackup: AccountBackup,
        existing: Account?,
        conflictPolicy: ConflictPolicy,
    ): AccountImportOutcome {
        val emailKey = accBackup.email.lowercase()

        if (accBackup.authentication != Authentication.PASSWORD) {
            if (existing != null) {
                return when (conflictPolicy) {
                    ConflictPolicy.SKIP, ConflictPolicy.MERGE -> {
                        AccountImportOutcome(emailKey = emailKey, skipped = true)
                    }

                    ConflictPolicy.OVERWRITE -> {
                        runCatching {
                            if (existing.displayName != accBackup.displayName) {
                                mailRepository.renameAccount(
                                    accountId = existing.id,
                                    displayName = accBackup.displayName,
                                    refreshAfter = false,
                                )
                            }
                            if (existing.color != accBackup.color) {
                                mailRepository.setAccountColor(
                                    accountId = existing.id,
                                    color = accBackup.color,
                                    refreshAfter = false,
                                )
                            }
                        }.fold(
                            onSuccess = { AccountImportOutcome(emailKey = emailKey, updated = true) },
                            onFailure = { err ->
                                AccountImportOutcome(
                                    emailKey = emailKey,
                                    error =
                                        BackupRestoreError(
                                            email = accBackup.email,
                                            error =
                                                UserFacingErrorMapper.map(
                                                    err,
                                                    fallbackRes = R.string.backup_restore_error_update,
                                                ),
                                        ),
                                )
                            },
                        )
                    }
                }
            } else {
                return AccountImportOutcome(
                    emailKey = emailKey,
                    oauthReauthEmail = accBackup.email,
                    oauthHint =
                        OAuthAccountHint(
                            email = accBackup.email,
                            authentication = accBackup.authentication,
                            displayName = accBackup.displayName,
                        ),
                )
            }
        }

        // Password account handling
        if (existing != null) {
            return when (conflictPolicy) {
                ConflictPolicy.SKIP, ConflictPolicy.MERGE -> {
                    AccountImportOutcome(emailKey = emailKey, skipped = true)
                }

                ConflictPolicy.OVERWRITE -> {
                    runCatching {
                        mailRepository.updateServers(
                            accountId = existing.id,
                            servers = accBackup.toServerConfig(),
                            secret = accBackup.password,
                            smtpSecret = accBackup.smtpPassword,
                            refreshAfter = false,
                        )
                        if (existing.displayName != accBackup.displayName) {
                            mailRepository.renameAccount(
                                accountId = existing.id,
                                displayName = accBackup.displayName,
                                refreshAfter = false,
                            )
                        }
                        if (existing.color != accBackup.color) {
                            mailRepository.setAccountColor(
                                accountId = existing.id,
                                color = accBackup.color,
                                refreshAfter = false,
                            )
                        }
                    }.fold(
                        onSuccess = { AccountImportOutcome(emailKey = emailKey, updated = true) },
                        onFailure = { err ->
                            AccountImportOutcome(
                                emailKey = emailKey,
                                error =
                                    BackupRestoreError(
                                        email = accBackup.email,
                                        error =
                                            UserFacingErrorMapper.map(
                                                err,
                                                fallbackRes = R.string.backup_restore_error_overwrite,
                                            ),
                                    ),
                            )
                        },
                    )
                }
            }
        }

        val password = accBackup.password
        if (password.isNullOrEmpty()) {
            return AccountImportOutcome(
                emailKey = emailKey,
                skipped = true,
                error =
                    BackupRestoreError(
                        email = accBackup.email,
                        error = UserFacingError(R.string.backup_restore_error_missing_credentials),
                    ),
            )
        }
        return runCatching {
            val created =
                mailRepository.addAccount(
                    config = accBackup.toAccountConfig(),
                    secret = password,
                    smtpSecret = accBackup.smtpPassword,
                    refreshAfter = false,
                    syncPushRelay = false,
                )
            if (created.color != accBackup.color) {
                mailRepository.setAccountColor(
                    accountId = created.id,
                    color = accBackup.color,
                    refreshAfter = false,
                )
            }
            created
        }.fold(
            onSuccess = { created ->
                AccountImportOutcome(
                    emailKey = emailKey,
                    imported = true,
                    importedAccount = created,
                )
            },
            onFailure = { err ->
                AccountImportOutcome(
                    emailKey = emailKey,
                    error =
                        BackupRestoreError(
                            email = accBackup.email,
                            error =
                                UserFacingErrorMapper.map(
                                    err,
                                    fallbackRes = R.string.backup_restore_error_add_account,
                                ),
                        ),
                )
            },
        )
    }

    private data class AccountImportOutcome(
        val emailKey: String,
        val imported: Boolean = false,
        val importedAccount: Account? = null,
        val updated: Boolean = false,
        val skipped: Boolean = false,
        val oauthReauthEmail: String? = null,
        val oauthHint: OAuthAccountHint? = null,
        val error: BackupRestoreError? = null,
    )

    companion object {
        internal const val IMPORT_CONCURRENCY = 4
    }

    private suspend fun restoreSettings(
        archive: BackupArchive,
        emailToAccountId: Map<String, String>,
        newlyImportedEmails: Set<String>,
        conflictPolicy: ConflictPolicy,
    ) {
        fun remapId(email: String?): String? = email?.lowercase()?.let { emailToAccountId[it] }

        val accountBackupByEmail = archive.accounts.associateBy { it.email.lowercase() }
        val remappedSignatures =
            archive.emailKeyedSignatures
                .mapNotNull { (email, sig) -> remapId(email)?.let { id -> id to sig } }
                .toMap()
        val remappedAccountNames =
            archive.emailKeyedAccountNames
                .mapNotNull { (email, name) -> remapId(email)?.let { id -> id to name } }
                .toMap()
        val rawRemappedIdentities =
            archive.emailKeyedIdentities
                .mapNotNull { (email, ids) ->
                    remapId(email)?.let { id ->
                        id to
                            ids.map { identity ->
                                if (identity.isPrimary || identity.id.startsWith(AccountIdentity.PRIMARY_ID_PREFIX)) {
                                    identity.copy(
                                        id = AccountIdentity.primaryId(id),
                                        isPrimary = true,
                                    )
                                } else {
                                    identity
                                }
                            }
                    }
                }.toMap()
        // Migrate legacy emailKeyedSignatures into each account's primary identity when no primary
        // identity profile was present in the backup archive.
        val remappedIdentities =
            buildMap {
                putAll(rawRemappedIdentities)
                for ((email, legacySig) in archive.emailKeyedSignatures) {
                    if (legacySig.isBlank()) continue
                    val id = remapId(email) ?: continue
                    val existing = this[id].orEmpty()
                    val hasPrimary =
                        existing.any {
                            it.isPrimary ||
                                it.id == AccountIdentity.primaryId(id) ||
                                it.email.equals(email, ignoreCase = true)
                        }
                    if (!hasPrimary) {
                        val backupAccount = accountBackupByEmail[email.lowercase()]
                        val primary =
                            AccountIdentity(
                                id = AccountIdentity.primaryId(id),
                                name = remappedAccountNames[id] ?: backupAccount?.displayName.orEmpty(),
                                email = backupAccount?.email ?: email,
                                signature = legacySig,
                                isPrimary = true,
                            )
                        put(id, listOf(primary) + existing)
                    }
                }
            }
        val remappedDefaultId = remapId(archive.defaultAccountEmail)
        val remappedSilenced =
            archive.silencedAccountEmails
                .mapNotNull { remapId(it) }
                .toSet()
        val remappedOrder =
            archive.accountOrderEmails
                .mapNotNull { remapId(it) }
        val newAccountIds = newlyImportedEmails.mapNotNull { emailToAccountId[it] }.toSet()

        settingsRepository.update { current ->
            when (conflictPolicy) {
                ConflictPolicy.OVERWRITE -> {
                    archive.settings.copy(
                        defaultAccountId = remappedDefaultId,
                        signatures = remappedSignatures,
                        accountNames = remappedAccountNames,
                        identities = remappedIdentities,
                        silencedAccountIds = remappedSilenced,
                        accountOrder = remappedOrder,
                        filterCriteria = archive.settings.filterCriteria.copy(accountIds = emptyList()),
                        // Device-local permission/setup/lock state must never be overwritten by a backup.
                        setupGuideCompleted = current.setupGuideCompleted,
                        appLockEnabled = current.appLockEnabled,
                    )
                }

                ConflictPolicy.MERGE -> {
                    val mergedOrder = (current.accountOrder + remappedOrder).distinct()
                    archive.settings.copy(
                        defaultAccountId = current.defaultAccountId ?: remappedDefaultId,
                        signatures = remappedSignatures + current.signatures,
                        accountNames = remappedAccountNames + current.accountNames,
                        identities = remappedIdentities + current.identities,
                        silencedAccountIds = current.silencedAccountIds + remappedSilenced,
                        accountOrder = mergedOrder,
                        filterCriteria = current.filterCriteria,
                        // Device-local permission/setup/lock choices made on this device take precedence.
                        setupGuideCompleted = current.setupGuideCompleted,
                        appLockEnabled = current.appLockEnabled,
                        notificationsEnabled =
                            if (current.setupGuideCompleted) {
                                current.notificationsEnabled
                            } else {
                                archive.settings.notificationsEnabled
                            },
                        backgroundSyncEnabled =
                            if (current.setupGuideCompleted) {
                                current.backgroundSyncEnabled
                            } else {
                                archive.settings.backgroundSyncEnabled
                            },
                        backgroundSyncIntervalMinutes =
                            if (current.setupGuideCompleted) {
                                current.backgroundSyncIntervalMinutes
                            } else {
                                archive.settings.backgroundSyncIntervalMinutes
                            },
                    )
                }

                ConflictPolicy.SKIP -> {
                    val newSigs = remappedSignatures.filterKeys { it in newAccountIds && it !in current.signatures }
                    val newNames = remappedAccountNames.filterKeys { it in newAccountIds && it !in current.accountNames }
                    val newIdentities = remappedIdentities.filterKeys { it in newAccountIds && it !in current.identities }
                    val newSilenced = remappedSilenced.filter { it in newAccountIds }.toSet()
                    val newOrder = (current.accountOrder + remappedOrder.filter { it in newAccountIds }).distinct()
                    current.copy(
                        defaultAccountId = current.defaultAccountId ?: remappedDefaultId,
                        signatures = current.signatures + newSigs,
                        accountNames = current.accountNames + newNames,
                        identities = current.identities + newIdentities,
                        silencedAccountIds = current.silencedAccountIds + newSilenced,
                        accountOrder = newOrder,
                    )
                }
            }
        }
    }

    private suspend fun restoreTemplates(
        archive: BackupArchive,
        emailToAccountId: Map<String, String>,
        conflictPolicy: ConflictPolicy,
    ) {
        if (archive.templates.isEmpty()) return
        val existingTemplates = mailRepository.listTemplates(accountId = null)
        val existingByKey =
            existingTemplates.associateBy { template ->
                template.title.trim().lowercase() to template.accountId
            }

        for (backup in archive.templates) {
            val normalizedTitle = backup.title.trim()
            if (normalizedTitle.isEmpty()) continue
            val remappedAccountId = backup.accountEmail?.lowercase()?.let { emailToAccountId[it] }
            val key = normalizedTitle.lowercase() to remappedAccountId
            val existing = existingByKey[key]

            when {
                existing == null -> {
                    mailRepository.createTemplate(
                        title = normalizedTitle,
                        subject = backup.subject,
                        body = backup.body,
                        accountId = remappedAccountId,
                    )
                }

                conflictPolicy == ConflictPolicy.OVERWRITE -> {
                    mailRepository.updateTemplate(
                        id = existing.id,
                        title = normalizedTitle,
                        subject = backup.subject,
                        body = backup.body,
                        accountId = remappedAccountId,
                    )
                }

                else -> {
                    // SKIP and MERGE preserve existing local templates with matching title and scope.
                }
            }
        }
    }

    private suspend fun readArchive(
        inputStream: InputStream,
        passphrase: CharArray,
    ): BackupArchive =
        withContext(ioDispatcher) {
            val encrypted = readBoundedBytes(inputStream, BackupCrypto.MAX_ENCRYPTED_ARCHIVE_BYTES)
            val plaintext = BackupCrypto.decrypt(encrypted, passphrase)
            try {
                val archive = json.decodeFromString<BackupArchive>(String(plaintext, Charsets.UTF_8))
                if (archive.schemaVersion > BackupArchive.CURRENT_SCHEMA_VERSION || archive.schemaVersion < 1) {
                    throw BackupCryptoException.CorruptFile("unsupported schema version ${archive.schemaVersion}")
                }
                archive
            } catch (e: BackupCryptoException) {
                throw e
            } catch (e: Exception) {
                throw BackupCryptoException.CorruptFile("malformed backup JSON", e)
            } finally {
                Arrays.fill(plaintext, 0)
            }
        }

    private fun readBoundedBytes(
        inputStream: InputStream,
        maxBytes: Int,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = inputStream.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw BackupCryptoException.CorruptFile(
                    "backup file exceeds maximum allowed size ($maxBytes bytes)",
                )
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}
