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
import top.xihale.puremail.push.PushRelayResult
import java.io.File
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory

class UserFacingErrorMapperTest {
    @Test
    fun `maps every MailCoreException subclass to a localized resource ID`() {
        val cases =
            listOf(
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
        val mapped =
            UserFacingErrorMapper.map(
                MailCoreException.InvalidInput("attachments exceed 26214400 bytes"),
            )
        assertEquals(R.string.error_attachments_too_large, mapped.messageRes)
        assertTrue(mapped.formatArgs.isEmpty())
        assertEquals("attachments exceed 26214400 bytes", mapped.diagnosticDetail)

        val generic =
            UserFacingErrorMapper.map(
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

        val customMapped =
            UserFacingErrorMapper.map(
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
            UserFacingErrorMapper
                .mapSyncFailure(
                    SyncStatus.Failed(SyncErrorKind.NETWORK, "network: dns lookup failed"),
                ).messageRes,
        )
        assertEquals(
            R.string.error_auth,
            UserFacingErrorMapper
                .mapSyncFailure(
                    SyncStatus.Failed(SyncErrorKind.AUTH, "invalid credentials"),
                ).messageRes,
        )
        assertEquals(
            R.string.error_server,
            UserFacingErrorMapper
                .mapSyncFailure(
                    SyncStatus.Failed(SyncErrorKind.SERVER, "server: 503 unavailable"),
                ).messageRes,
        )
    }

    @Test
    fun `maps every PushRelayResult FailureReason without leaking raw detail into formatArgs`() {
        val rawDetail = "java.net.ConnectException: Failed to connect to /10.0.0.1:443 token=secret123"
        val expectedByReason =
            mapOf(
                PushRelayResult.FailureReason.INVALID_URL to R.string.settings_push_relay_status_invalid_url,
                PushRelayResult.FailureReason.UNAUTHORIZED to R.string.settings_push_relay_status_unauthorized,
                PushRelayResult.FailureReason.HTTP_ERROR to R.string.settings_push_relay_status_http_error,
                PushRelayResult.FailureReason.NETWORK_ERROR to R.string.settings_push_relay_status_network_error,
                PushRelayResult.FailureReason.TIMEOUT to R.string.settings_push_relay_status_timeout,
                PushRelayResult.FailureReason.TLS_ERROR to R.string.settings_push_relay_status_tls_error,
                PushRelayResult.FailureReason.UNEXPECTED_ERROR to R.string.settings_push_relay_status_unexpected_error,
            )
        assertEquals(PushRelayResult.FailureReason.entries.toSet(), expectedByReason.keys)

        for ((reason, expectedRes) in expectedByReason) {
            val statusCode = if (reason == PushRelayResult.FailureReason.UNAUTHORIZED) 401 else 502
            val mapped =
                UserFacingErrorMapper.mapPushRelayFailure(
                    PushRelayResult.Failure(
                        reason = reason,
                        statusCode = statusCode,
                        detail = rawDetail,
                    ),
                )
            assertEquals("Unexpected resource ID for $reason", expectedRes, mapped.messageRes)
            val expectedArgs =
                when (reason) {
                    PushRelayResult.FailureReason.UNAUTHORIZED,
                    PushRelayResult.FailureReason.HTTP_ERROR,
                    -> listOf(statusCode)

                    else -> emptyList()
                }
            assertEquals("formatArgs must never embed raw detail for $reason", expectedArgs, mapped.formatArgs)
            assertFalse(
                "formatArgs must not contain raw detail for $reason",
                mapped.formatArgs.any { it.toString().contains("ConnectException") || it.toString().contains("secret123") },
            )
            val diagnostic = mapped.diagnosticDetail
            assertNotNull(diagnostic)
            assertFalse("diagnosticDetail must redact tokens", diagnostic!!.contains("secret123"))
            assertTrue(diagnostic.contains("[redacted]"))
        }
    }

    @Test
    fun `maps outbox raw lastError strings to localized resource IDs without exposing raw text`() {
        val cases =
            listOf(
                null to R.string.outbox_error_send_failed,
                "   " to R.string.outbox_error_send_failed,
                "send interrupted while in progress" to R.string.outbox_error_send_interrupted,
                "network: tcp connect timed out" to R.string.error_network,
                "TLS handshake timeout" to R.string.error_network,
                "authentication failed" to R.string.error_auth,
                "535 5.7.8 Authentication credentials invalid" to R.string.error_auth,
                "invalid input: attachments exceed 26214400 bytes" to R.string.error_attachments_too_large,
                "invalid input: invalid recipient address" to R.string.error_invalid_input,
                "server: 550 5.1.1 user unknown" to R.string.error_server,
                "SMTP rejected recipient 554" to R.string.error_server,
                "storage: SQLITE_FULL" to R.string.error_storage,
                "not found" to R.string.error_not_found,
                "cancelled" to R.string.error_cancelled,
                "unreadable operation" to R.string.outbox_error_send_failed,
                "unexpected internal panic" to R.string.outbox_error_send_failed,
            )

        for ((rawError, expectedRes) in cases) {
            val mapped = UserFacingErrorMapper.mapOutboxError(rawError)
            assertEquals(
                "Unexpected resource ID for raw outbox error '$rawError'",
                expectedRes,
                mapped.messageRes,
            )
            assertTrue(
                "Primary formatArgs must stay empty for '$rawError'",
                mapped.formatArgs.isEmpty(),
            )
        }

        val redacted =
            UserFacingErrorMapper.mapOutboxError(
                "server: login failed password=topsecret token=xyz987",
            )
        assertEquals(R.string.error_server, redacted.messageRes)
        val redactedDetail = redacted.diagnosticDetail
        assertNotNull(redactedDetail)
        assertFalse(redactedDetail!!.contains("topsecret"))
        assertFalse(redactedDetail.contains("xyz987"))
        assertTrue(redactedDetail.contains("[redacted]"))
    }

    @Test
    fun `sanitizeDiagnostic strips prefixes, multiline stack traces, and credentials`() {
        assertNull(UserFacingErrorMapper.sanitizeDiagnostic(null))
        assertNull(UserFacingErrorMapper.sanitizeDiagnostic("   \n  "))

        val stripped = UserFacingErrorMapper.sanitizeDiagnostic("network: connection reset\n\tat Foo.bar(Foo.kt:12)")
        assertEquals("connection reset", stripped)

        val redacted =
            UserFacingErrorMapper.sanitizeDiagnostic(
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
            val enSpecs =
                formatSpecifierRegex
                    .findAll(enValue)
                    .map { it.value }
                    .sorted()
                    .toList()
            val zhSpecs =
                formatSpecifierRegex
                    .findAll(zhValue)
                    .map { it.value }
                    .sorted()
                    .toList()
            assertEquals("Format specifiers mismatch for key '$key'", enSpecs, zhSpecs)
        }

        val enPlurals = parsePluralResources(enFile)
        val zhPlurals = parsePluralResources(zhFile)

        val missingPluralsInZh = enPlurals.keys - zhPlurals.keys
        val extraPluralsInZh = zhPlurals.keys - enPlurals.keys
        assertEquals("Plurals missing in values-zh/strings.xml", emptySet<String>(), missingPluralsInZh)
        assertEquals("Extra plurals in values-zh/strings.xml", emptySet<String>(), extraPluralsInZh)

        for ((key, enItems) in enPlurals) {
            val zhItems = zhPlurals.getValue(key)
            val enOther = enItems["other"] ?: enItems.values.first()
            val zhOther = zhItems["other"] ?: zhItems.values.first()
            val enSpecs =
                formatSpecifierRegex
                    .findAll(enOther)
                    .map { it.value }
                    .sorted()
                    .toList()
            for ((quantity, enItemValue) in enItems) {
                val itemSpecs =
                    formatSpecifierRegex
                        .findAll(enItemValue)
                        .map { it.value }
                        .sorted()
                        .toList()
                assertEquals("EN plural '$key' quantity '$quantity' format specifiers mismatch", enSpecs, itemSpecs)
            }
            for ((quantity, zhItemValue) in zhItems) {
                val zhSpecs =
                    formatSpecifierRegex
                        .findAll(zhItemValue)
                        .map { it.value }
                        .sorted()
                        .toList()
                assertEquals("ZH plural '$key' quantity '$quantity' format specifiers mismatch", enSpecs, zhSpecs)
            }
            assertEquals(
                "Plurals format specifiers mismatch for key '$key'",
                enSpecs,
                formatSpecifierRegex
                    .findAll(zhOther)
                    .map { it.value }
                    .sorted()
                    .toList(),
            )
        }
    }

    @Test
    fun `user facing strings xml do not expose banned database engine jargon`() {
        val allowedTechnicalAttributionKeys = setOf("settings_about_oss_engine_detail")
        val bannedJargonRegex = Regex("""\b(sqlite|postgres|postgresql|mysql|rocksdb|leveldb)\b""", RegexOption.IGNORE_CASE)

        for (relativePath in listOf("values/strings.xml", "values-zh/strings.xml")) {
            val strings = parseStringResources(resolveStringsFile(relativePath))
            val violations =
                strings.entries
                    .filter { (key, value) ->
                        key !in allowedTechnicalAttributionKeys && bannedJargonRegex.containsMatchIn(value)
                    }.map { (key, value) -> "$relativePath:$key=\"$value\"" }
            assertEquals(
                "User-facing strings must not expose internal database engine names",
                emptyList<String>(),
                violations,
            )
        }
    }

    private fun resolveStringsFile(relativePath: String): File {
        val candidates =
            listOf(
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

    private fun parsePluralResources(file: File): Map<String, Map<String, String>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("plurals")
        val map = LinkedHashMap<String, Map<String, String>>(nodes.length)
        for (i in 0 until nodes.length) {
            val pluralElement = nodes.item(i) as org.w3c.dom.Element
            val itemNodes = pluralElement.getElementsByTagName("item")
            val items = LinkedHashMap<String, String>(itemNodes.length)
            for (j in 0 until itemNodes.length) {
                val itemElement = itemNodes.item(j) as org.w3c.dom.Element
                items[itemElement.getAttribute("quantity")] = itemElement.textContent
            }
            map[pluralElement.getAttribute("name")] = items
        }
        return map
    }
}
