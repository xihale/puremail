package top.xihale.puremail.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.MailCoreException
import top.xihale.puremail.core.SyncErrorKind
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.data.backup.BackupCryptoException
import java.io.File
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory

class UserFacingErrorMapperTest {

    @Test
    fun `maps every MailCoreException subclass to a localized resource ID`() {
        val cases = listOf(
            MailCoreException.Network("tcp connect refused") to R.string.error_network,
            MailCoreException.Auth() to R.string.error_auth,
            MailCoreException.Server("IMAP NO temporary failure") to R.string.error_server,
            MailCoreException.Storage("SQLITE_FULL") to R.string.error_storage,
            MailCoreException.NotFound() to R.string.error_not_found,
            MailCoreException.InvalidInput("bad mailbox id") to R.string.error_invalid_input,
            MailCoreException.Cancelled() to R.string.error_cancelled,
            MailCoreException.AccountExists() to R.string.error_account_exists,
        )

        for ((exception, expectedRes) in cases) {
            val mapped = UserFacingErrorMapper.map(exception)
            assertEquals(
                "Unexpected resource ID for ${exception::class.simpleName}",
                expectedRes,
                mapped.messageRes,
            )
            assertTrue(
                "Primary formatArgs must not embed raw exception messages for ${exception::class.simpleName}",
                mapped.formatArgs.isEmpty(),
            )
        }
    }

    @Test
    fun `maps InvalidInput attachment size limit to dedicated attachments too large resource`() {
        val mapped = UserFacingErrorMapper.map(
            MailCoreException.InvalidInput("attachments exceed 26214400 bytes"),
        )
        assertEquals(R.string.error_attachments_too_large, mapped.messageRes)
        assertTrue(mapped.formatArgs.isEmpty())
        assertEquals("attachments exceed 26214400 bytes", mapped.diagnosticDetail)

        val generic = UserFacingErrorMapper.map(
            MailCoreException.InvalidInput("invalid recipient address"),
        )
        assertEquals(R.string.error_invalid_input, generic.messageRes)
    }

    @Test
    fun `maps IOException to localized IO error resource`() {
        val mapped = UserFacingErrorMapper.map(IOException("ENOENT: /data/file"))
        assertEquals(R.string.error_io, mapped.messageRes)
        assertTrue(mapped.formatArgs.isEmpty())
        assertEquals("ENOENT: /data/file", mapped.diagnosticDetail)
    }

    @Test
    fun `maps BackupCryptoException subclasses to localized backup error resources`() {
        assertEquals(
            R.string.backup_error_invalid_passphrase,
            UserFacingErrorMapper.map(BackupCryptoException.InvalidPassphrase()).messageRes,
        )
        assertEquals(
            R.string.backup_error_empty_passphrase,
            UserFacingErrorMapper.map(BackupCryptoException.EmptyPassphrase()).messageRes,
        )
        val corrupt = UserFacingErrorMapper.map(BackupCryptoException.CorruptFile("bad header"))
        assertEquals(R.string.backup_error_corrupt_file, corrupt.messageRes)
        assertTrue(corrupt.diagnosticDetail?.contains("bad header") == true)
    }

    @Test
    fun `maps unknown Throwable to default or custom fallback resource`() {
        val defaultMapped = UserFacingErrorMapper.map(IllegalStateException("raw internal state"))
        assertEquals(R.string.error_unknown, defaultMapped.messageRes)
        assertTrue(defaultMapped.formatArgs.isEmpty())

        val customMapped = UserFacingErrorMapper.map(
            error = RuntimeException("raw boom"),
            fallbackRes = R.string.backup_oauth_start_failed,
            fallbackArgs = listOf("alice@example.com"),
        )
        assertEquals(R.string.backup_oauth_start_failed, customMapped.messageRes)
        assertEquals(listOf("alice@example.com"), customMapped.formatArgs)
        assertEquals("raw boom", customMapped.diagnosticDetail)
    }

    @Test
    fun `maps every SyncErrorKind in SyncStatus Failed`() {
        assertEquals(
            R.string.error_network,
            UserFacingErrorMapper.mapSyncFailure(
                SyncStatus.Failed(SyncErrorKind.NETWORK, "network: dns lookup failed"),
            ).messageRes,
        )
        assertEquals(
            R.string.error_auth,
            UserFacingErrorMapper.mapSyncFailure(
                SyncStatus.Failed(SyncErrorKind.AUTH, "invalid credentials"),
            ).messageRes,
        )
        assertEquals(
            R.string.error_server,
            UserFacingErrorMapper.mapSyncFailure(
                SyncStatus.Failed(SyncErrorKind.SERVER, "server: 503 unavailable"),
            ).messageRes,
        )
    }

    @Test
    fun `sanitizeDiagnostic strips prefixes, multiline stack traces, and credentials`() {
        assertNull(UserFacingErrorMapper.sanitizeDiagnostic(null))
        assertNull(UserFacingErrorMapper.sanitizeDiagnostic("   \n  "))

        val stripped = UserFacingErrorMapper.sanitizeDiagnostic("network: connection reset\n\tat Foo.bar(Foo.kt:12)")
        assertEquals("connection reset", stripped)

        val redacted = UserFacingErrorMapper.sanitizeDiagnostic(
            "server: login failed password=supersecret Authorization: Bearer eyJhbGciOi.payload.sig token=abc123",
        )
        assertNotNull(redacted)
        assertFalse(redacted!!.contains("supersecret"))
        assertFalse(redacted.contains("eyJhbGciOi"))
        assertFalse(redacted.contains("abc123"))
        assertTrue(redacted.contains("[redacted]"))
    }

    @Test
    fun `en and zh strings xml maintain exact key and format specifier parity`() {
        val enFile = resolveStringsFile("values/strings.xml")
        val zhFile = resolveStringsFile("values-zh/strings.xml")

        val enStrings = parseStringResources(enFile)
        val zhStrings = parseStringResources(zhFile)

        val missingInZh = enStrings.keys - zhStrings.keys
        val extraInZh = zhStrings.keys - enStrings.keys
        assertEquals("Keys missing in values-zh/strings.xml", emptySet<String>(), missingInZh)
        assertEquals("Extra keys in values-zh/strings.xml", emptySet<String>(), extraInZh)

        val formatSpecifierRegex = Regex("""%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z]""")
        for ((key, enValue) in enStrings) {
            val zhValue = zhStrings.getValue(key)
            val enSpecs = formatSpecifierRegex.findAll(enValue).map { it.value }.sorted().toList()
            val zhSpecs = formatSpecifierRegex.findAll(zhValue).map { it.value }.sorted().toList()
            assertEquals("Format specifiers mismatch for key '$key'", enSpecs, zhSpecs)
        }
    }

    private fun resolveStringsFile(relativePath: String): File {
        val candidates = listOf(
            File("src/main/res/$relativePath"),
            File("app/src/main/res/$relativePath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
    }

    private fun parseStringResources(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val map = LinkedHashMap<String, String>(nodes.length)
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as org.w3c.dom.Element
            map[element.getAttribute("name")] = element.textContent
        }
        return map
    }
}
