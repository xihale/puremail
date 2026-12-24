package top.xihale.puremail.system

import android.service.quicksettings.Tile
import org.junit.Assert.assertEquals
import org.junit.Test
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole

class SystemEntryPointsTest {
    @Test
    fun `countInboxUnread sums only INBOX mailboxes and ignores negative counts`() {
        val mailboxes =
            listOf(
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
