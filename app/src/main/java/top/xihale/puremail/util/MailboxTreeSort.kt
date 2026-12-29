package top.xihale.puremail.util

import top.xihale.puremail.core.Mailbox

internal fun sortCustomFoldersForTree(customFolders: List<Mailbox>): List<Mailbox> {
    if (customFolders.size <= 1) return customFolders
    val customById = customFolders.associateBy { it.id }
    val childrenByParent =
        customFolders.groupBy { mb ->
            mb.parentId?.takeIf { it in customById }
        }
    val ordered = ArrayList<Mailbox>(customFolders.size)
    val visited = HashSet<String>(customFolders.size)

    fun visit(parentId: String?) {
        val children =
            childrenByParent[parentId]
                .orEmpty()
                .sortedBy { it.name.lowercase() }
        for (child in children) {
            if (visited.add(child.id)) {
                ordered += child
                visit(child.id)
            }
        }
    }

    visit(null)
    // Append any remaining folders in case of unexpected parent cycles.
    customFolders
        .filter { it.id !in visited }
        .sortedBy { it.name.lowercase() }
        .forEach { ordered += it }

    return ordered
}
