package top.xihale.puremail.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted key-value storage for IMAP/SMTP passwords and OAuth tokens.
 * Uses Android Keystore AES-256-GCM in production and an in-memory map in JVM unit tests.
 */
interface SecretStore {
    fun get(key: String): String?

    fun put(
        key: String,
        value: String,
    )

    fun delete(key: String)

    fun clear()

    /**
     * Evicts any in-memory plaintext secret cache without deleting persisted secrets.
     * Implementations backed by encrypted storage transparently re-decrypt on demand.
     */
    fun clearCache() {}

    suspend fun getAsync(key: String): String? = withContext(Dispatchers.IO) { get(key) }

    suspend fun putAsync(
        key: String,
        value: String,
    ) = withContext(Dispatchers.IO) { put(key, value) }

    suspend fun deleteAsync(key: String) = withContext(Dispatchers.IO) { delete(key) }

    fun getAccountSecret(accountId: String): String? = get(accountId)

    fun putAccountSecret(
        accountId: String,
        secret: String,
    ) = put(accountId, secret)

    fun getSmtpSecret(accountId: String): String? = get(smtpKey(accountId))

    fun putSmtpSecret(
        accountId: String,
        secret: String,
    ) = put(smtpKey(accountId), secret)

    fun deleteAccountSecrets(accountId: String) {
        delete(accountId)
        delete(smtpKey(accountId))
    }

    fun getPushRelayToken(): String? = get(PUSH_RELAY_TOKEN_KEY)

    fun getUnifiedPushInstanceToken(): String? = get(UNIFIED_PUSH_INSTANCE_TOKEN_KEY)?.takeIf { it.isNotBlank() && it != FORBIDDEN_DEFAULT_UP_TOKEN }

    fun getOrCreateUnifiedPushInstanceToken(): String {
        getUnifiedPushInstanceToken()?.let { return it }
        val generated = generateRandomInstanceToken()
        put(UNIFIED_PUSH_INSTANCE_TOKEN_KEY, generated)
        return generated
    }

    fun getUnifiedPushWakeupKey(): String? =
        get(UNIFIED_PUSH_WAKEUP_KEY)
            ?.takeIf {
                it.length == 64 &&
                    it.all { ch ->
                        ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'
                    }
            }?.lowercase()

    fun getOrCreateUnifiedPushWakeupKey(): String {
        getUnifiedPushWakeupKey()?.let { return it }
        val generated = generateRandomInstanceToken()
        put(UNIFIED_PUSH_WAKEUP_KEY, generated)
        return generated
    }

    companion object {
        const val PUSH_RELAY_TOKEN_KEY = "push_relay_bearer_token"
        const val UNIFIED_PUSH_INSTANCE_TOKEN_KEY = "unified_push_instance_token"
        const val UNIFIED_PUSH_WAKEUP_KEY = "unified_push_wakeup_key"
        private const val FORBIDDEN_DEFAULT_UP_TOKEN = "puremail-default"
        private val secureRandom = SecureRandom()

        fun smtpKey(accountId: String): String = "$accountId-smtp"

        internal fun generateRandomInstanceToken(): String {
            val bytes = ByteArray(32)
            secureRandom.nextBytes(bytes)
            val hex = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                hex.append(Character.forDigit((b.toInt() shr 4) and 0xF, 16))
                hex.append(Character.forDigit(b.toInt() and 0xF, 16))
            }
            return hex.toString()
        }
    }
}

