package top.xihale.puremail.util

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.app.ActivityCompat

/**
 * Evaluates whether Android has permanently denied `READ_CONTACTS` based on:
 * - missing `READ_CONTACTS` permission,
 * - a persisted record that the app has previously requested `READ_CONTACTS`, and
 * - `ActivityCompat.shouldShowRequestPermissionRationale` returning `false`.
 */
fun isContactsPermissionPermanentlyDenied(
    hasPermission: Boolean,
    permissionRequested: Boolean,
    shouldShowRationale: Boolean,
): Boolean = !hasPermission && permissionRequested && !shouldShowRationale

/**
 * Resolves the hosting [Activity] from [context] and evaluates whether `READ_CONTACTS`
 * is permanently denied.
 */
fun isContactsPermissionPermanentlyDenied(
    context: Context,
    hasPermission: Boolean,
    permissionRequested: Boolean,
): Boolean {
    if (hasPermission || !permissionRequested) return false
    val activity = context.findActivity() ?: return false
    return isContactsPermissionPermanentlyDenied(
        hasPermission = hasPermission,
        permissionRequested = permissionRequested,
        shouldShowRationale =
            ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.READ_CONTACTS,
            ),
    )
}

internal tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

fun openAppDetailsSettings(context: Context) {
    val intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
    runCatching { context.startActivity(intent) }
}
