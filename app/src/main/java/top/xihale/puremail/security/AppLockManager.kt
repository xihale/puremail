package top.xihale.puremail.security

import android.content.Context
import android.os.SystemClock
import androidx.biometric.BiometricManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages app-lock state across foreground/background lifecycle transitions.
 *
 * Initializes fail-closed ([isLocked] = `true`) so cold-start frames cannot reveal
 * mail content before persisted settings confirm whether app lock is disabled.
 *
 * Uses an injectable [clockMs] so timeout expiration can be deterministically verified
 * in pure JVM unit tests without Robolectric.
 */
class AppLockManager(
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val onLocked: () -> Unit = {},
) {
    private val _isLocked = MutableStateFlow(true)
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    private var lastBackgroundedAtMs: Long? = null
    private var hasUnlockedOnce: Boolean = false

    fun onAppBackgrounded() {
        lastBackgroundedAtMs = clockMs()
    }

    fun onAppForegrounded(enabled: Boolean, timeoutSeconds: Int) {
        if (!enabled) {
            _isLocked.value = false
            lastBackgroundedAtMs = null
            return
        }

        if (_isLocked.value) {
            return
        }

        val backgroundedAt = lastBackgroundedAtMs
        if (backgroundedAt == null) {
            // Cold start or lock newly enabled without an explicit unlock
            if (!hasUnlockedOnce) {
                lockNow()
            }
            return
        }

        val elapsedMs = (clockMs() - backgroundedAt).coerceAtLeast(0L)
        val timeoutMs = timeoutSeconds.coerceAtLeast(0) * 1_000L
        if (timeoutSeconds <= 0 || elapsedMs >= timeoutMs) {
            lockNow()
        } else {
            lastBackgroundedAtMs = null
        }
    }

    fun unlock() {
        _isLocked.value = false
        hasUnlockedOnce = true
        lastBackgroundedAtMs = null
    }

    fun lockNow() {
        val wasLocked = _isLocked.value
        _isLocked.value = true
        lastBackgroundedAtMs = null
        if (!wasLocked) {
            onLocked()
        }
    }

    fun canAuthenticate(context: Context): Boolean {
        val manager = BiometricManager.from(context.applicationContext)
        return manager.canAuthenticate(ALLOWED_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS
    }

    companion object {
        const val ALLOWED_AUTHENTICATORS =
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL

        val TIMEOUT_OPTIONS_SECONDS = listOf(0, 60, 300, 900)

        fun timeoutLabel(seconds: Int): String = when (seconds) {
            0 -> "Immediately"
            60 -> "After 1 minute"
            300 -> "After 5 minutes"
            900 -> "After 15 minutes"
            else -> "After ${seconds}s"
        }
    }
}