class AndroidKeystoreSecretStore(
    context: Context,
    private val prefsName: String = PREFS_NAME,
    private val keyAlias: String = KEY_ALIAS,
) : SecretStore {
    private val appContext = context.applicationContext

    // Lazy so constructing AndroidKeystoreSecretStore on the Main thread performs zero disk I/O.
    private val prefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    }

    // Lock-free in-memory cache of decrypted secrets (ABSENT marks known-missing keys).
    private val cache = ConcurrentHashMap<String, Any>()
    private val ioLock = Any()

    @Volatile
    private var cachedKey: SecretKey? = null

    override fun get(key: String): String? {
        cache[key]?.let { cached ->
            return if (cached === ABSENT) null else cached as String
        }
        return synchronized(ioLock) {
            cache[key]?.let { cached ->
                return@synchronized if (cached === ABSENT) null else cached as String
            }
            val encoded = prefs.getString(key, null)
            if (encoded == null) {
                cache[key] = ABSENT
                return@synchronized null
            }
            val decrypted =
                try {
                    val secretKey = getExistingSecretKey()
                    if (secretKey == null) {
                        Log.w(TAG, "Master key unavailable when reading secret; not caching as absent")
                        return@synchronized null
                    }
                    val aad = buildAad(keyAlias, key)
                    if (encoded.startsWith(AAD_PREFIX)) {
                        decryptEntry(
                            encoded = encoded,
                            secretKey = secretKey,
                            aad = aad,
                        ) ?: run {
                            Log.w(TAG, "Malformed encrypted payload for secret; not caching as absent")
                            return@synchronized null
                        }
                    } else {
                        val legacyPlaintext =
                            decryptLegacyEntry(
                                encoded = encoded,
                                secretKey = secretKey,
                            ) ?: run {
                                Log.w(TAG, "Malformed legacy encrypted payload for secret; not caching as absent")
                                return@synchronized null
                            }
                        val migrated =
                            encryptEntry(
                                plaintext = legacyPlaintext,
                                secretKey = secretKey,
                                aad = aad,
                            )
                        prefs.edit { putString(key, migrated) }
                        Log.i(TAG, "Migrated legacy v1 secret entry to v2 AAD format")
                        legacyPlaintext
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Keystore decryption failed; not caching as absent", e)
                    return@synchronized null
                }
            cache[key] = decrypted
            decrypted
        }
    }

    override fun put(
        key: String,
        value: String,
    ) {
        synchronized(ioLock) {
            val encoded =
                encryptEntry(
                    plaintext = value,
                    secretKey = getOrCreateSecretKey(),
                    aad = buildAad(keyAlias, key),
                )
            prefs.edit { putString(key, encoded) }
            cache[key] = value
        }
    }

    override fun delete(key: String) {
        synchronized(ioLock) {
            prefs.edit { remove(key) }
            cache[key] = ABSENT
        }
    }

    override fun clear() {
        synchronized(ioLock) {
            prefs.edit { clear() }
            cache.clear()
            cachedKey = null
        }
    }

    override fun clearCache() {
        synchronized(ioLock) {
            cache.clear()
            cachedKey = null
        }
    }

    private fun getExistingSecretKey(): SecretKey? {
        cachedKey?.let { return it }
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) {
            cachedKey = existing
        }
        return existing
    }

    private fun getOrCreateSecretKey(): SecretKey {
        getExistingSecretKey()?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec =
            KeyGenParameterSpec
                .Builder(
                    keyAlias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        generator.init(spec)
        return generator.generateKey().also { cachedKey = it }
    }

    companion object {
        private const val TAG = "AndroidKeystoreSecretStore"
        private val ABSENT = Any()
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "puremail_master_key"
        private const val PREFS_NAME = "puremail_secrets"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
        internal const val AAD_PREFIX = "v2:"

        internal fun buildAad(
            keyAlias: String,
            entryKey: String,
        ): ByteArray = "$keyAlias:$entryKey".toByteArray(Charsets.UTF_8)

        internal fun encryptEntry(
            plaintext: String,
            secretKey: SecretKey,
            aad: ByteArray,
            base64Encode: (ByteArray) -> String = { Base64.encodeToString(it, Base64.NO_WRAP) },
        ): String {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            cipher.updateAAD(aad)
            val iv = cipher.iv
            val cipherText = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val payload = ByteArray(iv.size + cipherText.size)
            System.arraycopy(iv, 0, payload, 0, iv.size)
            System.arraycopy(cipherText, 0, payload, iv.size, cipherText.size)
            return AAD_PREFIX + base64Encode(payload)
        }

        internal fun decryptEntry(
            encoded: String,
            secretKey: SecretKey,
            aad: ByteArray,
            base64Decode: (String) -> ByteArray = { Base64.decode(it, Base64.NO_WRAP) },
        ): String? {
            if (!encoded.startsWith(AAD_PREFIX)) return null
            val rawBase64 = encoded.removePrefix(AAD_PREFIX)
            val payload = base64Decode(rawBase64)
            if (payload.size < GCM_IV_LENGTH + GCM_TAG_BYTES) return null
            val iv = payload.copyOfRange(0, GCM_IV_LENGTH)
            val cipherText = payload.copyOfRange(GCM_IV_LENGTH, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            return String(cipher.doFinal(cipherText), Charsets.UTF_8)
        }

        internal fun decryptLegacyEntry(
            encoded: String,
            secretKey: SecretKey,
            base64Decode: (String) -> ByteArray = { Base64.decode(it, Base64.NO_WRAP) },
        ): String? {
            if (encoded.startsWith(AAD_PREFIX)) return null
            val payload = base64Decode(encoded)
            if (payload.size < GCM_IV_LENGTH + GCM_TAG_BYTES) return null
            val iv = payload.copyOfRange(0, GCM_IV_LENGTH)
            val cipherText = payload.copyOfRange(GCM_IV_LENGTH, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            return String(cipher.doFinal(cipherText), Charsets.UTF_8)
        }
    }
}

class InMemorySecretStore(
    initial: Map<String, String> = emptyMap(),
) : SecretStore {
    private val map = initial.toMutableMap()

    @Synchronized
    override fun get(key: String): String? = map[key]

    @Synchronized
    override fun put(
        key: String,
        value: String,
    ) {
        map[key] = value
    }

    @Synchronized
    override fun delete(key: String) {
        map.remove(key)
    }

    @Synchronized
    override fun clear() {
        map.clear()
    }
}
