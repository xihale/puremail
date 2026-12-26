package top.xihale.puremail.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactsPermissionTest {
    @Test
    fun `first-time user before any permission request is not permanently denied`() {
        assertFalse(
            isContactsPermissionPermanentlyDenied(
                hasPermission = false,
                permissionRequested = false,
                shouldShowRationale = false,
            ),
        )
    }

    @Test
    fun `single denial where Android still shows rationale is not permanently denied`() {
        assertFalse(
            isContactsPermissionPermanentlyDenied(
                hasPermission = false,
                permissionRequested = true,
                shouldShowRationale = true,
            ),
        )
    }

    @Test
    fun `requested permission with no grant and no rationale evaluates as permanently denied`() {
        assertTrue(
            isContactsPermissionPermanentlyDenied(
                hasPermission = false,
                permissionRequested = true,
                shouldShowRationale = false,
            ),
        )
    }

    @Test
    fun `granted permission is never permanently denied regardless of persisted request flag`() {
        assertFalse(
            isContactsPermissionPermanentlyDenied(
                hasPermission = true,
                permissionRequested = true,
                shouldShowRationale = false,
            ),
        )
        assertFalse(
            isContactsPermissionPermanentlyDenied(
                hasPermission = true,
                permissionRequested = false,
                shouldShowRationale = false,
            ),
        )
    }
}
