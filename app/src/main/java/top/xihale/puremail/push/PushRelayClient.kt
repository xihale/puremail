package top.xihale.puremail.push

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Security
import top.xihale.puremail.data.SecretStore
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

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
    data class Success(val statusCode: Int, val body: String = "") : PushRelayResult()
    data class Failure(val reason: FailureReason, val statusCode: Int = 0, val detail: String = "") : PushRelayResult()

    enum class FailureReason {
        INVALID_URL,
        UNAUTHORIZED,
        HTTP_ERROR,
        NETWORK_ERROR,
    }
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
    )

    @Serializable
    private data class UnregisterRequest(
        val endpoint: String,
    )

    @Serializable
    private data class SyncAccountsRequest(
        val accounts: List<PushRelayAccountPayload>,
    )

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    /**
     * Checks reachability and authentication against `GET /healthz`.
     */
    suspend fun testConnection(serverUrl: String, token: String): PushRelayResult =
        withContext(Dispatchers.IO) {
            val baseUrl = validateServerUrl(serverUrl)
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
    ): PushRelayResult = withContext(Dispatchers.IO) {
        val baseUrl = validateServerUrl(serverUrl)
            ?: return@withContext PushRelayResult.Failure(
                reason = PushRelayResult.FailureReason.INVALID_URL,
                detail = "Server URL must use HTTPS (or http://localhost for local dev).",
            )
        val body = json.encodeToString(
            RegisterRequest(
                endpoint = endpoint.trim(),
                mode = mode.name.lowercase(),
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
    ): PushRelayResult = withContext(Dispatchers.IO) {
        val baseUrl = validateServerUrl(serverUrl)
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
    ): PushRelayResult = withContext(Dispatchers.IO) {
        val baseUrl = validateServerUrl(serverUrl)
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
    ): PushRelayResult = withContext(Dispatchers.IO) {
        val baseUrl = validateServerUrl(serverUrl)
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

    private fun executeRequest(
        method: String,
        urlString: String,
        token: String,
        jsonBody: String?,
    ): PushRelayResult {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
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
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(2048) }.orEmpty()

            when {
                code in 200..299 -> PushRelayResult.Success(statusCode = code, body = body)
                code == 401 || code == 403 -> PushRelayResult.Failure(
                    reason = PushRelayResult.FailureReason.UNAUTHORIZED,
                    statusCode = code,
                    detail = body.ifBlank { "HTTP $code" },
                )
                else -> PushRelayResult.Failure(
                    reason = PushRelayResult.FailureReason.HTTP_ERROR,
                    statusCode = code,
                    detail = body.ifBlank { "HTTP $code" },
                )
            }
        } catch (e: IOException) {
            PushRelayResult.Failure(
                reason = PushRelayResult.FailureReason.NETWORK_ERROR,
                detail = e.message ?: "Connection failed",
            )
        } catch (e: Exception) {
            PushRelayResult.Failure(
                reason = PushRelayResult.FailureReason.NETWORK_ERROR,
                detail = e.message ?: "Unexpected error",
            )
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 8_000
        private val LOCAL_DEV_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2", "::1", "[::1]")
        private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

        /**
         * Validates and normalizes a push relay base URL (stripping trailing slashes).
         *
         * Returns `null` if the URL is malformed, missing a host, or uses plain `http://` for a
         * non-local host.
         */
        fun validateServerUrl(rawUrl: String): String? {
            val trimmed = rawUrl.trim().trimEnd('/')
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
            val allowedScheme = when (scheme) {
                "https" -> true
                "http" -> host in LOCAL_DEV_HOSTS
                else -> false
            }
            if (!allowedScheme) return null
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
         * Builds [PushRelayAccountPayload] entries for all password-based IMAP accounts that have
         * a stored credential in [secretStore].
         */
        fun buildAccountPayloads(
            accounts: List<Account>,
            secretStore: SecretStore,
        ): List<PushRelayAccountPayload> {
            return accounts.mapNotNull { account ->
                if (account.authentication != Authentication.PASSWORD) return@mapNotNull null
                val password = secretStore.getAccountSecret(account.id)?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val tlsMode = when (account.imap.security) {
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
