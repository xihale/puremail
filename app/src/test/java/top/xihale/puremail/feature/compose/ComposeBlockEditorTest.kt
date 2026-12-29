package top.xihale.puremail.feature.compose

import android.net.Uri
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.core.EmailSummary
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.core.RenderedBody
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import java.io.File
import java.io.InputStream
import java.util.Base64
import kotlin.io.path.createTempDirectory

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ComposeBlockEditorTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createTempPng(
        dir: File,
        name: String = "photo.png",
    ): File {
        val file = File(dir, name)
        file.writeBytes(TINY_PNG_BYTES)
        return file
    }

    private fun fakePhotoUriReader(
        photoFile: File,
        mimeType: String = "image/png",
    ): ComposeAttachmentUriReader =
        object : ComposeAttachmentUriReader {
            override fun queryMetadata(uri: Uri): PickedAttachmentMetadata =
                PickedAttachmentMetadata(
                    filename = photoFile.name,
                    mimeType = mimeType,
                    declaredSizeBytes = photoFile.length(),
                )

            override fun openInputStream(uri: Uri): InputStream = photoFile.inputStream()
        }

    @Test
    fun `inserting inline photo splits text block, tracks inline attachment separately, and sends cid html`() =
        runTest(testDispatcher) {
            val cacheDir = createTempDirectory("compose-inline-send").toFile()
            val photoFile = createTempPng(cacheDir, "receipt.png")
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                    savedStateHandle = SavedStateHandle(),
                    attachmentCacheDir = cacheDir,
                    ioDispatcher = testDispatcher,
                    attachmentUriReader = fakePhotoUriReader(photoFile),
                )
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "alice@example.com")
            vm.commitRecipientInput(RecipientField.TO)
            vm.updateSubject("Receipt")
            val initialBlockId = vm.uiState.value.activeTextBlockId
            vm.updateTextBlockValue(initialBlockId, TextFieldValue("BeforeAfter", TextRange(6)))

            vm.insertInlinePhotoUris(listOf(Uri.fromFile(photoFile)))
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(3, state.blocks.size)
            assertEquals("Before", (state.blocks[0] as ComposeBlock.Text).value.text)
            val imageBlock = state.blocks[1] as ComposeBlock.InlineImage
            assertTrue(imageBlock.contentId.isNotBlank())
            assertEquals("receipt.png", imageBlock.filename)
            assertEquals("After", (state.blocks[2] as ComposeBlock.Text).value.text)
            assertTrue(state.regularAttachments.isEmpty())
            assertEquals(1, state.inlineAttachments.size)

            // Resize inline image to FULL and verify HTML width
            vm.resizeInlineImage(imageBlock.id, InlineImageDisplaySize.FULL)
            advanceUntilIdle()
            assertEquals(
                InlineImageDisplaySize.FULL,
                (vm.uiState.value.blocks[1] as ComposeBlock.InlineImage).displaySize,
            )

            vm.send()
            advanceUntilIdle()

            val sent = gateway.sentDrafts.last()
            assertTrue(sent.bodyHtml.orEmpty().contains("""src="cid:${imageBlock.contentId}""""))
            assertTrue(sent.bodyHtml.orEmpty().contains("width:100%"))
            assertTrue(sent.bodyText.contains("[Image: receipt.png]"))
            assertEquals(1, sent.attachments.size)
            assertTrue(sent.attachments.first().isInline)
            assertEquals(imageBlock.contentId, sent.attachments.first().contentId)

            cacheDir.deleteRecursively()
        }

    @Test
    fun `removing inline photo merges text blocks, prunes orphaned inline attachment, and undo restores it`() =
        runTest(testDispatcher) {
            val cacheDir = createTempDirectory("compose-inline-remove").toFile()
            val photoFile = createTempPng(cacheDir, "banner.png")
            val regularFile = File(cacheDir, "notes.txt").apply { writeText("hello") }
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings())
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                    savedStateHandle = SavedStateHandle(),
                    attachmentCacheDir = cacheDir,
                    ioDispatcher = testDispatcher,
                    attachmentUriReader = fakePhotoUriReader(photoFile),
                )
            advanceUntilIdle()

            val blockId = vm.uiState.value.activeTextBlockId
            vm.updateTextBlockValue(blockId, TextFieldValue("Top\nBottom", TextRange(3)))
            vm.addAttachments(
                listOf(
                    OutgoingAttachment(
                        path = regularFile.absolutePath,
                        filename = "notes.txt",
                        mimeType = "text/plain",
                    ),
                ),
            )
            vm.insertInlinePhotoUris(listOf(Uri.fromFile(photoFile)))
            advanceUntilIdle()

            val imageBlock = vm.uiState.value.blocks[1] as ComposeBlock.InlineImage
            assertEquals(1, vm.uiState.value.regularAttachments.size)
            assertEquals(1, vm.uiState.value.inlineAttachments.size)

            vm.removeInlineImage(imageBlock.id)
            advanceUntilIdle()

            val afterRemove = vm.uiState.value
            assertEquals(1, afterRemove.blocks.size)
            assertTrue(afterRemove.inlineAttachments.isEmpty())
            assertEquals(1, afterRemove.regularAttachments.size)
            assertTrue(afterRemove.canUndoBody)

            // Undo restores both the image block and its inline attachment
            vm.undoBody()
            advanceUntilIdle()
            val afterUndo = vm.uiState.value
            assertEquals(3, afterUndo.blocks.size)
            assertEquals(1, afterUndo.inlineAttachments.size)
            assertEquals(imageBlock.contentId, afterUndo.inlineAttachments.first().contentId)

            cacheDir.deleteRecursively()
        }

    @Test
    fun `reopening draft with inline data uri image restores image block and staged inline attachment`() =
        runTest(testDispatcher) {
            val cacheDir = createTempDirectory("compose-inline-reopen").toFile()
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings())
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val draftsMailbox =
                gateway
                    .listMailboxes("acc-1")
                    .first { it.role == MailboxRole.DRAFTS }
            val draftId = "draft-inline-1"
            val base64Png = Base64.getEncoder().encodeToString(TINY_PNG_BYTES)
            val draftHtml =
                """<div style="font-family:sans-serif"><p>Check <u>this</u>:</p>""" +
                    """<p style="margin:12px 0"><img src="data:image/png;base64,$base64Png" alt="snapshot.png" style="width:50%;height:auto;" /></p>""" +
                    """<ol><li>First item</li></ol></div>"""
            gateway.seedEmail(
                email =
                    EmailSummary(
                        id = draftId,
                        accountId = "acc-1",
                        threadId = "thread-draft-inline-1",
                        subject = "Inline draft",
                        from = emptyList(),
                        to = emptyList(),
                        preview = "Check this",
                        receivedAt = 1_700_000_000_000.0,
                        hasAttachment = false,
                    ),
                mailboxId = draftsMailbox.id,
                body =
                    RenderedBody(
                        html = draftHtml,
                        text = "Check this:\n[Image: snapshot.png]\n1. First item",
                        attachments = emptyList(),
                    ),
            )

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.EDIT_DRAFT,
                            draftEmailId = draftId,
                            accountId = "acc-1",
                        ),
                    savedStateHandle = SavedStateHandle(),
                    attachmentCacheDir = cacheDir,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            val state = vm.uiState.value
            val imageBlocks = state.blocks.filterIsInstance<ComposeBlock.InlineImage>()
            assertEquals(1, imageBlocks.size)
            assertEquals("snapshot.png", imageBlocks.first().filename)
            assertEquals(InlineImageDisplaySize.SMALL, imageBlocks.first().displaySize)
            assertTrue(File(imageBlocks.first().path).exists())
            assertEquals(1, state.inlineAttachments.size)
            assertTrue(state.regularAttachments.isEmpty())
            assertTrue(state.body.contains("++this++"))
            assertTrue(state.body.contains("1. First item"))

            cacheDir.deleteRecursively()
        }

    @Test
    fun `insertInlinePhotoUris inserts pending placeholder immediately, blocks send and close, and replaces in-place`() =
        runTest(testDispatcher) {
            val cacheDir = createTempDirectory("compose-inline-pending").toFile()
            val photoFile = createTempPng(cacheDir, "portrait.png")
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                    savedStateHandle = SavedStateHandle(),
                    attachmentCacheDir = cacheDir,
                    ioDispatcher = testDispatcher,
                    attachmentUriReader = fakePhotoUriReader(photoFile),
                )
            advanceUntilIdle()

            vm.updateRecipientInput(RecipientField.TO, "alice@example.com")
            vm.commitRecipientInput(RecipientField.TO)
            vm.updateSubject("Pending test")
            val initialBlockId = vm.uiState.value.activeTextBlockId
            vm.updateTextBlockValue(initialBlockId, TextFieldValue("IntroOutro", TextRange(5)))

            vm.insertInlinePhotoUris(listOf(Uri.fromFile(photoFile)))

            // Before ioDispatcher runs, placeholder is already inserted at cursor
            val pendingState = vm.uiState.value
            assertTrue(pendingState.hasPendingInlineImages)
            assertTrue(pendingState.isStagingAttachments)
            assertEquals(3, pendingState.blocks.size)
            assertEquals("Intro", (pendingState.blocks[0] as ComposeBlock.Text).value.text)
            val pendingBlock = pendingState.blocks[1] as ComposeBlock.PendingInlineImage
            assertEquals("Outro", (pendingState.blocks[2] as ComposeBlock.Text).value.text)

            // Pending block is omitted from HTML and plain text serialization
            val pendingHtml = ComposeRichText.toHtml(pendingState.blocks)
            assertFalse(pendingHtml.contains("<img"))
            val pendingPlain = ComposeRichText.toPlainText(pendingState.blocks)
            assertFalse(pendingPlain.contains("[Image:"))

            // Send and prepareToClose are blocked while pending inline image processes
            vm.send()
            assertTrue(gateway.sentDrafts.isEmpty())
            val closeResult = vm.prepareToClose()
            assertTrue(closeResult is ComposeCloseResult.Blocked)
            assertEquals(
                ComposeCloseBlockReason.STAGING_ATTACHMENTS_IN_PROGRESS,
                (closeResult as ComposeCloseResult.Blocked).reason,
            )

            // User can keep typing in the text block below the placeholder while processing
            val activeAfterId = pendingState.activeTextBlockId
            vm.updateTextBlockValue(activeAfterId, TextFieldValue("Outro + typed", TextRange(13)))

            advanceUntilIdle()

            val completedState = vm.uiState.value
            assertFalse(completedState.hasPendingInlineImages)
            assertFalse(completedState.isStagingAttachments)
            assertEquals(3, completedState.blocks.size)
            val imageBlock = completedState.blocks[1] as ComposeBlock.InlineImage
            assertEquals(pendingBlock.id, imageBlock.id)
            assertEquals("portrait.png", imageBlock.filename)
            assertEquals("Outro + typed", (completedState.blocks[2] as ComposeBlock.Text).value.text)

            // Send now succeeds
            vm.send()
            advanceUntilIdle()
            assertEquals(1, gateway.sentDrafts.size)

            cacheDir.deleteRecursively()
        }

    @Test
    fun `canceling one pending inline photo removes only that card and cleans up while remaining photos finish`() =
        runTest(testDispatcher) {
            val cacheDir = createTempDirectory("compose-inline-cancel").toFile()
            val photo1 = createTempPng(cacheDir, "first.png")
            val photo2 = createTempPng(cacheDir, "second.png")
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings())
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val reader =
                object : ComposeAttachmentUriReader {
                    override fun queryMetadata(uri: Uri): PickedAttachmentMetadata {
                        val file = File(uri.path!!)
                        return PickedAttachmentMetadata(
                            filename = file.name,
                            mimeType = "image/png",
                            declaredSizeBytes = file.length(),
                        )
                    }

                    override fun openInputStream(uri: Uri): InputStream = File(uri.path!!).inputStream()
                }

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                    savedStateHandle = SavedStateHandle(),
                    attachmentCacheDir = cacheDir,
                    ioDispatcher = testDispatcher,
                    attachmentUriReader = reader,
                )
            advanceUntilIdle()

            vm.insertInlinePhotoUris(listOf(Uri.fromFile(photo1), Uri.fromFile(photo2)))

            val pendingBlocks =
                vm.uiState.value.blocks
                    .filterIsInstance<ComposeBlock.PendingInlineImage>()
            assertEquals(2, pendingBlocks.size)

            // Cancel only the first placeholder before processing runs
            vm.cancelPendingInlineImage(pendingBlocks[0].id)
            advanceUntilIdle()

            val finalState = vm.uiState.value
            assertFalse(finalState.isStagingAttachments)
            val images = finalState.blocks.filterIsInstance<ComposeBlock.InlineImage>()
            assertEquals(1, images.size)
            assertEquals(pendingBlocks[1].id, images[0].id)
            assertEquals("second.png", images[0].filename)
            assertEquals(1, finalState.inlineAttachments.size)

            // Only the surviving photo exists in the inline-images staging directory
            val stagedDir = ComposeAttachmentStaging.inlineImagesDir(cacheDir)
            assertEquals(1, stagedDir.listFiles().orEmpty().size)

            cacheDir.deleteRecursively()
        }

    @Test
    fun `unreadable and oversized inline photos remove placeholders and report error`() =
        runTest(testDispatcher) {
            val cacheDir = createTempDirectory("compose-inline-errors").toFile()
            val photoFile = createTempPng(cacheDir, "extra.png")
            val existingFile = File(cacheDir, "existing.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings())
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val unreadableUri = Uri.parse("content://test/unreadable.jpg")
            val photoUri = Uri.fromFile(photoFile)
            val reader =
                object : ComposeAttachmentUriReader {
                    override fun queryMetadata(uri: Uri): PickedAttachmentMetadata =
                        if (uri == unreadableUri) {
                            PickedAttachmentMetadata("unreadable.jpg", "image/jpeg", 1024L)
                        } else {
                            PickedAttachmentMetadata("extra.png", "image/png", photoFile.length())
                        }

                    override fun openInputStream(uri: Uri): InputStream? = if (uri == unreadableUri) null else photoFile.inputStream()
                }

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                    savedStateHandle = SavedStateHandle(),
                    attachmentCacheDir = cacheDir,
                    ioDispatcher = testDispatcher,
                    attachmentUriReader = reader,
                )
            advanceUntilIdle()

            vm.insertInlinePhotoUris(listOf(unreadableUri))
            advanceUntilIdle()
            assertFalse(vm.uiState.value.hasPendingInlineImages)
            assertTrue(
                vm.uiState.value.inlineAttachments
                    .isEmpty(),
            )
            assertTrue(vm.uiState.value.error != null || vm.uiState.value.errorResId != null)

            // Fill total attachment budget to MAX_COMPOSE_ATTACHMENT_BYTES so the next inline photo is rejected as oversized
            vm.clearError()
            vm.addAttachments(
                newAttachments =
                    listOf(
                        OutgoingAttachment(
                            path = existingFile.absolutePath,
                            filename = "existing.bin",
                            mimeType = "application/octet-stream",
                        ),
                    ),
                knownSizes = mapOf(existingFile.absolutePath to MAX_COMPOSE_ATTACHMENT_BYTES),
            )
            vm.insertInlinePhotoUris(listOf(photoUri))
            advanceUntilIdle()
            assertFalse(vm.uiState.value.hasPendingInlineImages)
            assertTrue(
                vm.uiState.value.inlineAttachments
                    .isEmpty(),
            )
            assertTrue(vm.uiState.value.error != null || vm.uiState.value.errorResId != null)
            assertTrue(
                ComposeAttachmentStaging
                    .inlineImagesDir(cacheDir)
                    .listFiles()
                    .orEmpty()
                    .isEmpty(),
            )

            cacheDir.deleteRecursively()
        }

    companion object {
        // Minimal valid 1x1 transparent PNG
        private val TINY_PNG_BYTES: ByteArray =
            byteArrayOf(
                0x89.toByte(),
                0x50,
                0x4E,
                0x47,
                0x0D,
                0x0A,
                0x1A,
                0x0A,
                0x00,
                0x00,
                0x00,
                0x0D,
                0x49,
                0x48,
                0x44,
                0x52,
                0x00,
                0x00,
                0x00,
                0x01,
                0x00,
                0x00,
                0x00,
                0x01,
                0x08,
                0x06,
                0x00,
                0x00,
                0x00,
                0x1F,
                0x15,
                0xC4.toByte(),
                0x89.toByte(),
                0x00,
                0x00,
                0x00,
                0x0A,
                0x49,
                0x44,
                0x41,
                0x54,
                0x78,
                0x9C.toByte(),
                0x63,
                0x00,
                0x01,
                0x00,
                0x00,
                0x05,
                0x00,
                0x01,
                0x0D,
                0x0A,
                0x2D,
                0xB4.toByte(),
                0x00,
                0x00,
                0x00,
                0x00,
                0x49,
                0x45,
                0x4E,
                0x44,
                0xAE.toByte(),
                0x42,
                0x60,
                0x82.toByte(),
            )
    }
}
