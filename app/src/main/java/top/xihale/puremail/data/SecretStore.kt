package top.xihale.puremail.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyStore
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
    fun put(key: String, value: String)
    fun delete(key: String)
    fun clear()

    /**
     * Evicts any in-memory plaintext secret cache without deleting persisted secrets.
     * Implementations backed by encrypted storage transparently re-decrypt on demand.
     */
    fun clearCache() {}

    suspend fun getAsync(key: String): String? = withContext(Dispatchers.IO) { get(key) }
    suspend fun putAsync(key: String, value: String) = withContext(Dispatchers.IO) { put(key, value) }
    suspend fun deleteAsync(key: String) = withContext(Dispatchers.IO) { delete(key) }

    fun getAccountSecret(accountId: String): String? = get(accountId)
    fun putAccountSecret(accountId: String, secret: String) = put(accountId, secret)
    fun getSmtpSecret(accountId: String): String? = get(smtpKey(accountId))
    fun putSmtpSecret(accountId: String, secret: String) = put(smtpKey(accountId), secret)
    fun deleteAccountSecrets(accountId: String) {
        delete(accountId)
        delete(smtpKey(accountId))
    }

    fun getPushRelayToken(): String? = get(PUSH_RELAY_TOKEN_KEY)
    fun putPushRelayToken(token: String) {
        if (token.isBlank()) delete(PUSH_RELAY_TOKEN_KEY) else put(PUSH_RELAY_TOKEN_KEY, token.trim())
    }
    fun deletePushRelayToken() = delete(PUSH_RELAY_TOKEN_KEY)

    companion object {
        const val PUSH_RELAY_TOKEN_KEY = "push_relay_bearer_token"
        fun smtpKey(accountId: String): String = "$accountId-smtp"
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
            val decrypted = try {
                val secretKey = getExistingSecretKey()
                if (secretKey == null) {
                    Log.w(TAG, "Master key unavailable when reading secret; not caching as absent")
                    return@synchronized null
                }
                val payload = Base64.decode(encoded, Base64.NO_WRAP)
                if (payload.size <= GCM_IV_LENGTH) {
                    Log.w(TAG, "Malformed encrypted payload for secret; not caching as absent")
                    return@synchronized null
                }
                val iv = payload.copyOfRange(0, GCM_IV_LENGTH)
                val cipherText = payload.copyOfRange(GCM_IV_LENGTH, payload.size)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
                String(cipher.doFinal(cipherText), Charsets.UTF_8)
            } catch (e: Exception) {
                Log.w(TAG, "Keystore decryption failed; not caching as absent", e)
                return@synchronized null
            }
            cache[key] = decrypted
            decrypted
        }
    }

    override fun put(key: String, value: String) {
        synchronized(ioLock) {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            val iv = cipher.iv
            val cipherText = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            val payload = ByteArray(iv.size + cipherText.size)
            System.arraycopy(iv, 0, payload, 0, iv.size)
            System.arraycopy(cipherText, 0, payload, iv.size, cipherText.size)
            val encoded = Base64.encodeToString(payload, Base64.NO_WRAP)
            prefs.edit().putString(key, encoded).apply()
            cache[key] = value
        }
    }

    override fun delete(key: String) {
        synchronized(ioLock) {
            prefs.edit().remove(key).apply()
            cache[key] = ABSENT
        }
    }

    override fun clear() {
        synchronized(ioLock) {
            prefs.edit().clear().apply()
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
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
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
    }
}

class InMemorySecretStore(
    initial: Map<String, String> = emptyMap(),
) : SecretStore {
    private val map = initial.toMutableMap()

    @Synchronized
    override fun get(key: String): String? = map[key]

    @Synchronized
    override fun put(key: String, value: String) {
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
