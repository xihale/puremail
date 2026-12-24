package top.xihale.puremail.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

internal data class AvatarHttpResponse(
    val statusCode: Int,
    val contentType: String? = null,
    val bodyBytes: ByteArray = ByteArray(0),
) {
    val isSuccess: Boolean get() = statusCode in 200..299

    fun bodyText(): String = bodyBytes.toString(Charsets.UTF_8)
}

internal interface AvatarNetworkClient {
    fun postForm(
        url: String,
        form: Map<String, String>,
    ): AvatarHttpResponse

    fun get(
        url: String,
        bearerToken: String? = null,
        maxBytes: Int = MAX_AVATAR_BYTES,
    ): AvatarHttpResponse

    fun head(url: String): AvatarHttpResponse

    companion object {
        const val MAX_AVATAR_BYTES = 2 * 1024 * 1024
    }
}

internal class HttpUrlConnectionAvatarClient(
    private val connectTimeoutMs: Int = 6_000,
    private val readTimeoutMs: Int = 8_000,
) : AvatarNetworkClient {
    override fun postForm(
        url: String,
        form: Map<String, String>,
    ): AvatarHttpResponse {
        val encoded =
            form.entries
                .joinToString("&") { (k, v) ->
                    "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
                }.toByteArray(Charsets.UTF_8)

        val conn =
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                doOutput = true
                instanceFollowRedirects = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", USER_AGENT)
            }
        return try {
            conn.outputStream.use { it.write(encoded) }
            readResponse(conn, maxBytes = 256 * 1024)
        } finally {
            conn.disconnect()
        }
    }

    override fun get(
        url: String,
        bearerToken: String?,
        maxBytes: Int,
    ): AvatarHttpResponse {
        val conn =
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = true
                if (!bearerToken.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $bearerToken")
                }
                setRequestProperty("User-Agent", USER_AGENT)
            }
        return try {
            readResponse(conn, maxBytes = maxBytes)
        } finally {
            conn.disconnect()
        }
    }

    override fun head(url: String): AvatarHttpResponse {
        val conn =
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
            }
        return try {
            val code = conn.responseCode
            AvatarHttpResponse(
                statusCode = code,
                contentType = conn.contentType,
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun readResponse(
        conn: HttpURLConnection,
        maxBytes: Int,
    ): AvatarHttpResponse {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val bytes =
            if (stream != null) {
                stream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > maxBytes) {
                            return AvatarHttpResponse(statusCode = 413, contentType = conn.contentType)
                        }
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
            } else {
                ByteArray(0)
            }
        return AvatarHttpResponse(
            statusCode = code,
            contentType = conn.contentType,
            bodyBytes = bytes,
        )
    }

    private companion object {
        const val USER_AGENT = "PureMail/1.0"
    }
}

/**
 * Fetches and caches cloud profile avatars for connected email accounts:
 * - Google OAuth: OIDC `id_token` `picture` claim or Google UserInfo `picture`
 * - Microsoft OAuth: Microsoft Graph `/v1.0/me/photo/$value` saved locally
 * - Numeric QQ Mail (`123456@qq.com` / `@vip.qq.com`): QQ official avatar CDN
 * - Universal fallback: Gravatar (SHA-256) then Cravatar (MD5) with `d=404`
 */
