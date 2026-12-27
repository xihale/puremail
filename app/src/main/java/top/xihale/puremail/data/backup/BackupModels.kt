package top.xihale.puremail.data.backup

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.AccountConfig
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerConfig
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.data.AccountIdentity
import top.xihale.puremail.data.UserSettings
import top.xihale.puremail.util.UserFacingError

/**
 * Serializable representation of a [ServerEndpoint] for `.ombak` archives.
 */
@Serializable
data class ServerEndpointBackup(
    val host: String,
    val port: Int,
    val security: Security,
) {
    fun toServerEndpoint(): ServerEndpoint = ServerEndpoint(host = host, port = port, security = security)

    companion object {
        fun from(endpoint: ServerEndpoint): ServerEndpointBackup =
            ServerEndpointBackup(
                host = endpoint.host,
                port = endpoint.port,
                security = endpoint.security,
            )
    }
}

/**
 * Serializable account entry in an `.ombak` archive.
 *
 * Passwords are only populated when the user opts into including credentials and the account uses
 * [Authentication.PASSWORD]. OAuth accounts omit tokens and prompt for fresh sign-in on restore.
 */
@Serializable
data class AccountBackup(
    val email: String,
    val displayName: String,
    val username: String,
    val smtpUsername: String? = null,
    val imap: ServerEndpointBackup,
    val smtp: ServerEndpointBackup,
    val color: Long,
    val authentication: Authentication,
    val password: String? = null,
    val smtpPassword: String? = null,
) {
    fun toAccountConfig(): AccountConfig =
        AccountConfig(
            email = email,
            displayName = displayName,
            username = username,
            smtpUsername = smtpUsername,
            imap = imap.toServerEndpoint(),
            smtp = smtp.toServerEndpoint(),
        )

    fun toServerConfig(): ServerConfig =
        ServerConfig(
            imap = imap.toServerEndpoint(),
            smtp = smtp.toServerEndpoint(),
            username = username,
            smtpUsername = smtpUsername,
        )

    companion object {
        fun from(
            account: Account,
            password: String? = null,
            smtpPassword: String? = null,
        ): AccountBackup =
            AccountBackup(
                email = account.email,
                displayName = account.displayName,
                username = account.username,
                smtpUsername = account.smtpUsername,
                imap = ServerEndpointBackup.from(account.imap),
                smtp = ServerEndpointBackup.from(account.smtp),
                color = account.color,
                authentication = account.authentication,
                password = password,
                smtpPassword = smtpPassword,
            )
    }
}

/**
 * Serializable representation of a saved email template for `.ombak` archives.
 *
 * Account-scoped templates store the lowercase email address of the owning account so restoring
 * on another device cleanly remaps to the newly minted account ID.
 */
@Serializable
data class TemplateBackup(
    val title: String,
    val subject: String? = null,
    val body: String,
    val accountEmail: String? = null,
    val usageCount: Long = 0L,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/**
 * Versioned top-level schema for encrypted `.ombak` backups.
 *
 * All per-account settings are keyed by lowercase email address so restoring on a new device
 * cleanly remaps settings to newly minted account UUIDs.
 */
@Serializable
data class BackupArchive(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtEpochMs: Long,
    val settings: UserSettings,
    val accounts: List<AccountBackup>,
    val emailKeyedSignatures: Map<String, String> = emptyMap(),
    val emailKeyedAccountNames: Map<String, String> = emptyMap(),
    val emailKeyedIdentities: Map<String, List<AccountIdentity>> = emptyMap(),
    val defaultAccountEmail: String? = null,
    val silencedAccountEmails: Set<String> = emptySet(),
    val accountOrderEmails: List<String> = emptyList(),
    val templates: List<TemplateBackup> = emptyList(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/**
 * Strategy when an account or setting in a backup conflicts with existing local data.
 */
enum class ConflictPolicy {
    /** Keep existing accounts and settings; only add accounts/settings that do not exist yet. */
    SKIP,

    /** Overwrite existing matching accounts and replace global/per-account settings with backup values. */
    OVERWRITE,

    /** Keep existing account server configs/credentials, add missing accounts, and merge settings. */
    MERGE,
}

/**
 * Metadata for an OAuth account present in a backup that needs interactive sign-in on restore.
 */
data class OAuthAccountHint(
    val email: String,
    val authentication: Authentication,
    val displayName: String,
)

/**
 * Summary shown to the user before confirming a restore.
 */
data class BackupPreview(
    val schemaVersion: Int,
    val exportedAtEpochMs: Long,
    val accountCount: Int,
    val passwordAccountCount: Int,
    val oauthAccountCount: Int,
    val includesCredentials: Boolean,
    val includesSettings: Boolean = true,
    val accountEmails: List<String>,
    val oauthAccounts: List<OAuthAccountHint>,
)

/**
 * Structured per-account failure recorded during [BackupManager.importBackup].
 */
@Immutable
data class BackupRestoreError(
    val email: String,
    val error: UserFacingError,
)

/**
 * Outcome summary returned by [BackupManager.importBackup].
 */
data class BackupImportResult(
    val importedCount: Int,
    val updatedCount: Int = 0,
    val skippedCount: Int,
    val settingsRestored: Boolean = true,
    val oauthAccountsNeedingReauth: List<String>,
    val oauthHints: List<OAuthAccountHint> = emptyList(),
    val errors: List<BackupRestoreError> = emptyList(),
)
