package top.xihale.puremail.push

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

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
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(512) }.orEmpty()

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
    }
}
