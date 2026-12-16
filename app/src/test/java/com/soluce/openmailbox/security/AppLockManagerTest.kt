package com.soluce.openmailbox.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
