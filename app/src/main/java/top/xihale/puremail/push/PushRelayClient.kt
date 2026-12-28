package top.xihale.puremail.push

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import top.xihale.puremail.BuildConfig
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Security
import top.xihale.puremail.data.SecretStore
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import javax.net.ssl.SSLException

/**
 * Health summary returned by `GET /healthz` on a multi-user `puremail-pushd` server.
 */
@Serializable
data class RelayHealthInfo(
    val status: String = "",
    val service: String = "",
    val user: String = "",
    @SerialName("registered_devices")
    val registeredDevices: Int = 0,
    @SerialName("active_watchers")
    val activeWatchers: Int = 0,
)

/**
 * IMAP account credential payload synced to the user's own self-hosted push relay.
 */
@Serializable
data class PushRelayAccountPayload(
    val id: String,
    val email: String,
    @SerialName("imap_host")
    val imapHost: String,
    @SerialName("imap_port")
    val imapPort: Int,
    @SerialName("imap_tls")
    val imapTls: String,
    val username: String,
    val password: String,
) {
    override fun toString(): String =
        "PushRelayAccountPayload(id=$id, email=$email, imapHost=$imapHost, " +
            "imapPort=$imapPort, imapTls=$imapTls, username=$username, password=[REDACTED])"
}

/**
 * Outcome of an HTTP request against a user's self-hosted Push Relay server.
 */
sealed class PushRelayResult {
    data class Success(
        val statusCode: Int,
        val body: String = "",
    ) : PushRelayResult()

    data class Failure(
        val reason: FailureReason,
        val statusCode: Int = 0,
        val detail: String = "",
    ) : PushRelayResult()

    enum class FailureReason {
        INVALID_URL,
        UNAUTHORIZED,
        HTTP_ERROR,
        NETWORK_ERROR,
        TIMEOUT,
        TLS_ERROR,
        UNEXPECTED_ERROR,
    }
}

/**
 * Outcome of cleaning up credentials and device registration on an old relay server
 * before disabling Push Relay or switching to a different server URL.
 */
data class PushRelayCleanupResult(
    val accountsCleared: Boolean,
    val deviceUnregistered: Boolean,
    val failure: PushRelayResult.Failure? = null,
) {
    val isSuccess: Boolean get() = accountsCleared && deviceUnregistered
}

/**
 * Lightweight, zero-dependency HTTP client (`HttpURLConnection`) for communicating with a
 * self-hosted PureMail Push Relay (`puremail-pushd`).
 *
 * Enforces HTTPS for all remote servers while allowing plain HTTP exclusively for local
 * loopback/emulator development hosts (`localhost`, `127.0.0.1`, `10.0.2.2`, `::1`).
 */
