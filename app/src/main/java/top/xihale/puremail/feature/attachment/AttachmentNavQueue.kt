package top.xihale.puremail.feature.attachment

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import top.xihale.puremail.core.Attachment

/**
 * Identifies a single attachment entry in a horizontal attachment gallery queue.
 */
@Immutable
@Serializable
data class AttachmentQueueItem(
    val emailId: String? = null,
    val emlFilePath: String? = null,
    val attachmentIndex: Int,
    val filename: String,
    val mimeType: String,
    val sizeBytes: Double = 0.0,
) {
    val key: String
        get() = "${emailId.orEmpty()}|${emlFilePath.orEmpty()}|$attachmentIndex"
}

/**
 * Ordered snapshot of sibling attachments from a message, thread, or `.eml` file
 * used to back horizontal swipe navigation in [AttachmentPreviewScreen].
 */
@Immutable
@Serializable
data class AttachmentNavQueue(
    val items: List<AttachmentQueueItem>,
    val initialIndex: Int,
) {
    val safeInitialIndex: Int
        get() = if (items.isEmpty()) 0 else initialIndex.coerceIn(0, items.lastIndex)

    companion object {
        fun single(
            emailId: String? = null,
            emlFilePath: String? = null,
            attachmentIndex: Int,
            filename: String,
            mimeType: String,
            sizeBytes: Double = 0.0,
        ): AttachmentNavQueue =
            AttachmentNavQueue(
                items =
                    listOf(
                        AttachmentQueueItem(
                            emailId = emailId,
                            emlFilePath = emlFilePath,
                            attachmentIndex = attachmentIndex,
                            filename = filename,
                            mimeType = mimeType,
                            sizeBytes = sizeBytes,
                        ),
                    ),
                initialIndex = 0,
            )

        fun fromAttachments(
            emailId: String? = null,
            emlFilePath: String? = null,
            attachments: List<Attachment>,
            selectedAttachment: Attachment,
        ): AttachmentNavQueue {
            val selectedItem =
                AttachmentQueueItem(
                    emailId = emailId,
                    emlFilePath = emlFilePath,
                    attachmentIndex = selectedAttachment.index,
                    filename = selectedAttachment.filename,
                    mimeType = selectedAttachment.mimeType,
                    sizeBytes = selectedAttachment.size,
                )
            val queueItems =
                attachments.map { attachment ->
                    AttachmentQueueItem(
                        emailId = emailId,
                        emlFilePath = emlFilePath,
                        attachmentIndex = attachment.index,
                        filename = attachment.filename,
                        mimeType = attachment.mimeType,
                        sizeBytes = attachment.size,
                    )
                }
            return fromItems(items = queueItems, selected = selectedItem)
        }

        fun fromItems(
            items: List<AttachmentQueueItem>,
            selected: AttachmentQueueItem,
        ): AttachmentNavQueue {
            if (items.isEmpty()) {
                return AttachmentNavQueue(items = listOf(selected), initialIndex = 0)
            }
            val deduplicated = LinkedHashMap<String, AttachmentQueueItem>(items.size)
            for (item in items) {
                deduplicated.putIfAbsent(item.key, item)
            }
            val ordered = deduplicated.values.toList()
            val exactIndex = ordered.indexOfFirst { it.key == selected.key }
            if (exactIndex >= 0) {
                return AttachmentNavQueue(items = ordered, initialIndex = exactIndex)
            }
            return AttachmentNavQueue(items = listOf(selected), initialIndex = 0)
        }
    }
}

/**
 * Resolves the attachment gallery queue for [AttachmentPreviewScreen], falling back
 * cleanly to [fallbackItem] when [registeredQueue] is missing, empty, or evicted after
 * process death.
 */
internal fun resolveAttachmentQueue(
    registeredQueue: AttachmentNavQueue?,
    fallbackItem: AttachmentQueueItem,
): AttachmentNavQueue {
    if (registeredQueue != null && registeredQueue.items.isNotEmpty()) {
        return registeredQueue.copy(
            initialIndex = registeredQueue.initialIndex.coerceIn(0, registeredQueue.items.lastIndex),
        )
    }
    return AttachmentNavQueue(items = listOf(fallbackItem), initialIndex = 0)
}
