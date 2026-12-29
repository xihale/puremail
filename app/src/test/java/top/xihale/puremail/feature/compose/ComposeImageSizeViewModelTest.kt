package top.xihale.puremail.feature.compose

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import top.xihale.puremail.R
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposeImageSizeViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun writePhotoPng(
        dir: File,
        name: String,
        width: Int = 2400,
        height: Int = 1200,
    ): File {
        val file = File(dir, name)
        val bmp = createBitmap(width, height)
        try {
            val pixels = IntArray(width * height)
            val rng = java.util.Random(42L)
            for (y in 0 until height) {
                val rowOffset = y * width
                val baseG = (y * 255 / height.coerceAtLeast(1)) and 0xFF
                for (x in 0 until width) {
                    val baseR = (x * 255 / width.coerceAtLeast(1)) and 0xFF
                    val noise = rng.nextInt(96) - 48
                    val r = (baseR + noise).coerceIn(0, 255)
                    val g = (baseG + noise).coerceIn(0, 255)
                    val b = (((baseR + baseG) / 2) + rng.nextInt(96) - 48).coerceIn(0, 255)
                    pixels[rowOffset + x] = Color.rgb(r, g, b)
                }
            }
            bmp.setPixels(pixels, 0, width, 0, 0, width, height)
            file.outputStream().use { out ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            bmp.recycle()
        }
        return file
    }

    @Test
    fun `reversible preset switching preserves original quality and skips non-photo GIF and SVG attachments`() =
        runTest(testDispatcher) {
            val stagingRoot = createTempDirectory("compose-img-size-vm").toFile()
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val settings = InMemorySettingsRepository()
                val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = testDispatcher,
                    )
                advanceUntilIdle()

                val pickedDir = ComposeAttachmentStaging.pickedDir(stagingRoot)
                val photoFile = writePhotoPng(pickedDir, "site_walkthrough.png", width = 2400, height = 1200)
                val gifFile = File(pickedDir, "reaction.gif").apply { writeBytes(ByteArray(4096) { 1 }) }
                val svgFile = File(pickedDir, "logo.svg").apply { writeText("<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>") }
                val pdfFile = File(pickedDir, "notes.pdf").apply { writeBytes(ByteArray(8192) { 2 }) }

                val photoAtt = OutgoingAttachment(photoFile.absolutePath, "site_walkthrough.png", "image/png")
                val gifAtt = OutgoingAttachment(gifFile.absolutePath, "reaction.gif", "image/gif")
                val svgAtt = OutgoingAttachment(svgFile.absolutePath, "logo.svg", "image/svg+xml")
                val pdfAtt = OutgoingAttachment(pdfFile.absolutePath, "notes.pdf", "application/pdf")

                vm.addAttachments(listOf(photoAtt, gifAtt, svgAtt, pdfAtt))
                advanceUntilIdle()

                val initial = vm.uiState.value
                assertEquals(ComposeImageSizePreset.ACTUAL, initial.imageSizePreset)
                assertTrue(initial.hasCompressibleImageAttachments)
                assertEquals(1, initial.compressibleImageAttachmentCount)
                val originalPhotoSize = initial.attachmentSizes[photoAtt.path]!!
                assertEquals(photoFile.length(), originalPhotoSize)

                // Open sheet and verify 4 presets are populated
                vm.openImageSizeSheet()
                advanceUntilIdle()
                val sheet = vm.uiState.value.imageSizeSheetState
                assertNotNull(sheet)
                assertEquals(1, sheet!!.photoCount)
                assertEquals(4, sheet.options.size)
                assertFalse(sheet.isComputing)

                // Switch to LARGE
                vm.selectImageSizePreset(ComposeImageSizePreset.LARGE)
                advanceUntilIdle()
                val largeState = vm.uiState.value
                assertEquals(ComposeImageSizePreset.LARGE, largeState.imageSizePreset)
                assertNull(largeState.imageSizeSheetState)
                val largePhoto = largeState.regularAttachments.first { it.filename.startsWith("site_walkthrough") }
                assertEquals("site_walkthrough.jpg", largePhoto.filename)
                assertEquals("image/jpeg", largePhoto.mimeType)
                assertNotEquals(photoFile.absolutePath, largePhoto.path)
                val largePhotoSize = largeState.attachmentSizes[largePhoto.path]!!
                assertTrue("Large preset should shrink PNG photo", largePhotoSize < originalPhotoSize)

                // Non-compressible attachments must remain untouched
                assertTrue(largeState.attachments.any { it.path == gifFile.absolutePath })
                assertTrue(largeState.attachments.any { it.path == svgFile.absolutePath })
                assertTrue(largeState.attachments.any { it.path == pdfFile.absolutePath })

                // Switch to SMALL
                vm.selectImageSizePreset(ComposeImageSizePreset.SMALL)
                advanceUntilIdle()
                val smallState = vm.uiState.value
                assertEquals(ComposeImageSizePreset.SMALL, smallState.imageSizePreset)
                val smallPhoto = smallState.regularAttachments.first { it.filename.startsWith("site_walkthrough") }
                val smallPhotoSize = smallState.attachmentSizes[smallPhoto.path]!!
                assertTrue("Small preset should shrink further than Large", smallPhotoSize < largePhotoSize)

                // Switch back to ACTUAL -> restores exact original file path, filename, mimeType, and size
                vm.selectImageSizePreset(ComposeImageSizePreset.ACTUAL)
                advanceUntilIdle()
                val restoredState = vm.uiState.value
                assertEquals(ComposeImageSizePreset.ACTUAL, restoredState.imageSizePreset)
                val restoredPhoto = restoredState.regularAttachments.first { it.filename == "site_walkthrough.png" }
                assertEquals(photoFile.absolutePath, restoredPhoto.path)
                assertEquals("image/png", restoredPhoto.mimeType)
                assertEquals(originalPhotoSize, restoredState.attachmentSizes[restoredPhoto.path])
                assertTrue("Original photo file must remain intact", photoFile.exists())

                // Discarding draft cleans up original and resized staged files
                val largeFile = File(largePhoto.path)
                val smallFile = File(smallPhoto.path)
                assertTrue(largeFile.exists())
                assertTrue(smallFile.exists())
                vm.discardDraft()
                advanceUntilIdle()
                assertFalse("Original staged photo should be deleted on discard", photoFile.exists())
                assertFalse("Large staged variant should be deleted on discard", largeFile.exists())
                assertFalse("Small staged variant should be deleted on discard", smallFile.exists())
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `over-limit photo batch holds pending images, opens recovery sheet with recommended preset, and promotes on selection`() =
        runTest(testDispatcher) {
            val stagingRoot = createTempDirectory("compose-overlimit-recovery").toFile()
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val settings = InMemorySettingsRepository()
                val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = testDispatcher,
                    )
                advanceUntilIdle()

                val pickedDir = ComposeAttachmentStaging.pickedDir(stagingRoot)
                val photo1 = writePhotoPng(pickedDir, "vacation_1.png", width = 2400, height = 1200)
                val photo2 = writePhotoPng(pickedDir, "vacation_2.png", width = 2400, height = 1200)

                val att1 = OutgoingAttachment(photo1.absolutePath, "vacation_1.png", "image/png")
                val att2 = OutgoingAttachment(photo2.absolutePath, "vacation_2.png", "image/png")

                // Simulate two 15 MB photos (30 MB combined > 25 MiB limit)
                val simulatedOriginalSize = 15L * 1024L * 1024L
                vm.addAttachments(
                    newAttachments = listOf(att1, att2),
                    knownSizes =
                        mapOf(
                            att1.path to simulatedOriginalSize,
                            att2.path to simulatedOriginalSize,
                        ),
                )
                advanceUntilIdle()

                // Photo 2 should be held (not deleted!), and recovery sheet should open with LARGE recommended
                assertTrue("Pending photo file must not be deleted", photo2.exists())
                val sheet = vm.uiState.value.imageSizeSheetState
                assertNotNull("Recovery sheet should open automatically", sheet)
                assertTrue(sheet!!.isOverLimitRecovery)
                assertEquals(2, sheet.photoCount)
                assertEquals(ComposeImageSizePreset.LARGE, sheet.recommendedPreset)
                assertEquals(ComposeImageSizePreset.LARGE, sheet.selectedPreset)
                assertTrue(sheet.options.first { it.preset == ComposeImageSizePreset.ACTUAL }.isOverLimit)
                assertFalse(sheet.options.first { it.preset == ComposeImageSizePreset.LARGE }.isOverLimit)
                assertNull("Oversized error should not be shown when recovery fits", vm.uiState.value.errorResId)

                // Selecting LARGE promotes both photos under 25 MiB
                vm.selectImageSizePreset(ComposeImageSizePreset.LARGE)
                advanceUntilIdle()

                val afterSelect = vm.uiState.value
                assertNull(afterSelect.imageSizeSheetState)
                assertEquals(ComposeImageSizePreset.LARGE, afterSelect.imageSizePreset)
                assertEquals(2, afterSelect.regularAttachments.size)
                assertTrue(afterSelect.totalAttachmentBytes < MAX_COMPOSE_ATTACHMENT_BYTES)
                assertFalse(afterSelect.isAttachmentsOverLimit)
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `over-limit photo batch rejects with oversized error when even Small exceeds 25 MiB`() =
        runTest(testDispatcher) {
            val stagingRoot = createTempDirectory("compose-overlimit-unrecoverable").toFile()
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val settings = InMemorySettingsRepository()
                val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = testDispatcher,
                    )
                advanceUntilIdle()

                val pickedDir = ComposeAttachmentStaging.pickedDir(stagingRoot)
                // Existing 25 MiB PDF consumes the entire attachment budget
                val pdfFile = File(pickedDir, "huge_deck.pdf").apply { writeBytes(ByteArray(128)) }
                val pdfAtt = OutgoingAttachment(pdfFile.absolutePath, "huge_deck.pdf", "application/pdf")
                vm.addAttachments(
                    newAttachments = listOf(pdfAtt),
                    knownSizes = mapOf(pdfAtt.path to MAX_COMPOSE_ATTACHMENT_BYTES),
                )
                advanceUntilIdle()

                val photoFile = writePhotoPng(pickedDir, "extra_photo.png", width = 1200, height = 800)
                val photoAtt = OutgoingAttachment(photoFile.absolutePath, "extra_photo.png", "image/png")
                vm.addAttachments(
                    newAttachments = listOf(photoAtt),
                    knownSizes = mapOf(photoAtt.path to photoFile.length()),
                )
                advanceUntilIdle()

                // Even Small cannot fit on top of a 25 MiB PDF -> sheet does not open, file deleted, error shown
                assertNull(vm.uiState.value.imageSizeSheetState)
                assertFalse("Unrecoverable pending photo should be deleted", photoFile.exists())
                assertEquals(R.string.compose_error_attachment_too_large, vm.uiState.value.errorResId)
                assertEquals("extra_photo.png", vm.uiState.value.errorArg)
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `dismissing over-limit recovery sheet deletes held pending photo files`() =
        runTest(testDispatcher) {
            val stagingRoot = createTempDirectory("compose-overlimit-dismiss").toFile()
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val settings = InMemorySettingsRepository()
                val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = testDispatcher,
                    )
                advanceUntilIdle()

                val pickedDir = ComposeAttachmentStaging.pickedDir(stagingRoot)
                val hugePhoto = writePhotoPng(pickedDir, "huge_single.png", width = 2400, height = 1200)
                val att = OutgoingAttachment(hugePhoto.absolutePath, "huge_single.png", "image/png")

                vm.addAttachments(
                    newAttachments = listOf(att),
                    knownSizes = mapOf(att.path to MAX_COMPOSE_ATTACHMENT_BYTES + 1024L),
                )
                advanceUntilIdle()

                assertNotNull(vm.uiState.value.imageSizeSheetState)
                assertTrue(hugePhoto.exists())

                vm.dismissImageSizeSheet()
                advanceUntilIdle()

                assertNull(vm.uiState.value.imageSizeSheetState)
                assertTrue(
                    vm.uiState.value.attachments
                        .isEmpty(),
                )
                assertFalse("Dismissed pending photo file should be deleted", hugePhoto.exists())
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `openImageSizeSheet performs zero main-thread IO and decodes each uncached photo at most once`() =
        runTest(testDispatcher) {
            val stagingRoot = createTempDirectory("compose-img-single-pass-vm").toFile()
            val decodeCount = AtomicInteger(0)
            val probeCount = AtomicInteger(0)
            ComposeImageCompressor.onFullDecodeObserver = { decodeCount.incrementAndGet() }
            ComposeImageCompressor.onHeaderProbeObserver = { probeCount.incrementAndGet() }
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val settings = InMemorySettingsRepository()
                val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = testDispatcher,
                    )
                advanceUntilIdle()

                val pickedDir = ComposeAttachmentStaging.pickedDir(stagingRoot)
                val photos =
                    (1..3).map { index ->
                        val file = writePhotoPng(pickedDir, "batch_$index.png", width = 2400, height = 1200)
                        OutgoingAttachment(file.absolutePath, "batch_$index.png", "image/png")
                    }
                vm.addAttachments(photos)
                advanceUntilIdle()

                decodeCount.set(0)
                probeCount.set(0)

                // Invoke openImageSizeSheet synchronously without running background coroutines
                vm.openImageSizeSheet()

                assertEquals("openImageSizeSheet must perform zero header probes on main thread", 0, probeCount.get())
                assertEquals("openImageSizeSheet must perform zero full decodes on main thread", 0, decodeCount.get())

                val immediateSheet = vm.uiState.value.imageSizeSheetState
                assertNotNull("Sheet state should be emitted immediately on main thread", immediateSheet)
                assertTrue("Initial sheet should report isComputing = true", immediateSheet!!.isComputing)
                assertFalse(immediateSheet.options.first { it.preset == ComposeImageSizePreset.ACTUAL }.isEstimated)
                assertTrue(immediateSheet.options.first { it.preset == ComposeImageSizePreset.LARGE }.isEstimated)
                assertTrue(immediateSheet.options.first { it.preset == ComposeImageSizePreset.MEDIUM }.isEstimated)
                assertTrue(immediateSheet.options.first { it.preset == ComposeImageSizePreset.SMALL }.isEstimated)

                // Complete off-thread single-pass computation
                advanceUntilIdle()

                assertEquals("Exact sizing for 3 photos should perform 3 full decodes (1*N), not 9", 3, decodeCount.get())
                assertEquals("Exact sizing for 3 photos should perform 3 header probes (1*N), not 9", 3, probeCount.get())

                val exactSheet = vm.uiState.value.imageSizeSheetState
                assertNotNull(exactSheet)
                assertFalse("Sheet should finish computing", exactSheet!!.isComputing)
                assertTrue(exactSheet.options.none { it.isEstimated })

                // Reopening the sheet should reuse cached variants with zero additional decodes
                vm.dismissImageSizeSheet()
                vm.openImageSizeSheet()
                val reopenedImmediate = vm.uiState.value.imageSizeSheetState
                assertNotNull(reopenedImmediate)
                assertFalse("Reopened sheet with cached variants should not show computing", reopenedImmediate!!.isComputing)
                assertTrue(reopenedImmediate.options.none { it.isEstimated })

                advanceUntilIdle()
                assertEquals("Reopening sheet should perform 0 additional full decodes", 3, decodeCount.get())
                assertEquals("Reopening sheet should perform 0 additional header probes", 3, probeCount.get())
            } finally {
                ComposeImageCompressor.onFullDecodeObserver = null
                ComposeImageCompressor.onHeaderProbeObserver = null
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `over-limit recovery decodes each photo once and dismissing before completion cleans up`() =
        runTest(testDispatcher) {
            val stagingRoot = createTempDirectory("compose-overlimit-single-pass").toFile()
            val decodeCount = AtomicInteger(0)
            ComposeImageCompressor.onFullDecodeObserver = { decodeCount.incrementAndGet() }
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val settings = InMemorySettingsRepository()
                val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = testDispatcher,
                    )
                advanceUntilIdle()

                val pickedDir = ComposeAttachmentStaging.pickedDir(stagingRoot)
                val p1 = writePhotoPng(pickedDir, "over_1.png", width = 2400, height = 1200)
                val p2 = writePhotoPng(pickedDir, "over_2.png", width = 2400, height = 1200)
                val p3 = writePhotoPng(pickedDir, "over_3.png", width = 2400, height = 1200)
                val att1 = OutgoingAttachment(p1.absolutePath, "over_1.png", "image/png")
                val att2 = OutgoingAttachment(p2.absolutePath, "over_2.png", "image/png")
                val att3 = OutgoingAttachment(p3.absolutePath, "over_3.png", "image/png")
                val simulatedSize = 10L * 1024L * 1024L

                decodeCount.set(0)
                vm.addAttachments(
                    newAttachments = listOf(att1, att2, att3),
                    knownSizes =
                        mapOf(
                            att1.path to simulatedSize,
                            att2.path to simulatedSize,
                            att3.path to simulatedSize,
                        ),
                )
                advanceUntilIdle()

                assertEquals("Over-limit recovery for 3 photos should perform 3 full decodes (1*N)", 3, decodeCount.get())
                assertNotNull(vm.uiState.value.imageSizeSheetState)

                // Open sheet on a fresh photo and cancel via dismissImageSizeSheet before ioDispatcher runs
                vm.dismissImageSizeSheet()
                advanceUntilIdle()
                val resizedDir = ComposeAttachmentStaging.resizedImagesDir(stagingRoot)
                val existingResizedCount = resizedDir.listFiles().orEmpty().size

                val p4 = writePhotoPng(pickedDir, "cancel_4.png", width = 2400, height = 1200)
                val att4 = OutgoingAttachment(p4.absolutePath, "cancel_4.png", "image/png")
                vm.addAttachments(listOf(att4))
                advanceUntilIdle()

                decodeCount.set(0)
                vm.openImageSizeSheet()
                // Cancel immediately before background coroutine executes
                vm.dismissImageSizeSheet()
                advanceUntilIdle()

                assertNull(vm.uiState.value.imageSizeSheetState)
                assertEquals("Cancelled computation should not decode uncached photo", 0, decodeCount.get())
                assertEquals(
                    "Cancelled computation should not leave extra temp files",
                    existingResizedCount,
                    resizedDir.listFiles().orEmpty().size,
                )
            } finally {
                ComposeImageCompressor.onFullDecodeObserver = null
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `send schedule and saveDraft are blocked while applying image size preset and succeed after completion`() =
        runTest(testDispatcher) {
            val stagingRoot = createTempDirectory("compose-img-send-guard").toFile()
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val settings = InMemorySettingsRepository()
                val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = testDispatcher,
                    )
                advanceUntilIdle()

                vm.updateRecipientInput(RecipientField.TO, "alex@studio.co")
                vm.updateSubject("Site visit photos")
                vm.updateBody("Attached")

                val pickedDir = ComposeAttachmentStaging.pickedDir(stagingRoot)
                val photoFile = writePhotoPng(pickedDir, "walkthrough.png", width = 2400, height = 1200)
                val photoAtt = OutgoingAttachment(photoFile.absolutePath, "walkthrough.png", "image/png")
                vm.addAttachments(listOf(photoAtt))
                advanceUntilIdle()

                // Start applying MEDIUM preset without advancing coroutine dispatcher
                vm.selectImageSizePreset(ComposeImageSizePreset.MEDIUM)

                val busyState = vm.uiState.value
                assertTrue("isApplyingImageSizePreset should be true while encoding", busyState.isApplyingImageSizePreset)
                assertTrue("isProcessingAttachments should cover active preset compression", busyState.isProcessingAttachments)

                // All send, schedule, and draft-save entry points must be blocked
                val draftStatusBeforeSave = vm.uiState.value.draftSaveStatus
                assertFalse("prepareScheduleSend must be blocked during compression", vm.prepareScheduleSend())
                vm.scheduleSend(System.currentTimeMillis() + 3_600_000L)
                vm.saveDraft()
                vm.send()

                assertTrue(
                    "Status must remain Editing while compression runs",
                    vm.uiState.value.status is ComposeStatus.Editing,
                )
                assertNotEquals(
                    "Draft save status must not enter SAVING during compression",
                    DraftSaveStatus.SAVING,
                    vm.uiState.value.draftSaveStatus,
                )
                assertEquals(
                    "Blocked saveDraft must not mutate draftSaveStatus",
                    draftStatusBeforeSave,
                    vm.uiState.value.draftSaveStatus,
                )

                // Finish compression -> guards clear and send/schedule become allowed
                advanceUntilIdle()

                val readyState = vm.uiState.value
                assertFalse(readyState.isApplyingImageSizePreset)
                assertFalse(readyState.isProcessingAttachments)
                assertEquals(ComposeImageSizePreset.MEDIUM, readyState.imageSizePreset)
                assertTrue("prepareScheduleSend should succeed after compression completes", vm.prepareScheduleSend())

                vm.send()
                advanceUntilIdle()
                assertTrue(
                    "Send should proceed once compression completes",
                    vm.uiState.value.status is ComposeStatus.Queued || vm.uiState.value.status is ComposeStatus.Sent,
                )
            } finally {
                stagingRoot.deleteRecursively()
            }
        }

    @Test
    fun `over-limit recovery opens sheet immediately with estimates, blocks send, and updates to exact sizes`() =
        runTest(testDispatcher) {
            val stagingRoot = createTempDirectory("compose-overlimit-immediate").toFile()
            val decodeCount = AtomicInteger(0)
            ComposeImageCompressor.onFullDecodeObserver = { decodeCount.incrementAndGet() }
            try {
                val gateway = FakeMailCoreGateway(seedSampleData = true)
                val settings = InMemorySettingsRepository()
                val repo = MailRepository(gateway, InMemorySecretStore(), settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                advanceUntilIdle()

                val vm =
                    ComposeViewModel(
                        mailRepository = repo,
                        settingsRepository = settings,
                        savedStateHandle = SavedStateHandle(),
                        operationScope = backgroundScope,
                        attachmentCacheDir = stagingRoot,
                        ioDispatcher = testDispatcher,
                    )
                advanceUntilIdle()

                vm.updateRecipientInput(RecipientField.TO, "alex@studio.co")
                vm.updateSubject("Big photo")

                val pickedDir = ComposeAttachmentStaging.pickedDir(stagingRoot)
                val hugePhoto = writePhotoPng(pickedDir, "huge_32mb.png", width = 2400, height = 1200)
                val att = OutgoingAttachment(hugePhoto.absolutePath, "huge_32mb.png", "image/png")

                decodeCount.set(0)
                vm.addAttachments(
                    newAttachments = listOf(att),
                    knownSizes = mapOf(att.path to 32L * 1024L * 1024L),
                )

                // Synchronously before ioDispatcher runs, recovery sheet must already be open with estimates
                val immediateState = vm.uiState.value
                val immediateSheet = immediateState.imageSizeSheetState
                assertNotNull("Recovery sheet must open immediately before exact encoding finishes", immediateSheet)
                assertTrue(immediateSheet!!.isOverLimitRecovery)
                assertTrue("Recovery sheet should show isComputing = true initially", immediateSheet.isComputing)
                assertEquals(1, immediateSheet.photoCount)
                assertTrue(immediateSheet.options.first { it.preset == ComposeImageSizePreset.ACTUAL }.isOverLimit)
                assertTrue(immediateSheet.options.first { it.preset == ComposeImageSizePreset.LARGE }.isEstimated)
                assertEquals("No full decode should run synchronously on main thread", 0, decodeCount.get())

                // Send/schedule/saveDraft must be blocked while over-limit recovery is unresolved
                assertTrue(immediateState.isEvaluatingOverLimitRecovery)
                assertTrue(immediateState.isProcessingAttachments)
                assertFalse(vm.prepareScheduleSend())
                vm.saveDraft()
                vm.send()
                assertTrue(vm.uiState.value.status is ComposeStatus.Editing)

                // Once background computation finishes, sheet updates in-place with exact sizes
                advanceUntilIdle()

                val exactSheet = vm.uiState.value.imageSizeSheetState
                assertNotNull(exactSheet)
                assertTrue(exactSheet!!.isOverLimitRecovery)
                assertFalse("Exact computation should clear isComputing", exactSheet.isComputing)
                assertTrue(exactSheet.options.none { it.isEstimated })
                assertEquals(ComposeImageSizePreset.LARGE, exactSheet.recommendedPreset)
                assertEquals(1, decodeCount.get())
            } finally {
                ComposeImageCompressor.onFullDecodeObserver = null
                stagingRoot.deleteRecursively()
            }
        }
}
