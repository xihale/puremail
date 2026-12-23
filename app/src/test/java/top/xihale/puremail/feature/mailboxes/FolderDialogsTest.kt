package top.xihale.puremail.feature.mailboxes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.MailCoreException

class FolderDialogsTest {

    @Test
    fun validateFolderNameInputRejectsBlankControlAndSeparatorChars() {
        assertNull(validateFolderNameInput("Receipts"))
        assertNull(validateFolderNameInput("Q4 Projects"))
        assertEquals(R.string.folder_error_blank, validateFolderNameInput(""))
        assertEquals(R.string.folder_error_blank, validateFolderNameInput("   "))
        assertEquals(R.string.folder_error_invalid_chars, validateFolderNameInput("Work/Q4"))
        assertEquals(R.string.folder_error_invalid_chars, validateFolderNameInput("Work\\Q4"))
        assertEquals(R.string.folder_error_invalid_chars, validateFolderNameInput("Bad\nName"))
    }

    @Test
    fun mapFolderCrudErrorMapsDuplicateNonEmptyOfflineAndSystemErrors() {
        assertEquals(
            R.string.folder_error_duplicate,
            mapFolderCrudError(MailCoreException.Server("NO [ALREADYEXISTS] Mailbox already exists")),
        )
        assertEquals(
            R.string.folder_error_non_empty,
            mapFolderCrudError(MailCoreException.Server("NO [HASCHILDREN] Mailbox has inferior hierarchical names")),
        )
        assertEquals(
            R.string.folder_error_non_empty,
            mapFolderCrudError(MailCoreException.Server("NO [NONEMPTY] Folder is not empty")),
        )
        assertEquals(
            R.string.folder_error_offline,
            mapFolderCrudError(MailCoreException.Network("connection refused")),
        )
        assertEquals(
            R.string.folder_error_auth,
            mapFolderCrudError(MailCoreException.Auth()),
        )
        assertEquals(
            R.string.folder_error_system_protected,
            mapFolderCrudError(MailCoreException.InvalidInput("system folders cannot be deleted")),
        )
        assertEquals(
            R.string.folder_error_invalid_chars,
            mapFolderCrudError(MailCoreException.InvalidInput("folder name cannot contain hierarchy delimiter '.'")),
        )
        assertEquals(
            R.string.folder_error_generic,
            mapFolderCrudError(MailCoreException.Server("NO internal error")),
        )
    }
}
