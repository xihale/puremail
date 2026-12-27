package top.xihale.puremail.util

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle

/**
 * Shared helper for writing plain-text and sensitive (e.g. OTP) clips to [ClipboardManager].
 */
object ClipboardUtils {
    /**
     * Copies [text] to the system clipboard with [label].
     *
     * When [sensitive] is `true` on Android 13 (API 33) and higher, marks the clip with
     * [ClipDescription.EXTRA_IS_SENSITIVE] so the system clipboard overlay redacts the preview.
     */
    fun copyPlainText(
        context: Context,
        label: CharSequence,
        text: CharSequence,
        sensitive: Boolean = false,
    ) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = ClipData.newPlainText(label, text)
        if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras =
                PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
        }
        clipboard.setPrimaryClip(clip)
    }

    /**
     * Convenience entry point for copying sensitive text such as verification codes.
     */
    fun copySensitiveText(
        context: Context,
        label: CharSequence,
        text: CharSequence,
    ) {
        copyPlainText(
            context = context,
            label = label,
            text = text,
            sensitive = true,
        )
    }
}
