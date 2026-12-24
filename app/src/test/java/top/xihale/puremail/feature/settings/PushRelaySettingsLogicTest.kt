package top.xihale.puremail.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.push.PushRelayResult

class PushRelaySettingsLogicTest {
    @Test
    fun resolveBackActionBlocksWhileBusy() {
        assertEquals(
            PushRelayBackAction.IgnoreBusy,
            resolveBackAction(isBusy = true, hasUnsavedChanges = false),
        )
        assertEquals(
            PushRelayBackAction.IgnoreBusy,
            resolveBackAction(isBusy = true, hasUnsavedChanges = true),
        )
    }

    @Test
    fun resolveBackActionPromptsDiscardWhenDirtyAndIdle() {
        assertEquals(
            PushRelayBackAction.ConfirmDiscard,
            resolveBackAction(isBusy = false, hasUnsavedChanges = true),
        )
    }

    @Test
    fun resolveBackActionExitsImmediatelyWhenCleanAndIdle() {
        assertEquals(
            PushRelayBackAction.NavigateBack,
            resolveBackAction(isBusy = false, hasUnsavedChanges = false),
        )
    }

    @Test
    fun resolveSaveAndSyncResultReturnsSuccessWhenNoUnifiedPushIssue() {
        val syncSuccess = PushRelayActionResult.Success("Synced 2 accounts.")
        val resolved =
            resolveSaveAndSyncResult(
                syncResult = syncSuccess,
                unifiedPushIssue = null,
                formatIssue = { error("Should not format when no issue") },
            )
        assertEquals(syncSuccess, resolved)
    }

    @Test
    fun resolveSaveAndSyncResultReturnsPartialWarningWhenNoDistributorInstalled() {
        val syncSuccess = PushRelayActionResult.Success("Synced 2 accounts.")
        val resolved =
            resolveSaveAndSyncResult(
                syncResult = syncSuccess,
                unifiedPushIssue = UnifiedPushRegistrationIssue.NoDistributorInstalled,
                formatIssue = { "No distributor found." },
            )
        assertTrue(resolved is PushRelayActionResult.PartialWarning)
        val warning = resolved as PushRelayActionResult.PartialWarning
        assertEquals("Synced 2 accounts.", warning.message)
        assertEquals("No distributor found.", warning.warningDetail)
        assertTrue(warning.showInstallGuide)
    }

    @Test
    fun resolveSaveAndSyncResultReturnsPartialWarningWhenDistributorRegistrationFails() {
        val syncSuccess = PushRelayActionResult.Success("Synced 1 account.")
        val resolved =
            resolveSaveAndSyncResult(
                syncResult = syncSuccess,
                unifiedPushIssue = UnifiedPushRegistrationIssue.DistributorRegistrationFailed,
                formatIssue = { "Distributor registration failed." },
            )
        assertTrue(resolved is PushRelayActionResult.PartialWarning)
        val warning = resolved as PushRelayActionResult.PartialWarning
        assertEquals("Synced 1 account.", warning.message)
        assertEquals("Distributor registration failed.", warning.warningDetail)
        assertFalse(warning.showInstallGuide)
    }

    @Test
    fun resolveSaveAndSyncResultReturnsPartialWarningWhenDeviceRegistrationFails() {
        val syncSuccess = PushRelayActionResult.Success("Synced 1 account.")
        val failure =
            PushRelayResult.Failure(
                reason = PushRelayResult.FailureReason.HTTP_ERROR,
                statusCode = 502,
            )
        val resolved =
            resolveSaveAndSyncResult(
                syncResult = syncSuccess,
                unifiedPushIssue = UnifiedPushRegistrationIssue.DeviceRegistrationFailed(failure),
                formatIssue = { issue ->
                    val deviceFailure = issue as UnifiedPushRegistrationIssue.DeviceRegistrationFailed
                    "Device registration failed (HTTP ${deviceFailure.failure.statusCode})."
                },
            )
        assertTrue(resolved is PushRelayActionResult.PartialWarning)
        val warning = resolved as PushRelayActionResult.PartialWarning
        assertEquals("Synced 1 account.", warning.message)
        assertEquals("Device registration failed (HTTP 502).", warning.warningDetail)
        assertFalse(warning.showInstallGuide)
    }

    @Test
    fun resolveSaveAndSyncResultPreservesErrorWhenAccountSyncFails() {
        val syncError = PushRelayActionResult.Error("Unauthorized (HTTP 401)")
        val resolved =
            resolveSaveAndSyncResult(
                syncResult = syncError,
                unifiedPushIssue = UnifiedPushRegistrationIssue.NoDistributorInstalled,
                formatIssue = { "No distributor found." },
            )
        assertEquals(syncError, resolved)
    }
}
