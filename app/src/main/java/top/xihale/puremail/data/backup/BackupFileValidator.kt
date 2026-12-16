package top.xihale.puremail.data.backup

import java.io.IOException
import java.io.InputStream

/**
 * Outcome of pre-passphrase `.ombak` backup file validation.
 */
sealed class BackupFileValidationResult {
    /** File extension (when available) and binary magic header match `.ombak`. */
    data object Valid : BackupFileValidationResult()

    /** Display filename is available and does not end with `.ombak` (case-insensitive). */
    data class InvalidExtension(val displayName: String) : BackupFileValidationResult()

    /** File header bytes do not match the `.ombak` (`OMBAK1`) magic header. */
    data object InvalidMagicHeader : BackupFileValidationResult()

    /** Stream could not be opened or read. */
    data object Unreadable : BackupFileValidationResult()
}

/**
 * Validates selected backup files before prompting for a decryption passphrase.
 *
 * Checks:
 * 1. If [displayName] is non-blank, it must end with `.ombak` (case-insensitive). If unavailable
 *    from a provider, validation falls through to the magic-header check.
 * 2. The first [BackupCrypto.MAGIC_LENGTH] bytes of the file must match the `OMBAK1` header.
 */
object BackupFileValidator {

    const val BACKUP_EXTENSION = ".ombak"
    const val BACKUP_MIME_TYPE = "application/octet-stream"

    /**
     * Returns `true` if [displayName] ends with `.ombak` (case-insensitive).
     */
    fun hasValidExtension(displayName: String): Boolean {
        return displayName.trim().endsWith(BACKUP_EXTENSION, ignoreCase = true)
    }

    /**
     * Validates [displayName] (when non-blank) and peeks the first [BackupCrypto.MAGIC_LENGTH]
     * bytes from the stream returned by [openInputStream].
     *
     * [openInputStream] is not invoked if [displayName] fails the extension check. Any opened
     * stream is closed before returning.
     */
    fun validate(
        displayName: String?,
        openInputStream: () -> InputStream?,
    ): BackupFileValidationResult {
        if (!displayName.isNullOrBlank() && !hasValidExtension(displayName)) {
            return BackupFileValidationResult.InvalidExtension(displayName)
        }

        return try {
            val stream = openInputStream() ?: return BackupFileValidationResult.Unreadable
            stream.use { input ->
                val header = ByteArray(BackupCrypto.MAGIC_LENGTH)
                var totalRead = 0
                while (totalRead < header.size) {
                    val read = input.read(header, totalRead, header.size - totalRead)
                    if (read == -1) break
                    totalRead += read
                }
                if (BackupCrypto.hasValidMagic(header, totalRead)) {
                    BackupFileValidationResult.Valid
                } else {
                    BackupFileValidationResult.InvalidMagicHeader
                }
            }
        } catch (_: IOException) {
            BackupFileValidationResult.Unreadable
        }
    }
}
