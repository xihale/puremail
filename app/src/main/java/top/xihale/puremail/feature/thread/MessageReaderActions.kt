package top.xihale.puremail.feature.thread

import android.content.Context
import android.content.res.Resources
import android.webkit.WebView
import androidx.compose.material.icons.Icons
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.ui.icons.Article
import top.xihale.puremail.ui.icons.Code
import top.xihale.puremail.ui.icons.DarkMode
import top.xihale.puremail.ui.icons.Language
import top.xihale.puremail.ui.icons.LightMode
import top.xihale.puremail.ui.icons.Web

internal enum class ConcurrentPrintPolicy {
    IGNORE_IF_ACTIVE,
    REPLACE_ACTIVE,
}

internal typealias EmailPrintLauncher =
    suspend (
        context: Context,
        jobTitle: String,
        messages: List<PrintableMessage>,
        allowRemoteImages: Boolean,
        timeFormat: TimeFormatPreference,
        is24HourSystem: Boolean,
        onError: () -> Unit,
        onPrintStarted: () -> Unit,
    ) -> WebView?

private val defaultEmailPrintLauncher: EmailPrintLauncher =
    { context, jobTitle, messages, allowRemoteImages, timeFormat, is24HourSystem, onError, onPrintStarted ->
        EmailPrintHelper.print(
            context = context,
            jobTitle = jobTitle,
            messages = messages,
            allowRemoteImages = allowRemoteImages,
            timeFormat = timeFormat,
            is24HourSystem = is24HourSystem,
            onError = onError,
            onPrintStarted = onPrintStarted,
        )
    }

@Stable
internal class EmailPrintController(
    private val context: Context,
    private val resources: Resources,
    private val coroutineScope: CoroutineScope,
    private val snackbarHostState: SnackbarHostState,
    private val concurrentPrintPolicy: ConcurrentPrintPolicy,
    private val onPrintFinished: (() -> Unit)? = null,
    private val printLauncher: EmailPrintLauncher = defaultEmailPrintLauncher,
) {
    private var activePrintWebView: WebView? = null
    private var activePrintJob: Job? = null

    fun print(
        jobTitle: String,
        messages: List<PrintableMessage>,
        allowRemoteImages: Boolean,
        timeFormat: TimeFormatPreference,
        is24HourSystem: Boolean,
    ) {
        when (concurrentPrintPolicy) {
            ConcurrentPrintPolicy.IGNORE_IF_ACTIVE -> {
                if (activePrintWebView != null || activePrintJob?.isActive == true) {
                    return
                }
            }

            ConcurrentPrintPolicy.REPLACE_ACTIVE -> {
                cancelActivePrint()
            }
        }

        activePrintJob =
            coroutineScope.launch {
                var createdWebView: WebView? = null
                var callbackCompleted = false
                try {
                    val webView =
                        printLauncher(
                            context,
                            jobTitle,
                            messages,
                            allowRemoteImages,
                            timeFormat,
                            is24HourSystem,
                            {
                                callbackCompleted = true
                                if (activePrintWebView == null || activePrintWebView === createdWebView) {
                                    activePrintWebView = null
                                }
                                onPrintFinished?.invoke()
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar(
                                        resources.getString(R.string.thread_error_print),
                                    )
                                }
                            },
                            {
                                callbackCompleted = true
                                if (activePrintWebView == null || activePrintWebView === createdWebView) {
                                    activePrintWebView = null
                                }
                                onPrintFinished?.invoke()
                            },
                        )
                    if (webView != null) {
                        createdWebView = webView
                        if (!callbackCompleted) {
                            activePrintWebView = webView
                        }
                    } else if (!callbackCompleted) {
                        onPrintFinished?.invoke()
                    }
                } catch (e: CancellationException) {
                    onPrintFinished?.invoke()
                    throw e
                } finally {
                    if (activePrintJob == coroutineContext[Job]) {
                        activePrintJob = null
                    }
                }
            }
    }

    fun dispose() {
        cancelActivePrint()
        onPrintFinished?.invoke()
    }

    private fun cancelActivePrint() {
        activePrintJob?.cancel()
        activePrintJob = null
        activePrintWebView?.let { previous ->
            previous.stopLoading()
            previous.destroy()
        }
        activePrintWebView = null
    }
}

