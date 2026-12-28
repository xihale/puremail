package top.xihale.puremail.security

import android.util.Log
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import top.xihale.puremail.R
import top.xihale.puremail.util.UserFacingErrorMapper

/**
 * Thin wrapper around AndroidX [BiometricPrompt] supporting Fingerprint, Face,
 * and system Device Credential (PIN / Pattern / Password).
 */
object BiometricAuthenticator {
    fun authenticate(
        activity: FragmentActivity,
        title: String = activity.getString(R.string.security_biometric_title),
        subtitle: String = activity.getString(R.string.security_biometric_subtitle),
        onSuccess: () -> Unit,
        onError: (String) -> Unit = {},
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val callback =
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    onSuccess()
                }

                override fun onAuthenticationError(
                    errorCode: Int,
                    errString: CharSequence,
                ) {
                    super.onAuthenticationError(errorCode, errString)
                    if (isBenignCancellationError(errorCode)) {
                        return
                    }
                    onError(errString.toString())
                }

                override fun onAuthenticationFailed() {
                    super.onAuthenticationFailed()
                    onError(activity.getString(R.string.security_biometric_not_recognized))
                }
            }

        val prompt = BiometricPrompt(activity, executor, callback)
        val promptInfo =
            BiometricPrompt.PromptInfo
                .Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setAllowedAuthenticators(AppLockManager.ALLOWED_AUTHENTICATORS)
                .build()

        runCatching {
            prompt.authenticate(promptInfo)
        }.onFailure { err ->
            Log.w(
                TAG,
                "Failed to launch biometric prompt: ${UserFacingErrorMapper.sanitizeDiagnostic(err.message) ?: err::class.simpleName}",
            )
            onError(activity.getString(R.string.security_biometric_start_failed))
        }
    }

    private const val TAG = "BiometricAuthenticator"

    internal fun isBenignCancellationError(errorCode: Int): Boolean =
        errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
            errorCode == BiometricPrompt.ERROR_CANCELED ||
            errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON
}
