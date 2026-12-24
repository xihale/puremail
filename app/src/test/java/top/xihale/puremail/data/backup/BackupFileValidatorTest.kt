package top.xihale.puremail.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

class BackupFileValidatorTest {
    @Test
    fun `valid ombak file with matching magic header passes validation`() {
        val encrypted = BackupCrypto.encrypt("{}".toByteArray(Charsets.UTF_8), "secret".toCharArray())

        val result =
            BackupFileValidator.validate("puremail-backup-20260417.ombak") {
                ByteArrayInputStream(encrypted)
            }

        assertEquals(BackupFileValidationResult.Valid, result)
    }

    @Test
    fun `ombak extension check is case-insensitive`() {
        val encrypted = BackupCrypto.encrypt("{}".toByteArray(Charsets.UTF_8), "secret".toCharArray())

        val result =
            BackupFileValidator.validate("BACKUP.OMBAK") {
                ByteArrayInputStream(encrypted)
            }

        assertEquals(BackupFileValidationResult.Valid, result)
    }

    @Test
    fun `wrong extensions are rejected without opening input stream`() {
        val wrongNames = listOf("notes.txt", "archive.zip", "photo.jpg", "backup.ombak.bak", "noextension")
        for (name in wrongNames) {
            var opened = false
            val result =
                BackupFileValidator.validate(name) {
                    opened = true
                    ByteArrayInputStream("OMBAK1payload".toByteArray(Charsets.US_ASCII))
                }
            assertFalse("Stream should not be opened for $name", opened)
            assertEquals(BackupFileValidationResult.InvalidExtension(name), result)
        }
    }

    @Test
    fun `ombak extension with invalid magic bytes is rejected`() {
        val invalidPayloads =
            listOf(
                "PK\u0003\u0004zipfile".toByteArray(Charsets.US_ASCII),
                "plain text file".toByteArray(Charsets.UTF_8),
                "OMBAK2future".toByteArray(Charsets.US_ASCII),
                "OMBA".toByteArray(Charsets.US_ASCII), // too short
                ByteArray(0), // empty file
            )

        for (payload in invalidPayloads) {
            val result =
                BackupFileValidator.validate("fake.ombak") {
                    ByteArrayInputStream(payload)
                }
            assertEquals(BackupFileValidationResult.InvalidMagicHeader, result)
        }
    }

    @Test
    fun `null or blank display name falls through to magic header check`() {
        val validBytes = BackupCrypto.encrypt("{}".toByteArray(Charsets.UTF_8), "pass".toCharArray())
        val invalidBytes = "not a backup".toByteArray(Charsets.UTF_8)

        assertEquals(
            BackupFileValidationResult.Valid,
            BackupFileValidator.validate(null) { ByteArrayInputStream(validBytes) },
        )
        assertEquals(
            BackupFileValidationResult.Valid,
            BackupFileValidator.validate("   ") { ByteArrayInputStream(validBytes) },
        )
        assertEquals(
            BackupFileValidationResult.InvalidMagicHeader,
            BackupFileValidator.validate(null) { ByteArrayInputStream(invalidBytes) },
        )
    }

    @Test
    fun `handles chunked reads and unreadable streams cleanly`() {
        val magicBytes = "OMBAK1rest-of-archive".toByteArray(Charsets.US_ASCII)
        // InputStream that returns 1 byte per read() call
        val chunkedStream =
            object : InputStream() {
                private var index = 0

                override fun read(): Int = if (index < magicBytes.size) magicBytes[index++].toInt() and 0xFF else -1

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int {
                    if (index >= magicBytes.size) return -1
                    b[off] = magicBytes[index++]
                    return 1
                }
            }

        assertEquals(
            BackupFileValidationResult.Valid,
            BackupFileValidator.validate("chunked.ombak") { chunkedStream },
        )

        assertEquals(
            BackupFileValidationResult.Unreadable,
            BackupFileValidator.validate("missing.ombak") { null },
        )

        assertEquals(
            BackupFileValidationResult.Unreadable,
            BackupFileValidator.validate("broken.ombak") { throw IOException("permission denied") },
        )
    }

    @Test
    fun `BackupCrypto hasValidMagic validates prefix accurately`() {
        assertTrue(BackupCrypto.hasValidMagic("OMBAK1123456".toByteArray(Charsets.US_ASCII)))
        assertFalse(BackupCrypto.hasValidMagic("OMBAK".toByteArray(Charsets.US_ASCII)))
        assertFalse(BackupCrypto.hasValidMagic("OMBAK1".toByteArray(Charsets.US_ASCII), length = 5))
        assertFalse(BackupCrypto.hasValidMagic("NOTBAK".toByteArray(Charsets.US_ASCII)))
    }
}
