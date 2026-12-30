package top.xihale.puremail.feature.attachment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.navigation.RouteLaunchState

class AttachmentNavQueueTest {
    @Test
    fun fromAttachments_buildsOrderedQueueStartingAtSelectedIndex() {
        val attachments =
            listOf(
                Attachment(index = 0, filename = "photo_1.jpg", mimeType = "image/jpeg", size = 1024.0),
                Attachment(index = 1, filename = "receipt.jpg", mimeType = "image/jpeg", size = 2048.0),
                Attachment(index = 2, filename = "invoice.pdf", mimeType = "application/pdf", size = 4096.0),
            )

        val queue =
            AttachmentNavQueue.fromAttachments(
                emailId = "email-42",
                attachments = attachments,
                selectedAttachment = attachments[1],
            )

        assertEquals(3, queue.items.size)
        assertEquals(1, queue.initialIndex)
        assertEquals(1, queue.safeInitialIndex)
        assertEquals("receipt.jpg", queue.items[queue.initialIndex].filename)
        assertEquals("email-42", queue.items[0].emailId)
        assertNull(queue.items[0].emlFilePath)
    }

    @Test
    fun fromAttachments_supportsEmlFileSource() {
        val attachments =
            listOf(
                Attachment(index = 0, filename = "notes.txt", mimeType = "text/plain", size = 128.0),
                Attachment(index = 1, filename = "diagram.png", mimeType = "image/png", size = 5120.0),
            )

        val queue =
            AttachmentNavQueue.fromAttachments(
                emlFilePath = "/tmp/sample.eml",
                attachments = attachments,
                selectedAttachment = attachments[1],
            )

        assertEquals(2, queue.items.size)
        assertEquals(1, queue.initialIndex)
        assertNull(queue.items[1].emailId)
        assertEquals("/tmp/sample.eml", queue.items[1].emlFilePath)
    }

    @Test
    fun fromItems_deduplicatesByKeyAndPreservesOrder() {
        val first =
            AttachmentQueueItem(
                emailId = "email-1",
                attachmentIndex = 0,
                filename = "first.jpg",
                mimeType = "image/jpeg",
                sizeBytes = 100.0,
            )
        val duplicateFirst = first.copy(filename = "duplicate.jpg")
        val second =
            AttachmentQueueItem(
                emailId = "email-2",
                attachmentIndex = 0,
                filename = "second.pdf",
                mimeType = "application/pdf",
                sizeBytes = 200.0,
            )

        val queue =
            AttachmentNavQueue.fromItems(
                items = listOf(first, duplicateFirst, second),
                selected = second,
            )

        assertEquals(2, queue.items.size)
        assertEquals("first.jpg", queue.items[0].filename)
        assertEquals("second.pdf", queue.items[1].filename)
        assertEquals(1, queue.initialIndex)
    }

    @Test
    fun fromItems_fallsBackToSingleWhenEmptyOrSelectedMissing() {
        val selected =
            AttachmentQueueItem(
                emailId = "email-9",
                attachmentIndex = 3,
                filename = "missing.pdf",
                mimeType = "application/pdf",
                sizeBytes = 900.0,
            )
        val other =
            AttachmentQueueItem(
                emailId = "email-9",
                attachmentIndex = 0,
                filename = "other.jpg",
                mimeType = "image/jpeg",
                sizeBytes = 300.0,
            )

        val emptyFallback = AttachmentNavQueue.fromItems(items = emptyList(), selected = selected)
        assertEquals(1, emptyFallback.items.size)
        assertEquals(0, emptyFallback.initialIndex)
        assertEquals(selected, emptyFallback.items[0])

        val missingFallback = AttachmentNavQueue.fromItems(items = listOf(other), selected = selected)
        assertEquals(1, missingFallback.items.size)
        assertEquals(0, missingFallback.initialIndex)
        assertEquals(selected, missingFallback.items[0])
    }

    @Test
    fun resolveAttachmentQueue_usesRegisteredQueueAndClampsOutOfBoundsIndex() {
        val item0 =
            AttachmentQueueItem(
                emailId = "email-1",
                attachmentIndex = 0,
                filename = "a.jpg",
                mimeType = "image/jpeg",
            )
        val item1 =
            AttachmentQueueItem(
                emailId = "email-1",
                attachmentIndex = 1,
                filename = "b.jpg",
                mimeType = "image/jpeg",
            )
        val registered = AttachmentNavQueue(items = listOf(item0, item1), initialIndex = 99)

        val resolved = resolveAttachmentQueue(registeredQueue = registered, fallbackItem = item0)

        assertEquals(2, resolved.items.size)
        assertEquals(1, resolved.initialIndex)
    }

    @Test
    fun resolveAttachmentQueue_fallsBackToSingleItemWhenNullOrEmpty() {
        val fallback =
            AttachmentQueueItem(
                emailId = "email-7",
                attachmentIndex = 2,
                filename = "recovered.pdf",
                mimeType = "application/pdf",
                sizeBytes = 1024.0,
            )

        val fromNull = resolveAttachmentQueue(registeredQueue = null, fallbackItem = fallback)
        assertEquals(1, fromNull.items.size)
        assertEquals(0, fromNull.initialIndex)
        assertEquals(fallback, fromNull.items[0])

        val fromEmpty =
            resolveAttachmentQueue(
                registeredQueue = AttachmentNavQueue(items = emptyList(), initialIndex = 0),
                fallbackItem = fallback,
            )
        assertEquals(1, fromEmpty.items.size)
        assertEquals(0, fromEmpty.initialIndex)
        assertEquals(fallback, fromEmpty.items[0])
    }

    @Test
    fun routeLaunchState_evictsOldestAttachmentQueueBeyondLruCapacity() {
        val registeredIds =
            (1..10).map { i ->
                val queue =
                    AttachmentNavQueue.single(
                        emailId = "email-$i",
                        attachmentIndex = 0,
                        filename = "file_$i.jpg",
                        mimeType = "image/jpeg",
                    )
                RouteLaunchState.registerAttachmentQueue(queue)
            }

        assertNull(RouteLaunchState.getAttachmentQueue(null))
        assertNull(RouteLaunchState.getAttachmentQueue(registeredIds[0]))
        assertNull(RouteLaunchState.getAttachmentQueue(registeredIds[1]))
        for (i in 2 until registeredIds.size) {
            assertNotNull(RouteLaunchState.getAttachmentQueue(registeredIds[i]))
        }
    }
}
