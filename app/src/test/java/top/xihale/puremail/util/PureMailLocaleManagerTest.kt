package top.xihale.puremail.util

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PureMailLocaleManagerTest {

    @Test
    fun `isSupported requires API 33 or higher`() {
        assertFalse(PureMailLocaleManager.isSupported(Build.VERSION_CODES.S_V2))
        assertTrue(PureMailLocaleManager.isSupported(Build.VERSION_CODES.TIRAMISU))
        assertTrue(PureMailLocaleManager.isSupported(Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
    }

    @Test
    fun `resolveAppLanguage maps zh, en, and unknown codes cleanly`() {
        assertEquals(AppLanguage.CHINESE, PureMailLocaleManager.resolveAppLanguage("zh"))
        assertEquals(AppLanguage.CHINESE, PureMailLocaleManager.resolveAppLanguage("ZH"))
        assertEquals(AppLanguage.ENGLISH, PureMailLocaleManager.resolveAppLanguage("en"))
        assertEquals(AppLanguage.ENGLISH, PureMailLocaleManager.resolveAppLanguage("EN"))
        assertEquals(AppLanguage.SYSTEM, PureMailLocaleManager.resolveAppLanguage(null))
        assertEquals(AppLanguage.SYSTEM, PureMailLocaleManager.resolveAppLanguage(""))
        assertEquals(AppLanguage.SYSTEM, PureMailLocaleManager.resolveAppLanguage("fr"))
    }
}