@Composable
internal fun rememberEmailPrintController(
    snackbarHostState: SnackbarHostState,
    concurrentPrintPolicy: ConcurrentPrintPolicy,
    onPrintFinished: (() -> Unit)? = null,
    printLauncher: EmailPrintLauncher = defaultEmailPrintLauncher,
): EmailPrintController {
    val context = LocalContext.current
    val resources = LocalResources.current
    val coroutineScope = rememberCoroutineScope()
    val currentOnPrintFinished by rememberUpdatedState(onPrintFinished)
    val controller =
        remember(
            context,
            resources,
            coroutineScope,
            snackbarHostState,
            concurrentPrintPolicy,
            printLauncher,
        ) {
            EmailPrintController(
                context = context,
                resources = resources,
                coroutineScope = coroutineScope,
                snackbarHostState = snackbarHostState,
                concurrentPrintPolicy = concurrentPrintPolicy,
                onPrintFinished = { currentOnPrintFinished?.invoke() },
                printLauncher = printLauncher,
            )
        }

    DisposableEffect(controller) {
        onDispose {
            controller.dispose()
        }
    }

    return controller
}

@Composable
internal fun MessageReaderMenuItems(
    hasRenderModeOption: Boolean,
    hasPlainTextOption: Boolean,
    hasTranslateOption: Boolean,
    renderMode: HtmlRenderMode,
    showPlainTextFallback: Boolean,
    subject: String?,
    bodyText: String?,
    bodyHtml: String?,
    onDismissMenu: () -> Unit,
    onRenderModeChange: (HtmlRenderMode) -> Unit,
    onShowPlainTextFallbackChange: (Boolean) -> Unit,
    hasLightThemeOption: Boolean = false,
    forceLightTheme: Boolean = false,
    onForceLightThemeChange: (Boolean) -> Unit = {},
    onLaunchTranslation: (Context, String, String) -> Unit = { context, text, chooserTitle ->
        MessageTranslationHelper.launchExternalTranslation(
            context = context,
            text = text,
            chooserTitle = chooserTitle,
        )
    },
) {
    val context = LocalContext.current
    val translateChooserTitle = stringResource(R.string.thread_translate_chooser_title)

    if (hasRenderModeOption) {
        val switchToClean = renderMode == HtmlRenderMode.ORIGINAL
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(
                        if (switchToClean) {
                            R.string.thread_view_clean_reader
                        } else {
                            R.string.thread_view_original_html
                        },
                    ),
                )
            },
            leadingIcon = {
                Icon(
                    imageVector =
                        if (switchToClean) {
                            Icons.AutoMirrored.Outlined.Article
                        } else {
                            Icons.Outlined.Web
                        },
                    contentDescription = null,
                )
            },
            onClick = {
                onDismissMenu()
                onShowPlainTextFallbackChange(false)
                onRenderModeChange(
                    if (switchToClean) {
                        HtmlRenderMode.CLEAN
                    } else {
                        HtmlRenderMode.ORIGINAL
                    },
                )
            },
        )
    }

    if (hasLightThemeOption) {
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(
                        if (forceLightTheme) {
                            R.string.thread_view_dark_theme
                        } else {
                            R.string.thread_view_light_theme
                        },
                    ),
                )
            },
            leadingIcon = {
                Icon(
                    imageVector =
                        if (forceLightTheme) {
                            Icons.Rounded.DarkMode
                        } else {
                            Icons.Rounded.LightMode
                        },
                    contentDescription = null,
                )
            },
            onClick = {
                onDismissMenu()
                onForceLightThemeChange(!forceLightTheme)
            },
        )
    }

    if (hasPlainTextOption) {
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(
                        if (showPlainTextFallback) {
                            R.string.thread_view_formatted
                        } else {
                            R.string.thread_view_plain_text
                        },
                    ),
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Code,
                    contentDescription = null,
                )
            },
            onClick = {
                onDismissMenu()
                onShowPlainTextFallbackChange(!showPlainTextFallback)
            },
        )
    }

    if (hasTranslateOption) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.thread_view_translate)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Language,
                    contentDescription = null,
                )
            },
            onClick = {
                onDismissMenu()
                val translationText =
                    MessageTranslationHelper.extractTranslationText(
                        subject = subject,
                        bodyText = bodyText,
                        bodyHtml = bodyHtml,
                    )
                if (translationText.isNotEmpty()) {
                    onLaunchTranslation(context, translationText, translateChooserTitle)
                }
            },
        )
    }
}
