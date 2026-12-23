package top.xihale.puremail.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountColorOptionsTest {

    @Test
    fun accountColorOptionsMatchPaletteAndHaveUniqueResources() {
        assertEquals(12, ACCOUNT_COLOR_OPTIONS.size)
        assertEquals(ACCOUNT_COLOR_OPTIONS.map { it.color }, ACCOUNT_COLORS)
        assertEquals(ACCOUNT_COLOR_OPTIONS.size, ACCOUNT_COLOR_OPTIONS.map { it.color }.toSet().size)
        assertEquals(ACCOUNT_COLOR_OPTIONS.size, ACCOUNT_COLOR_OPTIONS.map { it.labelRes }.toSet().size)
        assertTrue(ACCOUNT_COLOR_OPTIONS.all { it.labelRes != 0 })
    }
}
