package top.xihale.puremail.util

import org.junit.Assert.assertEquals
import org.junit.Test
import top.xihale.puremail.core.Mailbox

class MailboxTreeSortTest {
    private fun folder(
        id: String,
        name: String,
        parentId: String? = null,
        depth: Int = 0,
    ): Mailbox =
        Mailbox(
            id = id,
            accountId = "acc-1",
            name = name,
            depth = depth,
            parentId = parentId,
            role = null,
        )

    @Test
    fun emptyAndSingleFolderLists_returnImmediatelyUnchanged() {
        assertEquals(emptyList<Mailbox>(), sortCustomFoldersForTree(emptyList()))

        val single = listOf(folder(id = "f1", name = "Notes"))
        assertEquals(single, sortCustomFoldersForTree(single))
    }

    @Test
    fun nestedFolders_sortDepthFirstAndCaseInsensitively() {
        val folders =
            listOf(
                folder(id = "travel", name = "travel"),
                folder(id = "q4", name = "Q4", parentId = "receipts", depth = 2),
                folder(id = "finance", name = "Finance"),
                folder(id = "receipts", name = "receipts", parentId = "finance", depth = 1),
                folder(id = "budgets", name = "Budgets", parentId = "finance", depth = 1),
                folder(id = "archive", name = "archive"),
            )

        val sortedIds = sortCustomFoldersForTree(folders).map { it.id }

        assertEquals(
            listOf("archive", "finance", "budgets", "receipts", "q4", "travel"),
            sortedIds,
        )
    }

    @Test
    fun orphanParentIds_areTreatedAsRootFolders() {
        val folders =
            listOf(
                folder(id = "child", name = "Child", parentId = "orphan", depth = 2),
                folder(id = "zebra", name = "Zebra"),
                folder(id = "orphan", name = "Orphan", parentId = "missing-parent", depth = 1),
                folder(id = "alpha", name = "alpha"),
            )

        val sortedIds = sortCustomFoldersForTree(folders).map { it.id }

        assertEquals(
            listOf("alpha", "orphan", "child", "zebra"),
            sortedIds,
        )
    }

    @Test
    fun parentCycles_doNotInfiniteLoopAndAppendUnvisitedSortedCaseInsensitively() {
        val folders =
            listOf(
                folder(id = "cycle-b", name = "delta", parentId = "cycle-a", depth = 1),
                folder(id = "cycle-a", name = "Beta", parentId = "cycle-b", depth = 1),
                folder(id = "self", name = "charlie", parentId = "self", depth = 1),
                folder(id = "root", name = "Work"),
                folder(id = "root-child", name = "Projects", parentId = "root", depth = 1),
            )

        val sortedIds = sortCustomFoldersForTree(folders).map { it.id }

        assertEquals(
            listOf("root", "root-child", "cycle-a", "self", "cycle-b"),
            sortedIds,
        )
    }
}
