package top.xihale.puremail.system

import android.service.quicksettings.Tile
import org.junit.Assert.assertEquals
import org.junit.Test
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint

class SystemEntryPointsTest {

    private fun sampleAccount(
        id: String = "acc-1",
        email: String = "alice@example.com",
        displayName: String = "Alice",
    ): Account = Account(
        id = id,
        email = email,
        displayName = displayName,
        username = email,
        imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
        smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
        color = 0xFF2D7FF9,
        authentication = Authentication.PASSWORD,
    )

    @Test
    fun `computeDynamicShortcutSlots respects max count and never goes negative`() {
        assertEquals(0, PureMailShortcuts.computeDynamicShortcutSlots(maxShortcutCount = 0))
        assertEquals(0, PureMailShortcuts.computeDynamicShortcutSlots(maxShortcutCount = 3))
        assertEquals(1, PureMailShortcuts.computeDynamicShortcutSlots(maxShortcutCount = 4))
        assertEquals(2, PureMailShortcuts.computeDynamicShortcutSlots(maxShortcutCount = 5))
    }

    @Test
    fun `resolveAccountShortcutShortLabel prefers custom name then displayName then email local part`() {
        val account = sampleAccount(id = "acc-1", email = "alice@example.com", displayName = "Alice")
        assertEquals(
            "Work",
            PureMailShortcuts.resolveAccountShortcutShortLabel(account, mapOf("acc-1" to "  Work  ")),
        )
        assertEquals(
            "Alice",
            PureMailShortcuts.resolveAccountShortcutShortLabel(account, emptyMap()),
        )
        assertEquals(
            "alice",
            PureMailShortcuts.resolveAccountShortcutShortLabel(
                account.copy(displayName = "   "),
                emptyMap(),
            ),
        )
        val longName = "VeryLongAccountDisplayNameExceedingLimit"
        assertEquals(
            20,
            PureMailShortcuts.resolveAccountShortcutShortLabel(
                account.copy(displayName = longName),
                emptyMap(),
            ).length,
        )
    }

    @Test
    fun `countInboxUnread sums only INBOX mailboxes and ignores negative counts`() {
        val mailboxes = listOf(
            Mailbox(id = "m1", accountId = "a1", name = "INBOX", depth = 0, role = MailboxRole.INBOX, unreadCount = 3),
            Mailbox(id = "m2", accountId = "a1", name = "Sent", depth = 0, role = MailboxRole.SENT, unreadCount = 9),
            Mailbox(id = "m3", accountId = "a2", name = "Inbox", depth = 0, role = MailboxRole.INBOX, unreadCount = 4),
            Mailbox(id = "m4", accountId = "a3", name = "Inbox", depth = 0, role = MailboxRole.INBOX, unreadCount = -2),
            Mailbox(id = "m5", accountId = "a1", name = "Archive", depth = 0, role = MailboxRole.ARCHIVE, unreadCount = 12),
        )
        assertEquals(7, countInboxUnread(mailboxes))
    }

    @Test
    fun `resolveTilePresentation fails closed when locked or appLockEnabled or settings unloaded`() {
        assertEquals(
            TilePresentation(Tile.STATE_INACTIVE, TileSubtitle.Locked),
            resolveTilePresentation(
                isSyncing = false,
                isDeviceLocked = true,
                settingsLoaded = true,
                appLockEnabled = false,
                unreadCount = 5,
            ),
        )
        assertEquals(
            TilePresentation(Tile.STATE_INACTIVE, TileSubtitle.Locked),
            resolveTilePresentation(
                isSyncing = false,
                isDeviceLocked = false,
                settingsLoaded = true,
                appLockEnabled = true,
                unreadCount = 5,
            ),
        )
        assertEquals(
            TilePresentation(Tile.STATE_INACTIVE, TileSubtitle.Locked),
            resolveTilePresentation(
                isSyncing = false,
                isDeviceLocked = false,
                settingsLoaded = false,
                appLockEnabled = false,
                unreadCount = 5,
            ),
        )
    }

    @Test
    fun `resolveTilePresentation reflects syncing, unread, and caught up states`() {
        assertEquals(
            TilePresentation(Tile.STATE_ACTIVE, TileSubtitle.Syncing),
            resolveTilePresentation(
                isSyncing = true,
                isDeviceLocked = false,
                settingsLoaded = true,
                appLockEnabled = true,
                unreadCount = 0,
            ),
        )
        assertEquals(
            TilePresentation(Tile.STATE_ACTIVE, TileSubtitle.Unread(4)),
            resolveTilePresentation(
                isSyncing = false,
                isDeviceLocked = false,
                settingsLoaded = true,
                appLockEnabled = false,
                unreadCount = 4,
            ),
        )
        assertEquals(
            TilePresentation(Tile.STATE_INACTIVE, TileSubtitle.AllCaughtUp),
            resolveTilePresentation(
                isSyncing = false,
                isDeviceLocked = false,
                settingsLoaded = true,
                appLockEnabled = false,
                unreadCount = 0,
            ),
        )
    }
}
