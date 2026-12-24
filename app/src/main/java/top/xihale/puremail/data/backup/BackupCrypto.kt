package top.xihale.puremail.data.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Arrays
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Typed exception raised during `.ombak` encryption or decryption.
 */
sealed class BackupCryptoException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    class InvalidPassphrase(
        cause: Throwable? = null,
    ) : BackupCryptoException("Incorrect passphrase or tampered backup file.", cause)

    class CorruptFile(
        detail: String,
        cause: Throwable? = null,
    ) : BackupCryptoException("Invalid or corrupted backup file: $detail", cause)

    class EmptyPassphrase : BackupCryptoException("Passphrase must not be empty.")
}

/**
 * Zero-dependency authenticated encryption for `.ombak` backup archives.
 *
 * Binary wire format:
 * ```
 * [6 bytes: ASCII "OMBAK1"][16 bytes: PBKDF2 salt][12 bytes: AES-GCM IV][N bytes: AES-256-GCM ciphertext + 16-byte tag]
 * ```
 * The plaintext payload is GZIP-compressed UTF-8 JSON. The 34-byte header (magic + salt + IV) is
 * bound as GCM Associated Authenticated Data (AAD).
 */
object BackupCrypto {
    private val MAGIC = "OMBAK1".toByteArray(Charsets.US_ASCII)
    const val MAGIC_LENGTH = 6
    private const val SALT_LENGTH = 16
    private const val IV_LENGTH = 12
    private const val HEADER_LENGTH = MAGIC_LENGTH + SALT_LENGTH + IV_LENGTH
    private const val GCM_TAG_BITS = 128
    private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
    private const val KEY_BITS = 256
    const val PBKDF2_ITERATIONS = 210_000
    const val MAX_ENCRYPTED_ARCHIVE_BYTES = 16 * 1024 * 1024
    const val MAX_DECOMPRESSED_BYTES = 32 * 1024 * 1024
    private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"

    private val secureRandom = SecureRandom()

    /**
     * Returns `true` if the first [MAGIC_LENGTH] bytes of [bytes] (within [length]) match the
     * `.ombak` format magic header (`OMBAK1`).
     */
    fun hasValidMagic(
        bytes: ByteArray,
        length: Int = bytes.size,
    ): Boolean {
        if (length < MAGIC.size || bytes.size < MAGIC.size) return false
        for (i in MAGIC.indices) {
            if (bytes[i] != MAGIC[i]) return false
        }
        return true
    }

    /**
     * Compresses [plaintext] with GZIP and encrypts it with AES-256-GCM using a key derived from
     * [passphrase] via PBKDF2-HMAC-SHA256 (210,000 iterations).
     *
     * Note: [passphrase] is zeroized in a `finally` block after key derivation.
     */
    fun encrypt(
        plaintext: ByteArray,
        passphrase: CharArray,
    ): ByteArray {
        if (passphrase.isEmpty()) {
            throw BackupCryptoException.EmptyPassphrase()
        }

        val salt = ByteArray(SALT_LENGTH).also(secureRandom::nextBytes)
        val iv = ByteArray(IV_LENGTH).also(secureRandom::nextBytes)
        val header = ByteArray(HEADER_LENGTH)
        System.arraycopy(MAGIC, 0, header, 0, MAGIC.size)
        System.arraycopy(salt, 0, header, MAGIC.size, SALT_LENGTH)
        System.arraycopy(iv, 0, header, MAGIC.size + SALT_LENGTH, IV_LENGTH)

        var keyBytes: ByteArray? = null
        var compressed: ByteArray? = null
        try {
            keyBytes = deriveKey(passphrase, salt)
            compressed = gzipCompress(plaintext)

            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv),
            )
            cipher.updateAAD(header)
            val ciphertext = cipher.doFinal(compressed)

            val output = ByteArray(header.size + ciphertext.size)
            System.arraycopy(header, 0, output, 0, header.size)
            System.arraycopy(ciphertext, 0, output, header.size, ciphertext.size)
            return output
        } catch (e: BackupCryptoException) {
            throw e
        } catch (e: GeneralSecurityException) {
            throw BackupCryptoException.CorruptFile("encryption failure", e)
        } finally {
            Arrays.fill(passphrase, '\u0000')
            keyBytes?.let { Arrays.fill(it, 0) }
            compressed?.let { Arrays.fill(it, 0) }
        }
    }

    /**
     * Decrypts and GZIP-decompresses an `.ombak` archive using [passphrase].
     *
     * Note: [passphrase] is zeroized in a `finally` block after key derivation.
     */
    fun decrypt(
        archive: ByteArray,
        passphrase: CharArray,
    ): ByteArray {
        if (passphrase.isEmpty()) {
            Arrays.fill(passphrase, '\u0000')
            throw BackupCryptoException.EmptyPassphrase()
        }
        if (archive.size < HEADER_LENGTH + GCM_TAG_BYTES) {
            Arrays.fill(passphrase, '\u0000')
            throw BackupCryptoException.CorruptFile("file is too short")
        }
        if (archive.size > MAX_ENCRYPTED_ARCHIVE_BYTES) {
            Arrays.fill(passphrase, '\u0000')
            throw BackupCryptoException.CorruptFile("backup archive exceeds maximum allowed size")
        }

        val magicSlice = archive.copyOfRange(0, MAGIC.size)
        if (!magicSlice.contentEquals(MAGIC)) {
            Arrays.fill(passphrase, '\u0000')
            throw BackupCryptoException.CorruptFile("unrecognized file header")
        }

        val header = archive.copyOfRange(0, HEADER_LENGTH)
        val salt = archive.copyOfRange(MAGIC.size, MAGIC.size + SALT_LENGTH)
        val iv = archive.copyOfRange(MAGIC.size + SALT_LENGTH, HEADER_LENGTH)
        val ciphertext = archive.copyOfRange(HEADER_LENGTH, archive.size)

        var keyBytes: ByteArray? = null
        var compressed: ByteArray? = null
        try {
            keyBytes = deriveKey(passphrase, salt)
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv),
            )
            cipher.updateAAD(header)
            compressed = cipher.doFinal(ciphertext)
            return gzipDecompress(compressed)
        } catch (e: AEADBadTagException) {
            throw BackupCryptoException.InvalidPassphrase(e)
        } catch (e: BackupCryptoException) {
            throw e
        } catch (e: Exception) {
            throw BackupCryptoException.CorruptFile(e.message ?: "decryption failed", e)
        } finally {
            Arrays.fill(passphrase, '\u0000')
            keyBytes?.let { Arrays.fill(it, 0) }
            compressed?.let { Arrays.fill(it, 0) }
        }
    }

    private fun deriveKey(
        passphrase: CharArray,
        salt: ByteArray,
    ): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, PBKDF2_ITERATIONS, KEY_BITS)
        try {
            val factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
            return factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun gzipCompress(data: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream(data.size)
        GZIPOutputStream(baos).use { gzip ->
            gzip.write(data)
        }
        return baos.toByteArray()
    }

    internal fun gzipDecompress(
        data: ByteArray,
        maxBytes: Int = MAX_DECOMPRESSED_BYTES,
    ): ByteArray =
        GZIPInputStream(ByteArrayInputStream(data)).use { gzip ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val read = gzip.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    throw BackupCryptoException.CorruptFile(
                        "decompressed backup exceeds maximum allowed size ($maxBytes bytes)",
                    )
                }
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        }
}
