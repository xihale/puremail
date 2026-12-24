package top.xihale.puremail.security

import androidx.biometric.BiometricPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.feature.settings.AppLockToggleDecision
import top.xihale.puremail.feature.settings.resolveAppLockToggleDecision
import top.xihale.puremail.shouldSecureWindow

class AppLockManagerTest {
    @Test
    fun coldStartWithLockDisabledRemainsUnlocked() {
        var nowMs = 1_000L
        val manager = AppLockManager(clockMs = { nowMs })

        manager.onAppForegrounded(enabled = false, timeoutSeconds = 0)
        assertFalse(manager.isLocked.value)
    }

    @Test
    fun coldStartWithLockEnabledLocksImmediately() {
        var nowMs = 1_000L
        val manager = AppLockManager(clockMs = { nowMs })

        manager.onAppForegrounded(enabled = true, timeoutSeconds = 300)
        assertTrue(manager.isLocked.value)

        manager.unlock()
        assertFalse(manager.isLocked.value)
    }

    @Test
    fun immediateTimeoutLocksOnAnyBackgroundReturn() {
        var nowMs = 10_000L
        val manager = AppLockManager(clockMs = { nowMs })

        manager.unlock()
        manager.onAppBackgrounded()
        nowMs += 500L
        manager.onAppForegrounded(enabled = true, timeoutSeconds = 0)

        assertTrue(manager.isLocked.value)
    }

    @Test
    fun timeoutDoesNotLockBeforeThresholdAndLocksAtThreshold() {
        var nowMs = 100_000L
        val manager = AppLockManager(clockMs = { nowMs })

        manager.unlock()
        manager.onAppBackgrounded()

        // 59 seconds elapsed < 60s timeout -> stays unlocked
        nowMs += 59_000L
        manager.onAppForegrounded(enabled = true, timeoutSeconds = 60)
        assertFalse(manager.isLocked.value)

        // Background again and wait full 60 seconds -> locks
        manager.onAppBackgrounded()
        nowMs += 60_000L
        manager.onAppForegrounded(enabled = true, timeoutSeconds = 60)
        assertTrue(manager.isLocked.value)
    }

    @Test
    fun lockNowLocksImmediatelyAndDisablingUnlocks() {
        var nowMs = 5_000L
        val manager = AppLockManager(clockMs = { nowMs })

        manager.unlock()
        assertFalse(manager.isLocked.value)

        manager.lockNow()
        assertTrue(manager.isLocked.value)

        manager.onAppForegrounded(enabled = false, timeoutSeconds = 0)
        assertFalse(manager.isLocked.value)
    }

    @Test
    fun initialStateIsFailClosedBeforeSettingsLoad() {
        val manager = AppLockManager(clockMs = { 1_000L })
        assertTrue(manager.isLocked.value)
    }

    @Test
    fun disabledStateDoesNotBypassSubsequentColdStartLock() {
        val manager = AppLockManager(clockMs = { 1_000L })

        manager.onAppForegrounded(enabled = false, timeoutSeconds = 0)
        assertFalse(manager.isLocked.value)

        // Enabling lock without an explicit unlock() must lock immediately.
        manager.onAppForegrounded(enabled = true, timeoutSeconds = 300)
        assertTrue(manager.isLocked.value)
    }

    @Test
    fun onLockedCallbackInvokedWhenTransitioningToLocked() {
        var nowMs = 1_000L
        var lockEvents = 0
        val manager =
            AppLockManager(
                clockMs = { nowMs },
                onLocked = { lockEvents += 1 },
            )

        // Already fail-closed locked -> lockNow() does not duplicate callback.
        manager.lockNow()
        assertEquals(0, lockEvents)

        manager.unlock()
        manager.lockNow()
        assertEquals(1, lockEvents)

        manager.unlock()
        manager.onAppBackgrounded()
        nowMs += 60_000L
        manager.onAppForegrounded(enabled = true, timeoutSeconds = 60)
        assertTrue(manager.isLocked.value)
        assertEquals(2, lockEvents)
    }

    @Test
    fun shouldSecureWindowAppliesFlagWhileLoadingOrWhenAppLockEnabled() {
        assertTrue(shouldSecureWindow(settingsLoaded = false, appLockEnabled = false, hideAppInRecents = false))
        assertTrue(shouldSecureWindow(settingsLoaded = true, appLockEnabled = true, hideAppInRecents = false))
        assertTrue(shouldSecureWindow(settingsLoaded = true, appLockEnabled = false, hideAppInRecents = true))
        assertFalse(shouldSecureWindow(settingsLoaded = true, appLockEnabled = false, hideAppInRecents = false))
    }

    @Test
    fun appLockToggleRequiresAuthenticationWhenEnablingAndDisabling() {
        assertEquals(
            AppLockToggleDecision.AUTHENTICATE_TO_ENABLE,
            resolveAppLockToggleDecision(
                requestedEnabled = true,
                canAuthenticate = true,
                hasFragmentActivity = true,
            ),
        )
        assertEquals(
            AppLockToggleDecision.AUTHENTICATE_TO_DISABLE,
            resolveAppLockToggleDecision(
                requestedEnabled = false,
                canAuthenticate = true,
                hasFragmentActivity = true,
            ),
        )
    }

