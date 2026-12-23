package top.xihale.puremail.util

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import top.xihale.puremail.R
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.SyncErrorKind
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.data.backup.BackupCryptoException
import java.io.IOException

/**
 * Localized, user-safe error representation.
 *
 * Primary UI surfaces must always render [messageRes] (with [formatArgs]) and
 * never display raw exception messages or FFI error prefixes. [diagnosticDetail]
 * holds an optional sanitized single-line detail for support or diagnostic views.
 */
@Immutable
data class UserFacingError(
    @param:StringRes val messageRes: Int,
    val formatArgs: List<Any> = emptyList(),
    val diagnosticDetail: String? = null,
) {
    fun resolve(resources: Resources): String =
        if (formatArgs.isEmpty()) {
            resources.getString(messageRes)
        } else {
            resources.getString(messageRes, *formatArgs.toTypedArray())
        }

    fun toUiText(): UiText.Res = UiText.Res(messageRes, formatArgs)
}

/**
 * Shared mapper that converts domain, backup, I/O, and unknown exceptions into
 * localized [UserFacingError] instances without leaking raw English FFI strings,
 * internal prefixes, stack traces, or credentials into primary UI copy.
 */
object UserFacingErrorMapper {

    private const val MAX_DIAGNOSTIC_LENGTH = 160

    private val INTERNAL_PREFIX_REGEX =
        Regex("^(?:network|server|storage|invalid input|authentication failed)\\s*:\\s*", RegexOption.IGNORE_CASE)

    private val SENSITIVE_KEY_VALUE_REGEX =
        Regex(
            """(?i)\b(password|passwd|pwd|secret|token|access_token|refresh_token|authorization|auth|apikey|api_key)\b(\s*[:=]\s*)(?:"[^"]*"|'[^']*'|\S+)""",
        )

    private val BEARER_TOKEN_REGEX =
        Regex("""(?i)\bbearer\s+[A-Za-z0-9._~+/=-]+""")

    fun map(
        error: Throwable,
        @StringRes fallbackRes: Int = R.string.error_unknown,
        fallbackArgs: List<Any> = emptyList(),
    ): UserFacingError = when (error) {
        is MailCoreException.Network -> UserFacingError(
            messageRes = R.string.error_network,
            diagnosticDetail = sanitizeDiagnostic(error.detail),
        )
        is MailCoreException.Auth -> UserFacingError(
            messageRes = R.string.error_auth,
            diagnosticDetail = sanitizeDiagnostic(error.cause?.message),
        )
        is MailCoreException.Server -> UserFacingError(
            messageRes = R.string.error_server,
            diagnosticDetail = sanitizeDiagnostic(error.detail),
        )
        is MailCoreException.Storage -> UserFacingError(
            messageRes = R.string.error_storage,
            diagnosticDetail = sanitizeDiagnostic(error.detail),
        )
        is MailCoreException.NotFound -> UserFacingError(
            messageRes = R.string.error_not_found,
            diagnosticDetail = sanitizeDiagnostic(error.cause?.message),
        )
        is MailCoreException.InvalidInput -> UserFacingError(
            messageRes = if (error.detail.contains("attachments exceed", ignoreCase = true)) {
                R.string.error_attachments_too_large
            } else {
                R.string.error_invalid_input
            },
            diagnosticDetail = sanitizeDiagnostic(error.detail),
        )
        is MailCoreException.Cancelled -> UserFacingError(
            messageRes = R.string.error_cancelled,
            diagnosticDetail = null,
        )
        is MailCoreException.AccountExists -> UserFacingError(
            messageRes = R.string.error_account_exists,
            diagnosticDetail = null,
        )
        is BackupCryptoException.InvalidPassphrase -> UserFacingError(
            messageRes = R.string.backup_error_invalid_passphrase,
            diagnosticDetail = null,
        )
        is BackupCryptoException.EmptyPassphrase -> UserFacingError(
            messageRes = R.string.backup_error_empty_passphrase,
            diagnosticDetail = null,
        )
        is BackupCryptoException.CorruptFile -> UserFacingError(
            messageRes = R.string.backup_error_corrupt_file,
            diagnosticDetail = sanitizeDiagnostic(error.message),
        )
        is IOException -> UserFacingError(
            messageRes = R.string.error_io,
            diagnosticDetail = sanitizeDiagnostic(error.message),
        )
        else -> UserFacingError(
            messageRes = fallbackRes,
            formatArgs = fallbackArgs,
            diagnosticDetail = sanitizeDiagnostic(error.message),
        )
    }

    fun mapSyncFailure(status: SyncStatus.Failed): UserFacingError {
        val messageRes = when (status.kind) {
            SyncErrorKind.NETWORK -> R.string.error_network
            SyncErrorKind.AUTH -> R.string.error_auth
            SyncErrorKind.SERVER -> R.string.error_server
        }
        return UserFacingError(
            messageRes = messageRes,
            diagnosticDetail = sanitizeDiagnostic(status.message),
        )
    }

    /**
     * Produces a safe, single-line diagnostic summary suitable for support logs
     * or optional diagnostic copy. Strips internal prefixes, removes stack-trace
     * continuation lines, and redacts credential-like tokens.
     */
    fun sanitizeDiagnostic(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val firstLine = raw.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: return null
        val withoutPrefix = INTERNAL_PREFIX_REGEX.replaceFirst(firstLine, "").trim()
        if (withoutPrefix.isEmpty()) return null
        val withoutBearer = BEARER_TOKEN_REGEX.replace(withoutPrefix, "Bearer [redacted]")
        val redacted = SENSITIVE_KEY_VALUE_REGEX.replace(withoutBearer) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}[redacted]"
        }
        return if (redacted.length > MAX_DIAGNOSTIC_LENGTH) {
            redacted.take(MAX_DIAGNOSTIC_LENGTH).trimEnd() + "…"
        } else {
            redacted
        }
    }
}
