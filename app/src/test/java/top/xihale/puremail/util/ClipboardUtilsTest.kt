package top.xihale.puremail.util

import android.annotation.SuppressLint
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipboardUtilsTest {
    @Test
    @Config(sdk = [32])
    fun copyPlainTextOnApi32WritesClipWithoutExtras() {
        val context = RuntimeEnvironment.getApplication()
        ClipboardUtils.copyPlainText(
            context = context,
            label = "Address",
            text = "alice@example.com",
        )

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals("Address", clip!!.description.label.toString())
        assertEquals("alice@example.com", clip.getItemAt(0).text.toString())
        assertNull(clip.description.extras)
    }

    @Test
    @Config(sdk = [33, 35])
    fun copyPlainTextOnApi33PlusWritesClipWithoutSensitiveFlag() {
        val context = RuntimeEnvironment.getApplication()
        ClipboardUtils.copyPlainText(
            context = context,
            label = "Environment",
            text = "PureMail 1.0",
        )

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals("Environment", clip!!.description.label.toString())
        assertEquals("PureMail 1.0", clip.getItemAt(0).text.toString())
        assertNull(clip.description.extras)
    }

    @Test
    @Config(sdk = [32])
    fun copySensitiveTextOnApi32OmitsExtras() {
        val context = RuntimeEnvironment.getApplication()
        ClipboardUtils.copySensitiveText(
            context = context,
            label = "Verification code",
            text = "482910",
        )

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals("Verification code", clip!!.description.label.toString())
        assertEquals("482910", clip.getItemAt(0).text.toString())
        assertNull(clip.description.extras)
    }

    @Test
    @SuppressLint("InlinedApi")
    @Config(sdk = [33, 35])
    fun copySensitiveTextOnApi33PlusSetsExtraIsSensitive() {
        val context = RuntimeEnvironment.getApplication()
        ClipboardUtils.copySensitiveText(
            context = context,
            label = "Verification code",
            text = "482910",
        )

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals("Verification code", clip!!.description.label.toString())
        assertEquals("482910", clip.getItemAt(0).text.toString())
        val extras = clip.description.extras
        assertNotNull(extras)
        assertTrue(extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false))
    }

    @Test
    fun missingClipboardManagerIsHandledSafely() {
        val baseContext = RuntimeEnvironment.getApplication()
        val nullClipboardContext =
            object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? = if (name == Context.CLIPBOARD_SERVICE) null else super.getSystemService(name)
            }

        ClipboardUtils.copyPlainText(
            context = nullClipboardContext,
            label = "Address",
            text = "alice@example.com",
        )
        ClipboardUtils.copySensitiveText(
            context = nullClipboardContext,
            label = "Verification code",
            text = "482910",
        )
    }
}