    @Test
    fun appLockToggleFallsBackToDirectDisableWhenDeviceCredentialsRemoved() {
        assertEquals(
            AppLockToggleDecision.DISABLE_WITHOUT_AUTH,
            resolveAppLockToggleDecision(
                requestedEnabled = false,
                canAuthenticate = false,
                hasFragmentActivity = true,
            ),
        )
        assertEquals(
            AppLockToggleDecision.DISABLE_WITHOUT_AUTH,
            resolveAppLockToggleDecision(
                requestedEnabled = false,
                canAuthenticate = false,
                hasFragmentActivity = false,
            ),
        )
    }

    @Test
    fun appLockToggleRefusesToBypassAuthWhenFragmentActivityIsMissing() {
        assertEquals(
            AppLockToggleDecision.SHOW_AUTH_START_FAILED,
            resolveAppLockToggleDecision(
                requestedEnabled = false,
                canAuthenticate = true,
                hasFragmentActivity = false,
            ),
        )
        assertEquals(
            AppLockToggleDecision.SHOW_AUTH_START_FAILED,
            resolveAppLockToggleDecision(
                requestedEnabled = true,
                canAuthenticate = true,
                hasFragmentActivity = false,
            ),
        )
    }

    @Test
    fun appLockToggleReportsUnavailableWhenEnablingWithoutDeviceCredentials() {
        assertEquals(
            AppLockToggleDecision.SHOW_BIOMETRIC_UNAVAILABLE,
            resolveAppLockToggleDecision(
                requestedEnabled = true,
                canAuthenticate = false,
                hasFragmentActivity = true,
            ),
        )
        assertEquals(
            AppLockToggleDecision.SHOW_BIOMETRIC_UNAVAILABLE,
            resolveAppLockToggleDecision(
                requestedEnabled = true,
                canAuthenticate = false,
                hasFragmentActivity = false,
            ),
        )
    }

    @Test
    fun hasUnlockedOnceGatesInitialContentMountAndPersistsAcrossSubsequentLocks() {
        var nowMs = 1_000L
        val manager = AppLockManager(clockMs = { nowMs })

        // Cold start: fail-closed and not yet unlocked once
        assertTrue(manager.isLocked.value)
        assertFalse(manager.hasUnlockedOnce.value)

        // Foregrounding with lock disabled does not mark hasUnlockedOnce
        manager.onAppForegrounded(enabled = false, timeoutSeconds = 0)
        assertFalse(manager.isLocked.value)
        assertFalse(manager.hasUnlockedOnce.value)

        // Enabling lock without explicit unlock locks immediately and still hasUnlockedOnce == false
        manager.onAppForegrounded(enabled = true, timeoutSeconds = 60)
        assertTrue(manager.isLocked.value)
        assertFalse(manager.hasUnlockedOnce.value)

        // Explicit biometric unlock flips hasUnlockedOnce to true
        manager.unlock()
        assertFalse(manager.isLocked.value)
        assertTrue(manager.hasUnlockedOnce.value)

        // Subsequent timeout lock re-locks while preserving hasUnlockedOnce == true
        manager.onAppBackgrounded()
        nowMs += 60_000L
        manager.onAppForegrounded(enabled = true, timeoutSeconds = 60)
        assertTrue(manager.isLocked.value)
        assertTrue(manager.hasUnlockedOnce.value)
    }

    @Test
    fun overlayModeShowsGuidedRecoveryWhenDeviceCredentialsUnavailable() {
        assertEquals(
            AppLockOverlayMode.BIOMETRIC_UNLOCK,
            resolveAppLockOverlayMode(canAuthenticate = true),
        )
        assertEquals(
            AppLockOverlayMode.SCREEN_LOCK_RECOVERY,
            resolveAppLockOverlayMode(canAuthenticate = false),
        )
    }

    @Test
    fun biometricAuthenticatorFiltersBenignCancellationErrorsOnly() {
        assertTrue(BiometricAuthenticator.isBenignCancellationError(BiometricPrompt.ERROR_USER_CANCELED))
        assertTrue(BiometricAuthenticator.isBenignCancellationError(BiometricPrompt.ERROR_CANCELED))
        assertTrue(BiometricAuthenticator.isBenignCancellationError(BiometricPrompt.ERROR_NEGATIVE_BUTTON))

        assertFalse(BiometricAuthenticator.isBenignCancellationError(BiometricPrompt.ERROR_LOCKOUT))
        assertFalse(BiometricAuthenticator.isBenignCancellationError(BiometricPrompt.ERROR_LOCKOUT_PERMANENT))
        assertFalse(BiometricAuthenticator.isBenignCancellationError(BiometricPrompt.ERROR_HW_UNAVAILABLE))
        assertFalse(BiometricAuthenticator.isBenignCancellationError(BiometricPrompt.ERROR_NO_BIOMETRICS))
        assertFalse(BiometricAuthenticator.isBenignCancellationError(BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL))
    }
}
