package top.xihale.puremail.feature.attachment

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.theme.PureMailTheme
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class AttachmentSettledPageGatingTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun settledPagePredicates_allowWorkOnlyForSettledActivePage() {
        assertTrue(isSettledAttachmentPage(settledPage = 1, page = 1))
        assertFalse(isSettledAttachmentPage(settledPage = 1, page = 0))
        assertFalse(isSettledAttachmentPage(settledPage = 1, page = 2))

        assertTrue(shouldStartAttachmentExtraction(isActivePage = true))
        assertFalse(shouldStartAttachmentExtraction(isActivePage = false))

        assertTrue(shouldOpenPdfSession(isActivePage = true))
        assertFalse(shouldOpenPdfSession(isActivePage = false))

        assertTrue(shouldMountPdfPreview(isPdf = true, hasFallback = false, isActivePage = true))
        assertFalse(shouldMountPdfPreview(isPdf = true, hasFallback = false, isActivePage = false))
        assertFalse(shouldMountPdfPreview(isPdf = true, hasFallback = true, isActivePage = true))
        assertFalse(shouldMountPdfPreview(isPdf = false, hasFallback = false, isActivePage = true))
    }

    @Test
    fun attachmentPreviewScreen_threePdfGallery_extractsOnlyInitiallySettledPage() {
        val recordedEmailCalls = CopyOnWriteArrayList<Pair<String, Int>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val repo = createRecordingRepository(scope, recordedEmailCalls = recordedEmailCalls)
            val items =
                listOf(
                    AttachmentQueueItem(
                        emailId = "email-1",
                        attachmentIndex = 0,
                        filename = "first.pdf",
                        mimeType = "application/pdf",
                        sizeBytes = 1024.0,
                    ),
                    AttachmentQueueItem(
                        emailId = "email-1",
                        attachmentIndex = 1,
                        filename = "second.pdf",
                        mimeType = "application/pdf",
                        sizeBytes = 2048.0,
                    ),
                    AttachmentQueueItem(
                        emailId = "email-1",
                        attachmentIndex = 2,
                        filename = "third.pdf",
                        mimeType = "application/pdf",
                        sizeBytes = 3072.0,
                    ),
                )
            val queue = AttachmentNavQueue(items = items, initialIndex = 0)

            composeRule.setContent {
                PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                    AttachmentPreviewScreen(
                        mailRepository = repo,
                        emailId = "email-1",
                        attachmentIndex = 0,
                        filename = "first.pdf",
                        mimeType = "application/pdf",
                        onBack = {},
                        queue = queue,
                    )
                }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) { recordedEmailCalls.isNotEmpty() }
            composeRule.waitForIdle()

            assertEquals(listOf("email-1" to 0), recordedEmailCalls.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun attachmentPreviewScreen_middleInitialPage_skipsBothAdjacentOffScreenPages() {
        val recordedEmailCalls = CopyOnWriteArrayList<Pair<String, Int>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val repo = createRecordingRepository(scope, recordedEmailCalls = recordedEmailCalls)
            val items =
                listOf(
                    AttachmentQueueItem(
                        emailId = "email-2",
                        attachmentIndex = 0,
                        filename = "prev.pdf",
                        mimeType = "application/pdf",
                    ),
                    AttachmentQueueItem(
                        emailId = "email-2",
                        attachmentIndex = 1,
                        filename = "active.pdf",
                        mimeType = "application/pdf",
                    ),
                    AttachmentQueueItem(
                        emailId = "email-2",
                        attachmentIndex = 2,
                        filename = "next.pdf",
                        mimeType = "application/pdf",
                    ),
                )
            val queue = AttachmentNavQueue(items = items, initialIndex = 1)

            composeRule.setContent {
                PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                    AttachmentPreviewScreen(
                        mailRepository = repo,
                        emailId = "email-2",
                        attachmentIndex = 1,
                        filename = "active.pdf",
                        mimeType = "application/pdf",
                        onBack = {},
                        queue = queue,
                    )
                }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) { recordedEmailCalls.isNotEmpty() }
            composeRule.waitForIdle()

            assertEquals(listOf("email-2" to 1), recordedEmailCalls.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun attachmentPreviewScreen_emlGallery_extractsOnlyInitiallySettledPage() {
        val recordedEmlCalls = CopyOnWriteArrayList<Pair<String, Int>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val repo = createRecordingRepository(scope, recordedEmlCalls = recordedEmlCalls)
            val items =
                listOf(
                    AttachmentQueueItem(
                        emlFilePath = "/tmp/sample.eml",
                        attachmentIndex = 0,
                        filename = "a.pdf",
                        mimeType = "application/pdf",
                    ),
                    AttachmentQueueItem(
                        emlFilePath = "/tmp/sample.eml",
                        attachmentIndex = 1,
                        filename = "b.pdf",
                        mimeType = "application/pdf",
                    ),
                    AttachmentQueueItem(
                        emlFilePath = "/tmp/sample.eml",
                        attachmentIndex = 2,
                        filename = "c.pdf",
                        mimeType = "application/pdf",
                    ),
                )
            val queue = AttachmentNavQueue(items = items, initialIndex = 1)

            composeRule.setContent {
                PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                    AttachmentPreviewScreen(
                        mailRepository = repo,
                        emailId = null,
                        emlFilePath = "/tmp/sample.eml",
                        attachmentIndex = 1,
                        filename = "b.pdf",
                        mimeType = "application/pdf",
                        onBack = {},
                        queue = queue,
                    )
                }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) { recordedEmlCalls.isNotEmpty() }
            composeRule.waitForIdle()

            assertEquals(listOf("/tmp/sample.eml" to 1), recordedEmlCalls.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun pdfPreviewPane_inactivePage_defersSessionOpenUntilActive() {
        var isActivePage by mutableStateOf(false)
        var observedFallback by mutableStateOf<PdfOpenFailure?>(null)

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT, reduceMotion = true) {
                PdfPreviewPane(
                    filePath = "/nonexistent/does-not-exist.pdf",
                    onFallback = { failure -> observedFallback = failure },
                    isActivePage = isActivePage,
                )
            }
        }

        composeRule.waitForIdle()
        assertNull(observedFallback)

        isActivePage = true
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 5_000L) { observedFallback != null }
        assertEquals(PdfOpenFailure.Unsupported, observedFallback)
    }

    private fun createRecordingRepository(
        scope: CoroutineScope,
        recordedEmailCalls: MutableList<Pair<String, Int>> = mutableListOf(),
        recordedEmlCalls: MutableList<Pair<String, Int>> = mutableListOf(),
    ): MailRepository {
        val delegate = FakeMailCoreGateway(seedSampleData = false)
        val gateway =
            object : MailCoreGateway by delegate {
                override suspend fun saveAttachment(
                    emailId: String,
                    index: Int,
                    directory: String,
                ): String {
                    recordedEmailCalls.add(emailId to index)
                    val out = File(directory, "$emailId-$index.pdf")
                    out.writeText("not-a-real-pdf")
                    return out.absolutePath
                }

                override suspend fun saveAttachmentFromFile(
                    path: String,
                    index: Int,
                    directory: String,
                ): String {
                    recordedEmlCalls.add(path to index)
                    val out = File(directory, "eml-$index.pdf")
                    out.writeText("not-a-real-pdf")
                    return out.absolutePath
                }
            }
        return MailRepository(
            gateway = gateway,
            secretStore = InMemorySecretStore(),
            settingsRepository = InMemorySettingsRepository(),
            undoManager = UndoManager(scope),
            scope = scope,
        )
    }
}
