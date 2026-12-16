package com.soluce.openmailbox.data

import com.soluce.openmailbox.core.Category
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRepositoryTest {

    @Test
    fun `updates theme, dynamic color, reading, swipe, and notification preferences`() = runTest {
        val repo = InMemorySettingsRepository()

        assertEquals(ThemePreference.SYSTEM, repo.settings.value.themePreference)
        assertTrue(repo.settings.value.dynamicColor)

        repo.setThemePreference(ThemePreference.DARK)
        repo.setDynamicColor(false)
        repo.setPureDark(true)
        repo.setLoadRemoteImages(true)
        repo.setSwipeLeft(SwipeAction.DELETE)
        repo.setSwipeRight(SwipeAction.FLAG)
        repo.setAccountSilenced("acc-1", true)
        repo.setNotificationCategories(setOf(Category.PRIMARY))

        val current = repo.settings.value
        assertEquals(ThemePreference.DARK, current.themePreference)
        assertFalse(current.dynamicColor)
        assertTrue(current.pureDark)
        assertTrue(current.loadRemoteImages)
        assertEquals(SwipeAction.DELETE, current.swipeLeft)
        assertEquals(SwipeAction.FLAG, current.swipeRight)
        assertTrue("acc-1" in current.silencedAccountIds)
        assertEquals(setOf(Category.PRIMARY), current.notificationCategories)
    }

    @Test
    fun `signatures, collapsed sections, filters, and resetAll behave deterministically`() = runTest {
        val repo = InMemorySettingsRepository()

        repo.setSignature("acc-1", "Best,\nAlex")
        assertEquals("Best,\nAlex", repo.settings.value.signatures["acc-1"])

        repo.setSignature("acc-1", "   ")
        assertNull(repo.settings.value.signatures["acc-1"])

        repo.toggleCollapsed("acc-1")
        assertTrue("acc-1" in repo.settings.value.collapsedIds)
        repo.toggleCollapsed("acc-1")
        assertFalse("acc-1" in repo.settings.value.collapsedIds)

        val criteria = FilterCriteria(unread = true, withAttachment = true)
        repo.setFilter(criteria)
        assertTrue(repo.settings.value.filterEnabled)
        assertTrue(repo.settings.value.filterCriteria.unread)
        assertTrue(repo.settings.value.filterCriteria.toThreadFilter().withAttachment)

        repo.clearFilter()
        assertFalse(repo.settings.value.filterEnabled)
        assertTrue(repo.settings.value.filterCriteria.isEmpty())

        repo.setReduceMotion(true)
        repo.resetAll()
        assertEquals(UserSettings(), repo.settings.value)
    }
}
