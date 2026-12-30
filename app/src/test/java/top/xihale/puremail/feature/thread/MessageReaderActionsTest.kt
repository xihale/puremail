package top.xihale.puremail.feature.thread

import android.content.Context
import android.webkit.WebView
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.xihale.puremail.core.Address
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.theme.PureMailTheme
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MessageReaderActionsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class RecordingWebView(
        context: Context,
    ) : WebView(context) {
        var stopLoadingCount: Int = 0
            private set
        var destroyCount: Int = 0
            private set

        override fun stopLoading() {
            stopLoadingCount += 1
            super.stopLoading()
        }

        override fun destroy() {
            destroyCount += 1
            super.destroy()
        }
    }

    private fun samplePrintableMessages(): List<PrintableMessage> =
        listOf(
            PrintableMessage(
                subject = "Quarterly Update",
                from = listOf(Address(name = "Alice", email = "alice@example.com")),
                to = listOf(Address(name = "Bob", email = "bob@example.com")),
                cc = emptyList(),
                receivedAt = 1_792_143_720_000.0,
                htmlBody = "<p>Hello</p>",
                textBody = "Hello",
            ),
        )

    @Test
    fun ignoreIfActivePolicy_skipsConcurrentPrintUntilStartedOrError() {
        val createdWebViews = mutableListOf<RecordingWebView>()
        val onPrintStartedCallbacks = mutableListOf<() -> Unit>()
        val onErrorCallbacks = mutableListOf<() -> Unit>()
        val launchCount = AtomicInteger(0)
        val printFinishedCount = AtomicInteger(0)
        lateinit var controller: EmailPrintController
        lateinit var snackbarHostState: SnackbarHostState

        composeRule.setContent {
            PureMailTheme {
                snackbarHostState = remember { SnackbarHostState() }
                controller =
                    rememberEmailPrintController(
                        snackbarHostState = snackbarHostState,
                        concurrentPrintPolicy = ConcurrentPrintPolicy.IGNORE_IF_ACTIVE,
                        onPrintFinished = { printFinishedCount.incrementAndGet() },
                        printLauncher = { context, _, _, _, _, _, onError, onPrintStarted ->
                            launchCount.incrementAndGet()
                            onErrorCallbacks += onError
                            onPrintStartedCallbacks += onPrintStarted
                            RecordingWebView(context).also { createdWebViews += it }
                        },
                    )
                SnackbarHost(hostState = snackbarHostState)
            }
        }

        composeRule.waitForIdle()
        composeRule.runOnIdle {
            controller.print(
                jobTitle = "First",
                messages = samplePrintableMessages(),
                allowRemoteImages = false,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
            )
        }
        composeRule.waitForIdle()
        assertEquals(1, launchCount.get())
        assertEquals(1, createdWebViews.size)

        // Second request while first WebView is active must be ignored
        composeRule.runOnIdle {
            controller.print(
                jobTitle = "Second",
                messages = samplePrintableMessages(),
                allowRemoteImages = false,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
            )
        }
        composeRule.waitForIdle()
        assertEquals(1, launchCount.get())
        assertEquals(0, createdWebViews[0].stopLoadingCount)
        assertEquals(0, createdWebViews[0].destroyCount)
        assertEquals(0, printFinishedCount.get())

        // Finishing the first print allows a new print to start
        composeRule.runOnIdle {
            onPrintStartedCallbacks[0].invoke()
        }
        composeRule.waitForIdle()
        assertEquals(1, printFinishedCount.get())

        composeRule.runOnIdle {
            controller.print(
                jobTitle = "Third",
                messages = samplePrintableMessages(),
                allowRemoteImages = true,
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = false,
            )
        }
        composeRule.waitForIdle()
        assertEquals(2, launchCount.get())

        // Triggering onError reports snackbar and calls onPrintFinished
        composeRule.runOnIdle {
            onErrorCallbacks[1].invoke()
        }
        composeRule.waitForIdle()
        assertEquals(2, printFinishedCount.get())
        composeRule.onNodeWithText("Failed to prepare print document").assertIsDisplayed()
    }

    @Test
    fun replaceActivePolicy_stopsAndDestroysPreviousWebViewAndCancelsInFlightJob() {
        val createdWebViews = mutableListOf<RecordingWebView>()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        val launchCount = AtomicInteger(0)
        lateinit var controller: EmailPrintController

        composeRule.setContent {
            PureMailTheme {
                val snackbarHostState = remember { SnackbarHostState() }
                controller =
                    rememberEmailPrintController(
                        snackbarHostState = snackbarHostState,
                        concurrentPrintPolicy = ConcurrentPrintPolicy.REPLACE_ACTIVE,
                        printLauncher = { context, _, _, _, _, _, _, _ ->
                            val index = launchCount.getAndIncrement()
                            if (index == 1) {
                                val gate = CompletableDeferred<Unit>()
                                gates += gate
                                gate.await()
                            }
                            RecordingWebView(context).also { createdWebViews += it }
                        },
                    )
            }
        }

        composeRule.waitForIdle()
        // 1st print completes immediately and holds an active WebView
        composeRule.runOnIdle {
            controller.print(
                jobTitle = "First",
                messages = samplePrintableMessages(),
                allowRemoteImages = false,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
            )
        }
        composeRule.waitForIdle()
        assertEquals(1, createdWebViews.size)

        // 2nd print replaces 1st WebView and suspends on gate
        composeRule.runOnIdle {
            controller.print(
                jobTitle = "Second",
                messages = samplePrintableMessages(),
                allowRemoteImages = false,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
            )
        }
        composeRule.waitForIdle()
        assertEquals(1, createdWebViews[0].stopLoadingCount)
        assertEquals(1, createdWebViews[0].destroyCount)
        assertEquals(2, launchCount.get())
        assertEquals(1, gates.size)

        // 3rd print cancels in-flight 2nd job and creates a new WebView
        composeRule.runOnIdle {
            controller.print(
                jobTitle = "Third",
                messages = samplePrintableMessages(),
                allowRemoteImages = false,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
            )
        }
        composeRule.waitForIdle()
        assertEquals(3, launchCount.get())
        assertEquals(2, createdWebViews.size)
        assertEquals(0, createdWebViews[1].destroyCount)
    }

    @Test
    fun disposableEffectCleanup_destroysActiveWebViewAndCallsOnPrintFinished() {
        val createdWebViews = mutableListOf<RecordingWebView>()
        val printFinishedCount = AtomicInteger(0)
        var showController by mutableStateOf(true)
        lateinit var controller: EmailPrintController

        composeRule.setContent {
            PureMailTheme {
                if (showController) {
                    val snackbarHostState = remember { SnackbarHostState() }
                    controller =
                        rememberEmailPrintController(
                            snackbarHostState = snackbarHostState,
                            concurrentPrintPolicy = ConcurrentPrintPolicy.IGNORE_IF_ACTIVE,
                            onPrintFinished = { printFinishedCount.incrementAndGet() },
                            printLauncher = { context, _, _, _, _, _, _, _ ->
                                RecordingWebView(context).also { createdWebViews += it }
                            },
                        )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.runOnIdle {
            controller.print(
                jobTitle = "Disposable Test",
                messages = samplePrintableMessages(),
                allowRemoteImages = false,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
            )
        }
        composeRule.waitForIdle()
        assertEquals(1, createdWebViews.size)
        assertEquals(0, printFinishedCount.get())

        showController = false
        composeRule.waitForIdle()

        assertEquals(1, createdWebViews[0].stopLoadingCount)
        assertEquals(1, createdWebViews[0].destroyCount)
        assertEquals(1, printFinishedCount.get())
    }

    @Test
    fun nullPrintResult_invokesOnPrintFinished() {
        val printFinishedCount = AtomicInteger(0)
        lateinit var controller: EmailPrintController

        composeRule.setContent {
            PureMailTheme {
                val snackbarHostState = remember { SnackbarHostState() }
                controller =
                    rememberEmailPrintController(
                        snackbarHostState = snackbarHostState,
                        concurrentPrintPolicy = ConcurrentPrintPolicy.IGNORE_IF_ACTIVE,
                        onPrintFinished = { printFinishedCount.incrementAndGet() },
                        printLauncher = { _, _, _, _, _, _, _, _ -> null },
                    )
            }
        }

        composeRule.waitForIdle()
        composeRule.runOnIdle {
            controller.print(
                jobTitle = "Null Result",
                messages = samplePrintableMessages(),
                allowRemoteImages = false,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = true,
            )
        }
        composeRule.waitForIdle()
        assertEquals(1, printFinishedCount.get())
    }

    @Test
    fun messageReaderMenuItems_togglesRenderModePlainTextAndLaunchesTranslationWhenNonEmpty() {
        var renderMode by mutableStateOf(HtmlRenderMode.CLEAN)
        var showPlainTextFallback by mutableStateOf(false)
        var dismissCount = 0
        val launchedTranslations = mutableListOf<Pair<String, String>>()

        composeRule.setContent {
            PureMailTheme {
                Column {
                    MessageReaderMenuItems(
                        hasRenderModeOption = true,
                        hasPlainTextOption = true,
                        hasTranslateOption = true,
                        renderMode = renderMode,
                        showPlainTextFallback = showPlainTextFallback,
                        subject = "Status Update",
                        bodyText = "All systems operational.",
                        bodyHtml = "<p>All systems operational.</p>",
                        onDismissMenu = { dismissCount += 1 },
                        onRenderModeChange = { renderMode = it },
                        onShowPlainTextFallbackChange = { showPlainTextFallback = it },
                        onLaunchTranslation = { _, text, chooserTitle ->
                            launchedTranslations += text to chooserTitle
                        },
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Original HTML").assertIsDisplayed()
        composeRule.onNodeWithText("Plain text").assertIsDisplayed()
        composeRule.onNodeWithText("Translate").assertIsDisplayed()

        // Toggle plain text on
        composeRule.onNodeWithText("Plain text").performClick()
        composeRule.waitForIdle()
        assertTrue(showPlainTextFallback)
        assertEquals(1, dismissCount)
        composeRule.onNodeWithText("Formatted view").assertIsDisplayed()

        // Toggle render mode to ORIGINAL -> also resets showPlainTextFallback to false
        composeRule.onNodeWithText("Original HTML").performClick()
        composeRule.waitForIdle()
        assertEquals(HtmlRenderMode.ORIGINAL, renderMode)
        assertFalse(showPlainTextFallback)
        assertEquals(2, dismissCount)
        composeRule.onNodeWithText("Clean reader").assertIsDisplayed()
        composeRule.onNodeWithText("Plain text").assertIsDisplayed()

        // Toggle render mode back to CLEAN
        composeRule.onNodeWithText("Clean reader").performClick()
        composeRule.waitForIdle()
        assertEquals(HtmlRenderMode.CLEAN, renderMode)
        assertEquals(3, dismissCount)

        // Launch translation
        composeRule.onNodeWithText("Translate").performClick()
        composeRule.waitForIdle()
        assertEquals(4, dismissCount)
        assertEquals(1, launchedTranslations.size)
        assertEquals("Status Update\n\nAll systems operational.", launchedTranslations[0].first)
        assertEquals("Translate with…", launchedTranslations[0].second)
    }

    @Test
    fun messageReaderMenuItems_respectsVisibilityFlagsAndSkipsEmptyTranslation() {
        var dismissCount = 0
        var translateCalls = 0

        composeRule.setContent {
            PureMailTheme {
                Column {
                    MessageReaderMenuItems(
                        hasRenderModeOption = false,
                        hasPlainTextOption = false,
                        hasTranslateOption = true,
                        renderMode = HtmlRenderMode.CLEAN,
                        showPlainTextFallback = false,
                        subject = "Only Subject",
                        bodyText = "   ",
                        bodyHtml = "<div></div>",
                        onDismissMenu = { dismissCount += 1 },
                        onRenderModeChange = {},
                        onShowPlainTextFallbackChange = {},
                        onLaunchTranslation = { _, _, _ -> translateCalls += 1 },
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Original HTML").assertDoesNotExist()
        composeRule.onNodeWithText("Plain text").assertDoesNotExist()
        composeRule.onNodeWithText("Translate").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
        assertEquals(0, translateCalls)
    }

    @Test
    fun messageReaderMenuItems_togglesLightAndDarkThemeOptionWhenEnabled() {
        var forceLightTheme by mutableStateOf(false)
        var dismissCount = 0

        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.DARK) {
                Column {
                    MessageReaderMenuItems(
                        hasRenderModeOption = true,
                        hasPlainTextOption = true,
                        hasTranslateOption = true,
                        renderMode = HtmlRenderMode.CLEAN,
                        showPlainTextFallback = false,
                        subject = "Boarding Pass",
                        bodyText = "Gate B14",
                        bodyHtml = "<p>Gate B14</p>",
                        onDismissMenu = { dismissCount += 1 },
                        onRenderModeChange = {},
                        onShowPlainTextFallbackChange = {},
                        hasLightThemeOption = true,
                        forceLightTheme = forceLightTheme,
                        onForceLightThemeChange = { forceLightTheme = it },
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("View in light theme").assertIsDisplayed()
        composeRule.onNodeWithText("View in dark theme").assertDoesNotExist()

        // Toggle to light theme
        composeRule.onNodeWithText("View in light theme").performClick()
        composeRule.waitForIdle()
        assertTrue(forceLightTheme)
        assertEquals(1, dismissCount)
        composeRule.onNodeWithText("View in dark theme").assertIsDisplayed()
        composeRule.onNodeWithText("View in light theme").assertDoesNotExist()

        // Toggle back to dark theme
        composeRule.onNodeWithText("View in dark theme").performClick()
        composeRule.waitForIdle()
        assertFalse(forceLightTheme)
        assertEquals(2, dismissCount)
        composeRule.onNodeWithText("View in light theme").assertIsDisplayed()
    }

    @Test
    fun messageReaderMenuItems_hidesLightThemeOptionWhenDisabled() {
        composeRule.setContent {
            PureMailTheme(themePreference = ThemePreference.LIGHT) {
                Column {
                    MessageReaderMenuItems(
                        hasRenderModeOption = true,
                        hasPlainTextOption = true,
                        hasTranslateOption = true,
                        renderMode = HtmlRenderMode.CLEAN,
                        showPlainTextFallback = false,
                        subject = "Boarding Pass",
                        bodyText = "Gate B14",
                        bodyHtml = "<p>Gate B14</p>",
                        onDismissMenu = {},
                        onRenderModeChange = {},
                        onShowPlainTextFallbackChange = {},
                        hasLightThemeOption = false,
                        forceLightTheme = false,
                        onForceLightThemeChange = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("View in light theme").assertDoesNotExist()
        composeRule.onNodeWithText("View in dark theme").assertDoesNotExist()
    }
}
