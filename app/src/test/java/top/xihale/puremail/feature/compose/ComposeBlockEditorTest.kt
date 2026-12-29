package top.xihale.puremail.feature.compose

import android.net.Uri
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Attachment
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
    fun `reopening draft with both inline image and regular attachment preserves both and sends matching cid html`() =
        runTest(testDispatcher) {
            val cacheDir = createTempDirectory("compose-inline-and-regular").toFile()
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val draftsMailbox =
                gateway
                    .listMailboxes("acc-1")
                    .first { it.role == MailboxRole.DRAFTS }
            val draftId = "draft-inline-regular-1"
            val base64Png = Base64.getEncoder().encodeToString(TINY_PNG_BYTES)
            val draftHtml =
                """<div style="font-family:sans-serif"><p>Intro text</p>""" +
                    """<p style="margin:12px 0"><img src="data:image/png;base64,$base64Png" alt="chart.png" style="width:100%;height:auto;" /></p>""" +
                    """<p>Closing text</p></div>"""
            gateway.seedEmail(
                email =
                    EmailSummary(
                        id = draftId,
                        accountId = "acc-1",
                        threadId = "thread-draft-inline-regular-1",
                        subject = "Quarterly report",
                        from = emptyList(),
                        to = listOf(Address(name = "Alice", email = "alice@example.com")),
                        preview = "Intro text",
                        receivedAt = 1_700_000_000_000.0,
                        hasAttachment = true,
                    ),
                mailboxId = draftsMailbox.id,
                body =
                    RenderedBody(
                        html = draftHtml,
                        text = "Intro text\n[Image: chart.png]\nClosing text",
                        attachments =
                            listOf(
                                Attachment(
                                    index = 0,
                                    filename = "report.pdf",
                                    mimeType = "application/pdf",
                                    size = 2048.0,
                                ),
                            ),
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
                            threadId = "thread-draft-inline-regular-1",
                            mailboxId = draftsMailbox.id,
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
            val imageBlock = imageBlocks.first()
            assertEquals("chart.png", imageBlock.filename)
            assertEquals(InlineImageDisplaySize.FULL, imageBlock.displaySize)
            assertEquals(1, state.inlineAttachments.size)
            assertEquals(1, state.regularAttachments.size)
            assertEquals("report.pdf", state.regularAttachments.first().filename)
            assertEquals(2, state.attachments.size)
            assertTrue(File(imageBlock.path).exists())
            assertTrue(ComposeAttachmentStaging.activePaths().contains(File(imageBlock.path).canonicalPath))

            vm.send()
            advanceUntilIdle()

            val sent = gateway.sentDrafts.last()
            assertEquals(2, sent.attachments.size)
            val sentInline = sent.attachments.firstOrNull { it.isInline }
            val sentRegular = sent.attachments.firstOrNull { !it.isInline }
            assertNotNull(sentInline)
            assertNotNull(sentRegular)
            assertEquals(imageBlock.contentId, sentInline!!.contentId)
            assertEquals("report.pdf", sentRegular!!.filename)
            assertTrue(sent.bodyHtml.orEmpty().contains("""src="cid:${imageBlock.contentId}""""))

            cacheDir.deleteRecursively()
        }

    @Test
    fun `process death restore preserves inline image blocks, display size, and inline MIME part on send`() =
        runTest(testDispatcher) {
            val cacheDir = createTempDirectory("compose-inline-process-death").toFile()
            val photoFile = createTempPng(cacheDir, "diagram.png")
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val handle = SavedStateHandle()
            val firstVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                    savedStateHandle = handle,
                    attachmentCacheDir = cacheDir,
                    ioDispatcher = testDispatcher,
                    attachmentUriReader = fakePhotoUriReader(photoFile),
                )
            advanceUntilIdle()

            firstVm.updateRecipientInput(RecipientField.TO, "alice@example.com")
            firstVm.commitRecipientInput(RecipientField.TO)
            firstVm.updateSubject("Process death inline image")
            val initialBlockId = firstVm.uiState.value.activeTextBlockId
            firstVm.updateTextBlockValue(initialBlockId, TextFieldValue("TopBottom", TextRange(3)))
            firstVm.insertInlinePhotoUris(listOf(Uri.fromFile(photoFile)))
            advanceUntilIdle()

            val originalImageBlock = firstVm.uiState.value.blocks[1] as ComposeBlock.InlineImage
            firstVm.resizeInlineImage(originalImageBlock.id, InlineImageDisplaySize.SMALL)
            advanceUntilIdle()

            assertNotNull(handle.get<String>(ComposeViewModel.KEY_BLOCKS))

            // Simulate Android process death with the same SavedStateHandle
            val recoveredVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                    savedStateHandle = handle,
                    attachmentCacheDir = cacheDir,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            val recovered = recoveredVm.uiState.value
            assertEquals(3, recovered.blocks.size)
            assertEquals("Top", (recovered.blocks[0] as ComposeBlock.Text).value.text)
            val restoredImage = recovered.blocks[1] as ComposeBlock.InlineImage
            assertEquals(originalImageBlock.contentId, restoredImage.contentId)
            assertEquals(originalImageBlock.path, restoredImage.path)
            assertEquals(InlineImageDisplaySize.SMALL, restoredImage.displaySize)
            assertEquals("Bottom", (recovered.blocks[2] as ComposeBlock.Text).value.text)
            assertEquals(1, recovered.inlineAttachments.size)
            assertEquals(originalImageBlock.contentId, recovered.inlineAttachments.first().contentId)
            assertTrue(ComposeAttachmentStaging.activePaths().contains(File(restoredImage.path).canonicalPath))

            // Saving and sending after process death retains the inline MIME part
            recoveredVm.saveDraft()
            advanceUntilIdle()
            val savedDraft = gateway.savedDrafts.last()
            assertEquals(1, savedDraft.attachments.count { it.isInline })
            assertTrue(savedDraft.bodyHtml.orEmpty().contains("""src="cid:${restoredImage.contentId}""""))

            recoveredVm.send()
            advanceUntilIdle()
            val sent = gateway.sentDrafts.last()
            assertEquals(1, sent.attachments.count { it.isInline })
            assertEquals(restoredImage.contentId, sent.attachments.first { it.isInline }.contentId)
            assertTrue(sent.bodyHtml.orEmpty().contains("""src="cid:${restoredImage.contentId}""""))
            assertTrue(sent.bodyHtml.orEmpty().contains("width:50%"))

            cacheDir.deleteRecursively()
        }

    @Test
    fun `process death restore removes broken inline image block cleanly when file is missing on disk`() =
        runTest(testDispatcher) {
            val cacheDir = createTempDirectory("compose-inline-missing").toFile()
            val photoFile = createTempPng(cacheDir, "vanished.png")
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 0))
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val handle = SavedStateHandle()
            val firstVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                    savedStateHandle = handle,
                    attachmentCacheDir = cacheDir,
                    autosaveDebounceMs = 60_000L,
                    ioDispatcher = testDispatcher,
                    attachmentUriReader = fakePhotoUriReader(photoFile),
                )
            runCurrent()

            val initialBlockId = firstVm.uiState.value.activeTextBlockId
            firstVm.updateTextBlockValue(initialBlockId, TextFieldValue("BeforeAfter", TextRange(6)))
            firstVm.insertInlinePhotoUris(listOf(Uri.fromFile(photoFile)))
            runCurrent()

            val stagedImage = firstVm.uiState.value.blocks[1] as ComposeBlock.InlineImage
            assertTrue(File(stagedImage.path).delete())

            val recoveredVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                    savedStateHandle = handle,
                    attachmentCacheDir = cacheDir,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            val recovered = recoveredVm.uiState.value
            assertTrue(recovered.blocks.filterIsInstance<ComposeBlock.InlineImage>().isEmpty())
            assertEquals(1, recovered.blocks.size)
            assertEquals("Before\nAfter", (recovered.blocks.first() as ComposeBlock.Text).value.text)
            assertEquals("Before\nAfter", recovered.body)
            assertTrue(recovered.inlineAttachments.isEmpty())
            assertEquals(listOf("vanished.png"), recovered.missingAttachmentNames)
            assertNotNull(recovered.errorResId)

            cacheDir.deleteRecursively()
        }

    @Test
    fun `process death restore falls back to KEY_BODY when KEY_BLOCKS is absent`() =
        runTest(testDispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings())
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            advanceUntilIdle()

            val legacyHandle =
                SavedStateHandle(
                    mapOf(
                        "compose_has_saved_state" to true,
                        "compose_subject" to "Legacy subject",
                        "compose_body" to "Legacy plain body",
                    ),
                )

            val recoveredVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                    savedStateHandle = legacyHandle,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            val recovered = recoveredVm.uiState.value
            assertEquals("Legacy subject", recovered.subject)
            assertEquals("Legacy plain body", recovered.body)
            assertEquals(1, recovered.blocks.size)
            assertEquals("Legacy plain body", (recovered.blocks.first() as ComposeBlock.Text).value.text)
        }

    @Test
    fun `undo send restores inline image blocks and retains inline attachment on subsequent send`() =
        runTest(testDispatcher) {
            val cacheDir = createTempDirectory("compose-inline-undo-send").toFile()
            val photoFile = createTempPng(cacheDir, "undo-photo.png")
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository(UserSettings(undoSendDelaySeconds = 5))
            val undoManager = UndoManager(backgroundScope)
            val repo = MailRepository(gateway, InMemorySecretStore(), settings, undoManager, backgroundScope)
            repo.boot()
            advanceUntilIdle()

            var reopenedParams: ComposeInitialParams? = null
            val firstVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = ComposeInitialParams(mode = ComposeMode.NEW),
                    savedStateHandle = SavedStateHandle(),
                    attachmentCacheDir = cacheDir,
                    ioDispatcher = testDispatcher,
                    attachmentUriReader = fakePhotoUriReader(photoFile),
                    onUndoSend = { reopenedParams = it },
                )
            advanceUntilIdle()

            firstVm.updateRecipientInput(RecipientField.TO, "alice@example.com")
            firstVm.commitRecipientInput(RecipientField.TO)
            firstVm.updateSubject("Undo send inline")
            val initialBlockId = firstVm.uiState.value.activeTextBlockId
            firstVm.updateTextBlockValue(initialBlockId, TextFieldValue("HelloWorld", TextRange(5)))
            firstVm.insertInlinePhotoUris(listOf(Uri.fromFile(photoFile)))
            advanceUntilIdle()

            val originalImageBlock = firstVm.uiState.value.blocks[1] as ComposeBlock.InlineImage
            firstVm.resizeInlineImage(originalImageBlock.id, InlineImageDisplaySize.FULL)
            advanceUntilIdle()

            firstVm.send()
            runCurrent()
            assertEquals(ComposeStatus.Sent, firstVm.uiState.value.status)
            assertEquals(0, gateway.sentDrafts.size)

            advanceTimeBy(2_000L)
            assertTrue(undoManager.undo())
            runCurrent()

            val restoredParams = reopenedParams
            assertNotNull(restoredParams)
            assertTrue(restoredParams!!.restoreExactPrefill)
            assertEquals(3, restoredParams.prefillBlocks.size)
            assertTrue(File(originalImageBlock.path).exists())

            val reopenedVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams = restoredParams,
                    savedStateHandle = SavedStateHandle(),
                    attachmentCacheDir = cacheDir,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            val reopened = reopenedVm.uiState.value
            assertEquals(3, reopened.blocks.size)
            assertEquals("Hello", (reopened.blocks[0] as ComposeBlock.Text).value.text)
            val reopenedImage = reopened.blocks[1] as ComposeBlock.InlineImage
            assertEquals(originalImageBlock.contentId, reopenedImage.contentId)
            assertEquals(originalImageBlock.path, reopenedImage.path)
            assertEquals(InlineImageDisplaySize.FULL, reopenedImage.displaySize)
            assertEquals("World", (reopened.blocks[2] as ComposeBlock.Text).value.text)
            assertEquals(1, reopened.inlineAttachments.size)
            assertTrue(ComposeAttachmentStaging.activePaths().contains(File(reopenedImage.path).canonicalPath))

            // Send again and let the undo window expire
            reopenedVm.send()
            runCurrent()
            advanceTimeBy(5_001L)
            advanceUntilIdle()

            assertEquals(1, gateway.sentDrafts.size)
            val sent = gateway.sentDrafts.last()
            assertEquals(1, sent.attachments.count { it.isInline })
            assertEquals(reopenedImage.contentId, sent.attachments.first { it.isInline }.contentId)
            assertTrue(sent.bodyHtml.orEmpty().contains("""src="cid:${reopenedImage.contentId}""""))
            assertTrue(sent.bodyHtml.orEmpty().contains("width:100%"))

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

    @Test
    fun `insertInlinePhotoUris does not create staging directory on main thread before ioDispatcher runs`() =
        runTest(testDispatcher) {
            val cacheDir = createTempDirectory("compose-inline-no-main-mkdirs").toFile()
            val photoFile = createTempPng(cacheDir, "lazy-dir.png")
            val inlineDir = File(cacheDir, ComposeAttachmentStaging.SUBDIR_INLINE_IMAGES)
            assertFalse("inline-images dir must not exist before test", inlineDir.exists())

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

            vm.insertInlinePhotoUris(listOf(Uri.fromFile(photoFile)))

            // Immediately after insertInlinePhotoUris returns (before ioDispatcher runs),
            // zero filesystem mkdirs() calls may have occurred on the calling main thread.
            assertFalse(
                "insertInlinePhotoUris must not call mkdirs() synchronously on the main thread",
                inlineDir.exists(),
            )

            advanceUntilIdle()

            assertTrue("inline-images dir should be created on ioDispatcher", inlineDir.exists())
            assertEquals(1, vm.uiState.value.inlineAttachments.size)

            cacheDir.deleteRecursively()
        }

    @Test
    fun `insertInlinePhotoUris preserves exact input URI order under varying per-photo delays`() =
        runTest(testDispatcher) {
            val cacheDir = createTempDirectory("compose-inline-order").toFile()
            val files =
                listOf("first.png", "second.png", "third.png", "fourth.png").map { name ->
                    createTempPng(cacheDir, name)
                }
            val delaysMs =
                mapOf(
                    "first.png" to 120L,
                    "second.png" to 60L,
                    "third.png" to 10L,
                    "fourth.png" to 80L,
                )
            val reader =
                object : ComposeAttachmentUriReader {
                    override fun queryMetadata(uri: Uri): PickedAttachmentMetadata {
                        val file = File(uri.path!!)
                        Thread.sleep(delaysMs[file.name] ?: 0L)
                        return PickedAttachmentMetadata(
                            filename = file.name,
                            mimeType = "image/png",
                            declaredSizeBytes = file.length(),
                        )
                    }

                    override fun openInputStream(uri: Uri): InputStream = File(uri.path!!).inputStream()
                }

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
                    ioDispatcher = Dispatchers.IO,
                    attachmentUriReader = reader,
                )
            advanceUntilIdle()

            vm.insertInlinePhotoUris(files.map { Uri.fromFile(it) })
            val deadline = System.currentTimeMillis() + 5_000L
            while (vm.uiState.value.hasPendingInlineImages && System.currentTimeMillis() < deadline) {
                runCurrent()
                Thread.sleep(10L)
            }
            advanceUntilIdle()

            val imageBlocks =
                vm.uiState.value.blocks
                    .filterIsInstance<ComposeBlock.InlineImage>()
            assertEquals(
                listOf("first.png", "second.png", "third.png", "fourth.png"),
                imageBlocks.map { it.filename },
            )

            cacheDir.deleteRecursively()
        }

    @Test
    fun `insertInlinePhotoUris rejects excess photos in deterministic URI order and deletes rejected staged files`() =
        runTest(testDispatcher) {
            val cacheDir = createTempDirectory("compose-inline-budget-order").toFile()
            val photo0 = createTempPng(cacheDir, "first.png")
            val photo1 = createTempPng(cacheDir, "second.png")
            val photo2 = createTempPng(cacheDir, "third.png")
            val existingFile = File(cacheDir, "existing.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }

            // Earlier photos take longer to stage than later photos, yet budget must be
            // allocated strictly in selection order (first.png and second.png fit, third.png rejected).
            val delaysMs =
                mapOf(
                    "first.png" to 120L,
                    "second.png" to 40L,
                    "third.png" to 5L,
                )
            val reader =
                object : ComposeAttachmentUriReader {
                    override fun queryMetadata(uri: Uri): PickedAttachmentMetadata {
                        val file = File(uri.path!!)
                        Thread.sleep(delaysMs[file.name] ?: 0L)
                        return PickedAttachmentMetadata(
                            filename = file.name,
                            mimeType = "image/png",
                            declaredSizeBytes = file.length(),
                        )
                    }

                    override fun openInputStream(uri: Uri): InputStream = File(uri.path!!).inputStream()
                }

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
                    ioDispatcher = Dispatchers.IO,
                    attachmentUriReader = reader,
                )
            advanceUntilIdle()

            val budgetForTwo = TINY_PNG_BYTES.size.toLong() * 2L
            vm.addAttachments(
                newAttachments =
                    listOf(
                        OutgoingAttachment(
                            path = existingFile.absolutePath,
                            filename = "existing.bin",
                            mimeType = "application/octet-stream",
                        ),
                    ),
                knownSizes = mapOf(existingFile.absolutePath to (MAX_COMPOSE_ATTACHMENT_BYTES - budgetForTwo)),
            )

            vm.insertInlinePhotoUris(listOf(Uri.fromFile(photo0), Uri.fromFile(photo1), Uri.fromFile(photo2)))
            val deadline = System.currentTimeMillis() + 5_000L
            while (vm.uiState.value.hasPendingInlineImages && System.currentTimeMillis() < deadline) {
                runCurrent()
                Thread.sleep(10L)
            }
            advanceUntilIdle()

            val finalState = vm.uiState.value
            val accepted = finalState.blocks.filterIsInstance<ComposeBlock.InlineImage>()
            assertEquals(listOf("first.png", "second.png"), accepted.map { it.filename })
            assertTrue(finalState.error != null || finalState.errorResId != null)
            assertTrue(
                "Expected rejected filename third.png to be reported in error",
                finalState.error.orEmpty().contains("third.png") || finalState.errorArg.orEmpty().contains("third.png"),
            )

            val stagedFiles =
                ComposeAttachmentStaging
                    .inlineImagesDir(cacheDir)
                    .listFiles()
                    .orEmpty()
            assertEquals("Rejected third.png staged file must be deleted from disk", 2, stagedFiles.size)
            assertFalse(stagedFiles.any { it.name.contains("third.png") })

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