class PushRelayClient(
    private val connectTimeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_TIMEOUT_MS,
) {
    @Serializable
    private data class RegisterRequest(
        val endpoint: String,
        val mode: String,
        @SerialName("wakeup_key")
        val wakeupKey: String? = null,
    )

    @Serializable
    private data class UnregisterRequest(
        val endpoint: String,
    )

    @Serializable
    private data class SyncAccountsRequest(
        val accounts: List<PushRelayAccountPayload>,
    )

    private val json =
        Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

    /**
     * Checks reachability and authentication against `GET /healthz`.
     */
    suspend fun testConnection(
        serverUrl: String,
        token: String,
    ): PushRelayResult =
        withContext(Dispatchers.IO) {
            val baseUrl =
                validateServerUrl(serverUrl)
                    ?: return@withContext PushRelayResult.Failure(
                        reason = PushRelayResult.FailureReason.INVALID_URL,
                        detail = "Server URL must use HTTPS (or http://localhost for local dev).",
                    )
            executeRequest(
                method = "GET",
                urlString = "$baseUrl/healthz",
                token = token,
                jsonBody = null,
            )
        }

    /**
     * Registers a UnifiedPush or webhook device endpoint via `POST /v1/devices/register`.
     */
    suspend fun registerDevice(
        serverUrl: String,
        token: String,
        endpoint: String,
        mode: PushTransportMode = PushTransportMode.UNIFIED_PUSH,
        wakeupKey: String? = null,
    ): PushRelayResult =
        withContext(Dispatchers.IO) {
            val baseUrl =
                validateServerUrl(serverUrl)
                    ?: return@withContext PushRelayResult.Failure(
                        reason = PushRelayResult.FailureReason.INVALID_URL,
                        detail = "Server URL must use HTTPS (or http://localhost for local dev).",
                    )
            val body =
                json.encodeToString(
                    RegisterRequest(
                        endpoint = endpoint.trim(),
                        mode = mode.name.lowercase(),
                        wakeupKey = wakeupKey?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
                    ),
                )
            executeRequest(
                method = "POST",
                urlString = "$baseUrl/v1/devices/register",
                token = token,
                jsonBody = body,
            )
        }

    /**
     * Unregisters a previously registered device endpoint via `POST /v1/devices/unregister`.
     */
    suspend fun unregisterDevice(
        serverUrl: String,
        token: String,
        endpoint: String,
    ): PushRelayResult =
        withContext(Dispatchers.IO) {
            val baseUrl =
                validateServerUrl(serverUrl)
                    ?: return@withContext PushRelayResult.Failure(
                        reason = PushRelayResult.FailureReason.INVALID_URL,
                        detail = "Server URL must use HTTPS (or http://localhost for local dev).",
                    )
            val body = json.encodeToString(UnregisterRequest(endpoint = endpoint.trim()))
            executeRequest(
                method = "POST",
                urlString = "$baseUrl/v1/devices/unregister",
                token = token,
                jsonBody = body,
            )
        }

    /**
     * Syncs password-based IMAP accounts to `POST /v1/accounts/sync` on the user's self-hosted relay.
     */
    suspend fun syncAccounts(
        serverUrl: String,
        token: String,
        accounts: List<PushRelayAccountPayload>,
    ): PushRelayResult =
        withContext(Dispatchers.IO) {
            val baseUrl =
                validateServerUrl(serverUrl)
                    ?: return@withContext PushRelayResult.Failure(
                        reason = PushRelayResult.FailureReason.INVALID_URL,
                        detail = "Server URL must use HTTPS (or http://localhost for local dev).",
                    )
            val body = json.encodeToString(SyncAccountsRequest(accounts = accounts))
            executeRequest(
                method = "POST",
                urlString = "$baseUrl/v1/accounts/sync",
                token = token,
                jsonBody = body,
            )
        }

    /**
     * Removes all synced IMAP accounts and stops IDLE watchers for the authenticated user via `DELETE /v1/accounts`.
     */
    suspend fun clearAccounts(
        serverUrl: String,
        token: String,
    ): PushRelayResult =
        withContext(Dispatchers.IO) {
            val baseUrl =
                validateServerUrl(serverUrl)
                    ?: return@withContext PushRelayResult.Failure(
                        reason = PushRelayResult.FailureReason.INVALID_URL,
                        detail = "Server URL must use HTTPS (or http://localhost for local dev).",
                    )
            executeRequest(
                method = "DELETE",
                urlString = "$baseUrl/v1/accounts",
                token = token,
                jsonBody = null,
            )
        }

    /**
     * Attempts to remove synced accounts and unregister any UnifiedPush endpoint from an old
     * relay server before local credentials/URL are overwritten or cleared.
     */
    suspend fun cleanupOldServer(
        oldServerUrl: String,
        oldToken: String,
        unifiedPushEndpoint: String = "",
    ): PushRelayCleanupResult {
        val clearRes = clearAccounts(oldServerUrl, oldToken)
        val accountsCleared = clearRes is PushRelayResult.Success
        var firstFailure = clearRes as? PushRelayResult.Failure

        val deviceUnregistered =
            if (unifiedPushEndpoint.isNotBlank()) {
                val unregRes = unregisterDevice(oldServerUrl, oldToken, unifiedPushEndpoint)
                if (unregRes is PushRelayResult.Failure && firstFailure == null) {
                    firstFailure = unregRes
                }
                unregRes is PushRelayResult.Success
            } else {
                true
            }

        return PushRelayCleanupResult(
            accountsCleared = accountsCleared,
            deviceUnregistered = deviceUnregistered,
            failure = firstFailure,
        )
    }

    private fun executeRequest(
        method: String,
        urlString: String,
        token: String,
        jsonBody: String?,
    ): PushRelayResult {
        var connection: HttpURLConnection? = null
        return try {
            connection =
                (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    connectTimeout = connectTimeoutMs
                    readTimeout = readTimeoutMs
                    instanceFollowRedirects = false
                    setRequestProperty("Accept", "application/json")
                    if (token.isNotBlank()) {
                        setRequestProperty("Authorization", "Bearer ${token.trim()}")
                    }
                    if (jsonBody != null) {
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    }
                }

            if (jsonBody != null) {
                connection.outputStream.use { out ->
                    out.write(jsonBody.toByteArray(Charsets.UTF_8))
                }
            }

            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.use { readBoundedUtf8(it, MAX_RESPONSE_BYTES) }.orEmpty()

            when {
                code in 200..299 -> {
                    PushRelayResult.Success(statusCode = code, body = body)
                }

                code == 401 || code == 403 -> {
                    PushRelayResult.Failure(
                        reason = PushRelayResult.FailureReason.UNAUTHORIZED,
                        statusCode = code,
                        detail = body.take(MAX_ERROR_DETAIL_CHARS).ifBlank { "HTTP $code" },
                    )
                }

                else -> {
                    PushRelayResult.Failure(
                        reason = PushRelayResult.FailureReason.HTTP_ERROR,
                        statusCode = code,
                        detail = body.take(MAX_ERROR_DETAIL_CHARS).ifBlank { "HTTP $code" },
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            classifyFailure(e)
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 8_000
        internal const val MAX_RESPONSE_BYTES = 64 * 1024
        private const val MAX_ERROR_DETAIL_CHARS = 2048
        private val LOCAL_DEV_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2", "::1", "[::1]")
        private val lenientJson =
            Json {
                ignoreUnknownKeys = true
                isLenient = true
            }

        /**
         * Classifies a client exception into a typed [PushRelayResult.Failure], keeping raw
         * exception text strictly in [PushRelayResult.Failure.detail] for diagnostic use only.
         */
        internal fun classifyFailure(error: Throwable): PushRelayResult.Failure {
            val reason =
                when {
                    error is SocketTimeoutException || error.cause is SocketTimeoutException -> {
                        PushRelayResult.FailureReason.TIMEOUT
                    }

                    error is SSLException || error.cause is SSLException -> {
                        PushRelayResult.FailureReason.TLS_ERROR
                    }

                    error is IOException -> {
                        PushRelayResult.FailureReason.NETWORK_ERROR
                    }

                    else -> {
                        PushRelayResult.FailureReason.UNEXPECTED_ERROR
                    }
                }
            return PushRelayResult.Failure(
                reason = reason,
                detail = error.message.orEmpty(),
            )
        }

        /**
         * Reads at most [maxBytes] from [stream] and decodes as UTF-8 to prevent OOM DoS from
         * oversized responses returned by a malicious or misconfigured relay.
         */
        internal fun readBoundedUtf8(
            stream: InputStream,
            maxBytes: Int = MAX_RESPONSE_BYTES,
        ): String {
            if (maxBytes <= 0) return ""
            val out = ByteArrayOutputStream(minOf(maxBytes, 4096))
            val buffer = ByteArray(4096)
            var remaining = maxBytes
            while (remaining > 0) {
                val read = stream.read(buffer, 0, minOf(buffer.size, remaining))
                if (read <= 0) break
                out.write(buffer, 0, read)
                remaining -= read
            }
            return out.toString(Charsets.UTF_8.name())
        }

        /**
         * Validates and normalizes a push relay base URL (stripping trailing slashes).
         *
         * Returns `null` if the URL is malformed, missing a host, contains userinfo/query/fragment,
         * or uses plain `http://` (cleartext `http://` for local loopback/emulator hosts is ONLY
         * permitted when [allowLocalHttp] is true, which defaults to [BuildConfig.DEBUG]).
         */
        fun validateServerUrl(
            rawUrl: String,
            allowLocalHttp: Boolean = BuildConfig.DEBUG,
        ): String? {
            val trimmed = rawUrl.trim().trimEnd('/')
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
            val allowedScheme =
                when (scheme) {
                    "https" -> true
                    "http" -> allowLocalHttp && host in LOCAL_DEV_HOSTS
                    else -> false
                }
            if (!allowedScheme) return null
            if (!uri.rawUserInfo.isNullOrEmpty()) return null
            if (!uri.rawQuery.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()) return null
            return trimmed
        }

        /**
         * Parses a `/healthz` JSON body into [RelayHealthInfo], or `null` if malformed.
         */
        fun parseHealthInfo(body: String): RelayHealthInfo? {
            val trimmed = body.trim()
            if (!trimmed.startsWith("{")) return null
            return runCatching { lenientJson.decodeFromString<RelayHealthInfo>(trimmed) }.getOrNull()
        }

        /**
         * Builds [PushRelayAccountPayload] entries ONLY for password-based IMAP accounts that are
         * explicitly included in [optedInAccountIds] and have a stored credential in [secretStore].
         */
        fun buildAccountPayloads(
            accounts: List<Account>,
            secretStore: SecretStore,
            optedInAccountIds: Set<String>,
        ): List<PushRelayAccountPayload> {
            if (optedInAccountIds.isEmpty()) return emptyList()
            return accounts.mapNotNull { account ->
                if (account.id !in optedInAccountIds) return@mapNotNull null
                if (account.authentication != Authentication.PASSWORD) return@mapNotNull null
                val password =
                    secretStore.getAccountSecret(account.id)?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                val tlsMode =
                    when (account.imap.security) {
                        Security.TLS -> "tls"
                        Security.START_TLS -> "starttls"
                    }
                PushRelayAccountPayload(
                    id = account.id,
                    email = account.email,
                    imapHost = account.imap.host,
                    imapPort = account.imap.port,
                    imapTls = tlsMode,
                    username = account.username.ifBlank { account.email },
                    password = password,
                )
            }
        }
    }
}
