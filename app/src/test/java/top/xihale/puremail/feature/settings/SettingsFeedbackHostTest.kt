package top.xihale.puremail.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.util.isValidEmailAddress

class SettingsFeedbackHostTest {
    private val strings =
        mapOf(
            R.string.settings_error_rename_account to "Failed to rename account",
            R.string.settings_error_invalid_alias to "Enter a valid alias email address.",
            R.string.settings_status_signature_saved to "Signature saved",
            R.string.settings_status_alias_added to "Alias added",
        )

    private fun resolve(resId: Int): String = strings.getValue(resId)

    @Test
    fun `resolveSettingsFeedbackMessage prefers errorRes over raw error and status`() {
        val state =
            SettingsUiState(
                errorRes = R.string.settings_error_rename_account,
                error = "Raw error",
                statusMessageRes = R.string.settings_status_signature_saved,
            )

        assertEquals("Failed to rename account", resolveSettingsFeedbackMessage(state, ::resolve))
    }

    @Test
    fun `resolveSettingsFeedbackMessage falls back to raw error when errorRes is null`() {
        val state =
            SettingsUiState(
                error = "Network unavailable",
                statusMessageRes = R.string.settings_status_signature_saved,
            )

        assertEquals("Network unavailable", resolveSettingsFeedbackMessage(state, ::resolve))
    }

    @Test
    fun `resolveSettingsFeedbackMessage ignores blank raw error and resolves statusMessageRes`() {
        val state =
            SettingsUiState(
                error = "   ",
                statusMessageRes = R.string.settings_status_signature_saved,
            )

        assertEquals("Signature saved", resolveSettingsFeedbackMessage(state, ::resolve))
    }

    @Test
    fun `resolveSettingsFeedbackMessage returns null when no feedback is present`() {
        assertNull(resolveSettingsFeedbackMessage(SettingsUiState(), ::resolve))
    }

    @Test
    fun `resolveSettingsFeedbackMessage formats statusMessageRes with statusMessageArg when present`() {
        val state =
            SettingsUiState(
                statusMessageRes = R.string.cadence_digest_auto_enabled,
                statusMessageArg = "08:00",
            )
        val resolved =
            resolveSettingsFeedbackMessage(
                state = state,
                resolveString = { "Scheduled digest enabled — daily at %1\$s" },
                resolveFormattedString = { _, arg -> "Scheduled digest enabled — daily at $arg" },
            )
        assertEquals("Scheduled digest enabled — daily at 08:00", resolved)
    }

    @Test
    fun `alias email validation rejects malformed addresses and accepts trimmed valid emails`() {
        assertFalse(isValidEmailAddress("a@b"))
        assertFalse(isValidEmailAddress("a@b."))
        assertFalse(isValidEmailAddress("@example.com"))
        assertFalse(isValidEmailAddress("alice @example.com"))
        assertTrue(isValidEmailAddress("alice@example.com"))
        assertTrue(isValidEmailAddress("  alice+work@example.com  "))
    }
}