class AccountAvatarRepository internal constructor(
    private val cacheDir: File?,
    private val secretStore: SecretStore,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val client: AvatarNetworkClient = HttpUrlConnectionAvatarClient(),
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    constructor(
        cacheDir: File,
        secretStore: SecretStore,
        scope: CoroutineScope,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(
        cacheDir = cacheDir,
        secretStore = secretStore,
        scope = scope,
        ioDispatcher = ioDispatcher,
        client = HttpUrlConnectionAvatarClient(),
    )

    private val _avatars = MutableStateFlow<Map<String, String>>(emptyMap())
    val avatars: StateFlow<Map<String, String>> = _avatars.asStateFlow()

    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    /**
     * Loads any previously cached cloud avatar URLs / local files from disk immediately
     * so account avatars appear without waiting for network or OAuth token exchange.
     */
    suspend fun loadCached(accounts: List<Account>) =
        withContext(ioDispatcher) {
            val dir = avatarCacheDir() ?: return@withContext
            val loaded =
                buildMap {
                    for (account in accounts) {
                        readCachedAvatar(dir, account.id)?.let { put(account.id, it) }
                    }
                }
            if (loaded.isNotEmpty()) {
                _avatars.update { current -> current + loaded }
            }
        }

    /**
     * Launches background cloud avatar resolution for any account whose cache is missing or stale.
     */
    fun refreshInBackground(
        accounts: List<Account>,
        force: Boolean = false,
    ) {
        if (accounts.isEmpty()) return
        scope.launch(ioDispatcher) {
            refreshAccounts(accounts, force = force)
        }
    }

    suspend fun refreshAccounts(
        accounts: List<Account>,
        force: Boolean = false,
    ) = withContext(ioDispatcher) {
        if (accounts.isEmpty()) return@withContext
        val dir = avatarCacheDir()
        if (dir != null) {
            loadCached(accounts)
        }
        coroutineScope {
            accounts
                .map { account ->
                    async {
                        if (!inFlight.add(account.id)) return@async
                        try {
                            if (!force && dir != null && isCacheFresh(dir, account.id)) {
                                return@async
                            }
                            val resolved = resolveCloudAvatar(account, dir)
                            if (resolved != null) {
                                _avatars.update { it + (account.id to resolved) }
                            } else if (dir != null) {
                                writeMissMarker(dir, account.id)
                            }
                        } finally {
                            inFlight.remove(account.id)
                        }
                    }
                }.awaitAll()
        }
    }

    fun removeAccount(accountId: String) {
        _avatars.update { it - accountId }
        scope.launch(ioDispatcher) {
            val dir = avatarCacheDir() ?: return@launch
            val key = fileKey(accountId)
            File(dir, "$key.img").delete()
            File(dir, "$key.url").delete()
            File(dir, "$key.miss").delete()
        }
    }

    suspend fun clearAllCache(): Long =
        withContext(ioDispatcher) {
            _avatars.value = emptyMap()
            val dir = avatarCacheDir() ?: return@withContext 0L
            var freed = 0L
            dir.listFiles()?.forEach { file ->
                freed += file.length()
                file.delete()
            }
            freed
        }

    internal fun resolveCloudAvatar(
        account: Account,
        dir: File?,
    ): String? {
        // 1. Provider-native cloud profile photo
        val providerResult =
            when (account.authentication) {
                Authentication.GOOGLE -> fetchGoogleAvatarUrl(account)
                Authentication.MICROSOFT -> fetchMicrosoftAvatar(account, dir)
                Authentication.PASSWORD, Authentication.SERVER -> null
            }
        if (providerResult != null) {
            if (!providerResult.startsWith("file:")) {
                dir?.let { writeUrlCache(it, account.id, providerResult) }
            }
            return providerResult
        }

        // 2. Numeric QQ Mail official avatar CDN
        val qqUrl = fetchNumericQqAvatarUrl(account.email)
        if (qqUrl != null) {
            dir?.let { writeUrlCache(it, account.id, qqUrl) }
            return qqUrl
        }

        // 3. Gravatar (SHA-256)
        val gravatarUrl = probeGravatarUrl(account.email)
        if (gravatarUrl != null) {
            dir?.let { writeUrlCache(it, account.id, gravatarUrl) }
            return gravatarUrl
        }

        // 4. Cravatar (MD5 mirror with QQ & Gravatar support)
        val cravatarUrl = probeCravatarUrl(account.email)
        if (cravatarUrl != null) {
            dir?.let { writeUrlCache(it, account.id, cravatarUrl) }
            return cravatarUrl
        }

        return null
    }

    private fun fetchGoogleAvatarUrl(account: Account): String? {
        val refreshToken =
            secretStore.getAccountSecret(account.id)?.takeIf { it.isNotBlank() }
                ?: return null
        val tokenResp =
            runCatching {
                client.postForm(
                    url = GOOGLE_TOKEN_URL,
                    form =
                        mapOf(
                            "grant_type" to "refresh_token",
                            "client_id" to GOOGLE_ANDROID_CLIENT_ID,
                            "refresh_token" to refreshToken,
                        ),
                )
            }.getOrNull() ?: return null

        if (!tokenResp.isSuccess) return null
        val json = parseJsonObject(tokenResp.bodyText()) ?: return null

        val idTokenPicture =
            json["id_token"]
                ?.jsonPrimitive
                ?.contentOrNull
                ?.let(::extractPictureFromJwt)
        if (!idTokenPicture.isNullOrBlank()) {
            return normalizeGooglePhotoUrl(idTokenPicture)
        }

        val accessToken =
            json["access_token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return null
        val userInfoResp =
            runCatching {
                client.get(url = GOOGLE_USERINFO_URL, bearerToken = accessToken, maxBytes = 64 * 1024)
            }.getOrNull() ?: return null
        if (!userInfoResp.isSuccess) return null

        val userInfoJson = parseJsonObject(userInfoResp.bodyText()) ?: return null
        val picture =
            userInfoJson["picture"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return null
        return normalizeGooglePhotoUrl(picture)
    }

    private fun fetchMicrosoftAvatar(
        account: Account,
        dir: File?,
    ): String? {
        if (dir == null) return null
        val refreshToken =
            secretStore.getAccountSecret(account.id)?.takeIf { it.isNotBlank() }
                ?: return null
        // Deliberately omit `offline_access` so Microsoft issues an access token without
        // rotating the refresh token managed by the Rust sync core.
        val tokenResp =
            runCatching {
                client.postForm(
                    url = MICROSOFT_TOKEN_URL,
                    form =
                        mapOf(
                            "grant_type" to "refresh_token",
                            "client_id" to MICROSOFT_CLIENT_ID,
                            "refresh_token" to refreshToken,
                            "scope" to MICROSOFT_GRAPH_PHOTO_SCOPE,
                        ),
                )
            }.getOrNull() ?: return null

        if (!tokenResp.isSuccess) return null
        val json = parseJsonObject(tokenResp.bodyText()) ?: return null
        val accessToken =
            json["access_token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return null

        val photoResp =
            runCatching {
                client.get(url = MICROSOFT_GRAPH_PHOTO_URL, bearerToken = accessToken)
            }.getOrNull() ?: return null
        if (!photoResp.isSuccess || photoResp.bodyBytes.isEmpty()) return null

        val key = fileKey(account.id)
        val tmpFile = File(dir, "$key.img.tmp")
        val targetFile = File(dir, "$key.img")
        return runCatching {
            tmpFile.writeBytes(photoResp.bodyBytes)
            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                targetFile.writeBytes(photoResp.bodyBytes)
                tmpFile.delete()
            }
            File(dir, "$key.url").delete()
            File(dir, "$key.miss").delete()
            targetFile.toURI().toString()
        }.getOrNull()
    }

    private fun fetchNumericQqAvatarUrl(email: String): String? {
        val qq = extractNumericQq(email) ?: return null
        val url = "https://q1.qlogo.cn/g?b=qq&nk=$qq&s=640"
        val resp = runCatching { client.head(url) }.getOrNull() ?: return null
        val isImage = resp.contentType?.lowercase()?.startsWith("image/") == true
        return if (resp.isSuccess && isImage) url else null
    }

    private fun probeGravatarUrl(email: String): String? {
        val normalized = email.trim().lowercase()
        if (!normalized.contains("@")) return null
        val url = "https://www.gravatar.com/avatar/${sha256Hex(normalized)}?d=404&s=192"
        val resp = runCatching { client.head(url) }.getOrNull() ?: return null
        return if (resp.isSuccess) url else null
    }

    private fun probeCravatarUrl(email: String): String? {
        val normalized = email.trim().lowercase()
        if (!normalized.contains("@")) return null
        val url = "https://cravatar.cn/avatar/${md5Hex(normalized)}?d=404&s=192"
        val resp = runCatching { client.head(url) }.getOrNull() ?: return null
        return if (resp.isSuccess) url else null
    }

    private fun avatarCacheDir(): File? {
        val base = cacheDir ?: return null
        val dir = File(base, "account-avatars")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    private fun readCachedAvatar(
        dir: File,
        accountId: String,
    ): String? {
        val key = fileKey(accountId)
        val imgFile = File(dir, "$key.img")
        if (imgFile.isFile && imgFile.length() > 0L) {
            return imgFile.toURI().toString()
        }
        val urlFile = File(dir, "$key.url")
        if (urlFile.isFile) {
            val url = runCatching { urlFile.readText(Charsets.UTF_8).trim() }.getOrNull()
            if (!url.isNullOrBlank()) return url
        }
        return null
    }

    private fun isCacheFresh(
        dir: File,
        accountId: String,
    ): Boolean {
        val now = nowMillis()
        val key = fileKey(accountId)
        val imgFile = File(dir, "$key.img")
        if (imgFile.isFile && imgFile.length() > 0L && now - imgFile.lastModified() < CACHE_TTL_MS) {
            return true
        }
        val urlFile = File(dir, "$key.url")
        if (urlFile.isFile && urlFile.length() > 0L && now - urlFile.lastModified() < CACHE_TTL_MS) {
            return true
        }
        val missFile = File(dir, "$key.miss")
        if (missFile.isFile && now - missFile.lastModified() < MISS_TTL_MS) {
            return true
        }
        return false
    }

    private fun writeUrlCache(
        dir: File,
        accountId: String,
        url: String,
    ) {
        val key = fileKey(accountId)
        runCatching {
            File(dir, "$key.url").writeText(url, Charsets.UTF_8)
            File(dir, "$key.img").delete()
            File(dir, "$key.miss").delete()
        }
    }

    private fun writeMissMarker(
        dir: File,
        accountId: String,
    ) {
        val key = fileKey(accountId)
        runCatching {
            val missFile = File(dir, "$key.miss")
            missFile.writeText("", Charsets.UTF_8)
            missFile.setLastModified(nowMillis())
        }
    }

    companion object {
        private const val GOOGLE_TOKEN_URL = "https://oauth2.googleapis.com/token"
        private const val GOOGLE_USERINFO_URL = "https://openidconnect.googleapis.com/v1/userinfo"
        private const val GOOGLE_ANDROID_CLIENT_ID =
            "894628345620-57teil6uf23hnhek3in2g82b19b9ieac.apps.googleusercontent.com"

        private const val MICROSOFT_TOKEN_URL =
            "https://login.microsoftonline.com/common/oauth2/v2.0/token"
        private const val MICROSOFT_CLIENT_ID = "37493326-2866-414d-bc1b-58b84101bac1"
        private const val MICROSOFT_GRAPH_PHOTO_SCOPE =
            "openid profile https://graph.microsoft.com/User.Read"
        private const val MICROSOFT_GRAPH_PHOTO_URL =
            "https://graph.microsoft.com/v1.0/me/photo/\$value"

        private const val CACHE_TTL_MS = 24L * 60L * 60L * 1000L
        private const val MISS_TTL_MS = 6L * 60L * 60L * 1000L

        private val NUMERIC_QQ_REGEX = Regex("^\\d{5,12}$")
        private val GOOGLE_SIZE_SUFFIX_REGEX = Regex("=s\\d+-c$")
        private val HEX_DIGITS =
            charArrayOf(
                '0',
                '1',
                '2',
                '3',
                '4',
                '5',
                '6',
                '7',
                '8',
                '9',
                'a',
                'b',
                'c',
                'd',
                'e',
                'f',
            )

        internal fun extractNumericQq(email: String): String? {
            val normalized = email.trim().lowercase()
            val atIndex = normalized.indexOf('@')
            if (atIndex <= 0) return null
            val local = normalized.substring(0, atIndex)
            val domain = normalized.substring(atIndex + 1)
            if (domain != "qq.com" && domain != "vip.qq.com") return null
            return local.takeIf { NUMERIC_QQ_REGEX.matches(it) }
        }

        internal fun normalizeGooglePhotoUrl(url: String): String {
            val trimmed = url.trim()
            return if (GOOGLE_SIZE_SUFFIX_REGEX.containsMatchIn(trimmed)) {
                GOOGLE_SIZE_SUFFIX_REGEX.replace(trimmed, "=s192-c")
            } else {
                trimmed
            }
        }

        internal fun extractPictureFromJwt(idToken: String): String? {
            val parts = idToken.split('.')
            if (parts.size < 2) return null
            val payloadBytes =
                runCatching {
                    decodeBase64Url(parts[1])
                }.getOrNull() ?: return null
            val json = parseJsonObject(payloadBytes.toString(Charsets.UTF_8)) ?: return null
            return json["picture"]?.jsonPrimitive?.contentOrNull?.takeIf {
                it.startsWith("https://") || it.startsWith("http://")
            }
        }

        private fun decodeBase64Url(segment: String): ByteArray {
            val padded =
                when (segment.length % 4) {
                    2 -> "$segment=="
                    3 -> "$segment="
                    else -> segment
                }
            return java.util.Base64
                .getUrlDecoder()
                .decode(padded)
        }

        private fun parseJsonObject(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()

        private fun fileKey(accountId: String): String = sha256Hex(accountId).take(32)

        private fun sha256Hex(input: String): String = hashHex("SHA-256", input)

        private fun md5Hex(input: String): String = hashHex("MD5", input)

        private fun hashHex(
            algorithm: String,
            input: String,
        ): String {
            val digest = MessageDigest.getInstance(algorithm).digest(input.toByteArray(Charsets.UTF_8))
            val chars = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                chars[i * 2] = HEX_DIGITS[v ushr 4]
                chars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
            }
            return String(chars)
        }
    }
}
