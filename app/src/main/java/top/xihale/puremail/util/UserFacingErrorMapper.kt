package top.xihale.puremail.util

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import top.xihale.puremail.R
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.SyncErrorKind
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.data.backup.BackupCryptoException
import top.xihale.puremail.push.PushRelayResult
import java.io.IOException
import java.util.Locale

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
    ): UserFacingError =
        when (error) {
            is MailCoreException.Network -> {
                UserFacingError(
                    messageRes = R.string.error_network,
                    diagnosticDetail = sanitizeDiagnostic(error.detail),
                )
            }

            is MailCoreException.Auth -> {
                UserFacingError(
                    messageRes = R.string.error_auth,
                    diagnosticDetail = sanitizeDiagnostic(error.cause?.message),
                )
            }

            is MailCoreException.Server -> {
                UserFacingError(
                    messageRes = R.string.error_server,
                    diagnosticDetail = sanitizeDiagnostic(error.detail),
                )
            }

            is MailCoreException.Storage -> {
                UserFacingError(
                    messageRes = R.string.error_storage,
                    diagnosticDetail = sanitizeDiagnostic(error.detail),
                )
            }

            is MailCoreException.NotFound -> {
                UserFacingError(
                    messageRes = R.string.error_not_found,
                    diagnosticDetail = sanitizeDiagnostic(error.cause?.message),
                )
            }

            is MailCoreException.InvalidInput -> {
                UserFacingError(
                    messageRes =
                        if (error.detail.contains("attachments exceed", ignoreCase = true)) {
                            R.string.error_attachments_too_large
                        } else {
                            R.string.error_invalid_input
                        },
                    diagnosticDetail = sanitizeDiagnostic(error.detail),
                )
            }

            is MailCoreException.Cancelled -> {
                UserFacingError(
                    messageRes = R.string.error_cancelled,
                    diagnosticDetail = null,
                )
            }

            is MailCoreException.AccountExists -> {
                UserFacingError(
                    messageRes = R.string.error_account_exists,
                    diagnosticDetail = null,
                )
            }

            is BackupCryptoException.InvalidPassphrase -> {
                UserFacingError(
                    messageRes = R.string.backup_error_invalid_passphrase,
                    diagnosticDetail = null,
                )
            }

            is BackupCryptoException.EmptyPassphrase -> {
                UserFacingError(
                    messageRes = R.string.backup_error_empty_passphrase,
                    diagnosticDetail = null,
                )
            }

            is BackupCryptoException.CorruptFile -> {
                UserFacingError(
                    messageRes = R.string.backup_error_corrupt_file,
                    diagnosticDetail = sanitizeDiagnostic(error.message),
                )
            }

            is IOException -> {
                UserFacingError(
                    messageRes = R.string.error_io,
                    diagnosticDetail = sanitizeDiagnostic(error.message),
                )
            }

            else -> {
                UserFacingError(
                    messageRes = fallbackRes,
                    formatArgs = fallbackArgs,
                    diagnosticDetail = sanitizeDiagnostic(error.message),
                )
            }
        }

    fun mapSyncFailure(status: SyncStatus.Failed): UserFacingError {
        val messageRes =
            when (status.kind) {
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
     * Maps a [PushRelayResult.Failure] to a localized [UserFacingError] without embedding
     * raw socket, TLS, or HTTP body details in primary UI copy.
     */
    fun mapPushRelayFailure(failure: PushRelayResult.Failure): UserFacingError {
        val diagnostic = sanitizeDiagnostic(failure.detail)
        return when (failure.reason) {
            PushRelayResult.FailureReason.INVALID_URL -> {
                UserFacingError(
                    messageRes = R.string.settings_push_relay_status_invalid_url,
                    diagnosticDetail = diagnostic,
                )
            }

            PushRelayResult.FailureReason.UNAUTHORIZED -> {
                UserFacingError(
                    messageRes = R.string.settings_push_relay_status_unauthorized,
                    formatArgs = listOf(failure.statusCode),
                    diagnosticDetail = diagnostic,
                )
            }

            PushRelayResult.FailureReason.HTTP_ERROR -> {
                UserFacingError(
                    messageRes = R.string.settings_push_relay_status_http_error,
                    formatArgs = listOf(failure.statusCode),
                    diagnosticDetail = diagnostic,
                )
            }

            PushRelayResult.FailureReason.NETWORK_ERROR -> {
                UserFacingError(
                    messageRes = R.string.settings_push_relay_status_network_error,
                    diagnosticDetail = diagnostic,
                )
            }

            PushRelayResult.FailureReason.TIMEOUT -> {
                UserFacingError(
                    messageRes = R.string.settings_push_relay_status_timeout,
                    diagnosticDetail = diagnostic,
                )
            }

            PushRelayResult.FailureReason.TLS_ERROR -> {
                UserFacingError(
                    messageRes = R.string.settings_push_relay_status_tls_error,
                    diagnosticDetail = diagnostic,
                )
            }

            PushRelayResult.FailureReason.UNEXPECTED_ERROR -> {
                UserFacingError(
                    messageRes = R.string.settings_push_relay_status_unexpected_error,
                    diagnosticDetail = diagnostic,
                )
            }
        }
    }

    /**
     * Maps raw [top.xihale.puremail.core.OutboxMessage.lastError] strings from the
     * Rust store/sync worker to localized guidance without exposing backend text.
     */
    fun mapOutboxError(rawError: String?): UserFacingError {
        if (!rawError.isNullOrBlank() &&
            rawError.trim().lowercase(Locale.ROOT).contains("send interrupted")
        ) {
            return UserFacingError(
                messageRes = R.string.outbox_error_send_interrupted,
                diagnosticDetail = sanitizeDiagnostic(rawError),
            )
        }
        return mapRawError(
            rawError = rawError,
            fallbackRes = R.string.outbox_error_send_failed,
        )
    }

    /**
     * Maps raw backend/FFI error strings (such as per-attachment extraction errors)
     * to localized [UserFacingError] instances without exposing backend text or
     * internal error prefixes.
     */
    fun mapRawError(
        rawError: String?,
        @StringRes fallbackRes: Int = R.string.error_unknown,
    ): UserFacingError {
        val diagnostic = sanitizeDiagnostic(rawError)
        if (rawError.isNullOrBlank()) {
            return UserFacingError(
                messageRes = fallbackRes,
                diagnosticDetail = null,
            )
        }
        val normalized = rawError.trim().lowercase(Locale.ROOT)
        val messageRes =
            when {
                normalized.startsWith("network:") -> {
                    R.string.error_network
                }

                normalized.startsWith("authentication failed") -> {
                    R.string.error_auth
                }

                normalized.startsWith("invalid input:") -> {
                    if (normalized.contains("attachments exceed")) {
                        R.string.error_attachments_too_large
                    } else {
                        R.string.error_invalid_input
                    }
                }

                normalized.startsWith("server:") -> {
                    R.string.error_server
                }

                normalized.startsWith("storage:") -> {
                    R.string.error_storage
                }

                normalized == "not found" || normalized.startsWith("not found:") -> {
                    R.string.error_not_found
                }

                normalized == "cancelled" || normalized == "canceled" -> {
                    R.string.error_cancelled
                }

                normalized.contains("attachments exceed") ||
                    normalized.contains("message too large") ||
                    normalized.contains("size limit") -> {
                    R.string.error_attachments_too_large
                }

                normalized.contains("auth") ||
                    normalized.contains("unauthorized") ||
                    normalized.contains("credential") ||
                    normalized.contains("login failed") ||
                    normalized.contains("token expired") ||
                    normalized.contains("535 ") -> {
                    R.string.error_auth
                }

                normalized.contains("timeout") ||
                    normalized.contains("timed out") ||
                    normalized.contains("connection") ||
                    normalized.contains("network") ||
                    normalized.contains("dns") ||
                    normalized.contains("offline") ||
                    normalized.contains("unreachable") ||
                    normalized.contains("tls") ||
                    normalized.contains("ssl") ||
                    normalized.contains("socket") ||
                    normalized.contains("broken pipe") -> {
                    R.string.error_network
                }

                normalized.contains("sqlite") ||
                    normalized.contains("storage") ||
                    normalized.contains("disk full") ||
                    normalized.contains("no space") -> {
                    R.string.error_storage
                }

                normalized.contains("smtp") ||
                    normalized.contains("server") ||
                    normalized.contains("rejected") ||
                    normalized.contains("unavailable") ||
                    normalized.contains("550 ") ||
                    normalized.contains("552 ") ||
                    normalized.contains("553 ") ||
                    normalized.contains("554 ") ||
                    normalized.contains("421 ") ||
                    normalized.contains("450 ") ||
                    normalized.contains("451 ") ||
                    normalized.contains("452 ") -> {
                    R.string.error_server
                }

                else -> {
                    fallbackRes
                }
            }
        return UserFacingError(
            messageRes = messageRes,
            diagnosticDetail = diagnostic,
        )
    }

    /**
     * Produces a safe, single-line diagnostic summary suitable for support logs
     * or optional diagnostic copy. Strips internal prefixes, removes stack-trace
     * continuation lines, and redacts credential-like tokens.
     */
    fun sanitizeDiagnostic(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val firstLine =
            raw
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                ?: return null
        val withoutPrefix = INTERNAL_PREFIX_REGEX.replaceFirst(firstLine, "").trim()
        if (withoutPrefix.isEmpty()) return null
        val withoutBearer = BEARER_TOKEN_REGEX.replace(withoutPrefix, "Bearer [redacted]")
        val redacted =
            SENSITIVE_KEY_VALUE_REGEX.replace(withoutBearer) { match ->
                "${match.groupValues[1]}${match.groupValues[2]}[redacted]"
            }
        return if (redacted.length > MAX_DIAGNOSTIC_LENGTH) {
            redacted.take(MAX_DIAGNOSTIC_LENGTH).trimEnd() + "…"
        } else {
            redacted
        }
    }
}
