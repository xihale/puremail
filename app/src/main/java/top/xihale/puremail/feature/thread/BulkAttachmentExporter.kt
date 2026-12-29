package top.xihale.puremail.feature.thread

import android.content.Context
import android.content.res.Resources
import android.util.Log
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.xihale.puremail.R
import top.xihale.puremail.core.Attachment
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.cache.CacheManager
import top.xihale.puremail.util.UserFacingError
import top.xihale.puremail.util.UserFacingErrorMapper
import top.xihale.puremail.util.runSuspendCatching
import top.xihale.puremail.util.saveToDownloads
import java.io.File

@Immutable
sealed interface BulkAttachmentExportKey {
    @Immutable
    data class Email(
        val emailId: String,
    ) : BulkAttachmentExportKey

    @Immutable
    data class EmlFile(
        val filePath: String,
    ) : BulkAttachmentExportKey
}

@Immutable
data class BulkAttachmentExportProgress(
    val completedCount: Int,
    val totalCount: Int,
    val isCancelling: Boolean = false,
) {
    val fraction: Float
        get() = if (totalCount <= 0) 0f else (completedCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f)
}

@Immutable
data class BulkAttachmentFailure(
    val index: Int,
    val filename: String,
    val error: UserFacingError,
)

@Immutable
data class BulkAttachmentExportEvent(
    val key: BulkAttachmentExportKey,
    val savedCount: Int,
    val totalCount: Int,
    val failures: List<BulkAttachmentFailure>,
    val wasCancelled: Boolean = false,
) {
    val failedCount: Int
        get() = failures.size

    val firstFailure: BulkAttachmentFailure?
        get() = failures.firstOrNull()

    val canRetry: Boolean
        get() = !wasCancelled && failures.isNotEmpty()
}

typealias AttachmentDownloadsExporter =
    suspend (sourcePath: String, filename: String, mimeType: String) -> Result<String>

/**
 * App-scoped coordinator for bulk "Save all" attachment exports across both
 * synced thread emails and standalone `.eml` message files.
 *
 * - Runs on [scope] (`AppContainer.applicationScope`) so device rotation or back
 *   navigation does not cancel an in-flight batch.
 * - Reuses `cacheDir/attachments` for thread emails and touches resolved cache
 *   files via [touchAttachmentFile], leaving LRU eviction to [CacheManager].
 * - Cleans up transient `.eml` extraction directories on completion, error, or
 *   cancellation.
 * - Tracks per-key determinate progress, supports cancellation, and retains
 *   failed attachment metadata so [retryFailed] re-runs only failed indices.
 */
class BulkAttachmentExporter(
    private val scope: CoroutineScope,
    private val mailRepository: MailRepository,
    private val attachmentsCacheDirProvider: () -> File,
    private val emlTempRootDirProvider: () -> File,
    private val touchAttachmentFile: suspend (String) -> Unit,
    private val defaultExportToDownloads: AttachmentDownloadsExporter,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(
        context: Context,
        scope: CoroutineScope,
        mailRepository: MailRepository,
        cacheManager: CacheManager,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(
        scope = scope,
        mailRepository = mailRepository,
        attachmentsCacheDirProvider = { cacheManager.attachmentsCacheDir },
        emlTempRootDirProvider = { File(context.applicationContext.cacheDir, DIR_EML_BULK_SAVE) },
        touchAttachmentFile = { path -> cacheManager.touchAttachmentFile(path) },
        defaultExportToDownloads = { sourcePath, filename, mimeType ->
            saveToDownloads(
                context = context.applicationContext,
                sourcePath = sourcePath,
                filename = filename,
                mimeType = mimeType,
            ).map { (displayName, _) -> displayName }
        },
        ioDispatcher = ioDispatcher,
    )

    private data class FailedExportRun(
        val attachments: List<Attachment>,
        val exportToDownloads: AttachmentDownloadsExporter,
    )

    private val lock = Any()
    private val activeJobs = mutableMapOf<BulkAttachmentExportKey, Job>()
    private val lastFailedRuns = mutableMapOf<BulkAttachmentExportKey, FailedExportRun>()

    private val _activeExports =
        MutableStateFlow<Map<BulkAttachmentExportKey, BulkAttachmentExportProgress>>(emptyMap())
    val activeExports: StateFlow<Map<BulkAttachmentExportKey, BulkAttachmentExportProgress>> =
        _activeExports.asStateFlow()

    private val _events = MutableSharedFlow<BulkAttachmentExportEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<BulkAttachmentExportEvent> = _events.asSharedFlow()

    fun exportEmailAttachments(
        emailId: String,
        attachments: List<Attachment>,
        exportToDownloads: AttachmentDownloadsExporter = defaultExportToDownloads,
    ): Boolean =
        startExport(
            key = BulkAttachmentExportKey.Email(emailId),
            attachments = attachments,
            exportToDownloads = exportToDownloads,
        )

    fun exportEmlAttachments(
        filePath: String,
        attachments: List<Attachment>,
        exportToDownloads: AttachmentDownloadsExporter = defaultExportToDownloads,
    ): Boolean =
        startExport(
            key = BulkAttachmentExportKey.EmlFile(filePath),
            attachments = attachments,
            exportToDownloads = exportToDownloads,
        )

    fun cancel(key: BulkAttachmentExportKey): Boolean {
        val jobToCancel =
            synchronized(lock) {
                val active = activeJobs[key]
                if (active == null || !active.isActive) {
                    null
                } else {
                    _activeExports.update { current ->
                        val existing = current[key] ?: return@update current
                        current + (key to existing.copy(isCancelling = true))
                    }
                    active
                }
            } ?: return false
        jobToCancel.cancel()
        return true
    }

    fun retryFailed(key: BulkAttachmentExportKey): Boolean {
        val failedRun =
            synchronized(lock) {
                if (activeJobs[key]?.isActive == true) {
                    return false
                }
                lastFailedRuns[key]
            } ?: return false
        if (failedRun.attachments.isEmpty()) return false
        return startExport(
            key = key,
            attachments = failedRun.attachments,
            exportToDownloads = failedRun.exportToDownloads,
        )
    }

    private fun startExport(
        key: BulkAttachmentExportKey,
        attachments: List<Attachment>,
        exportToDownloads: AttachmentDownloadsExporter,
    ): Boolean {
        if (attachments.isEmpty()) return false

        val job =
            synchronized(lock) {
                if (activeJobs[key]?.isActive == true) {
                    return false
                }
                _activeExports.update { current ->
                    current + (
                        key to
                            BulkAttachmentExportProgress(
                                completedCount = 0,
                                totalCount = attachments.size,
                                isCancelling = false,
                            )
                    )
                }
                val created =
                    scope.launch(context = ioDispatcher, start = CoroutineStart.LAZY) {
                        runExport(
                            key = key,
                            attachments = attachments,
                            exportToDownloads = exportToDownloads,
                        )
                    }
                activeJobs[key] = created
                created
            }

        job.start()
        return true
    }

    private suspend fun runExport(
        key: BulkAttachmentExportKey,
        attachments: List<Attachment>,
        exportToDownloads: AttachmentDownloadsExporter,
    ) {
        val emlRunDir =
            when (key) {
                is BulkAttachmentExportKey.Email -> {
                    null
                }

                is BulkAttachmentExportKey.EmlFile -> {
                    File(
                        emlTempRootDirProvider(),
                        "${key.filePath.hashCode().toUInt()}_${System.nanoTime()}",
                    )
                }
            }
        val emlExtractedFiles = mutableListOf<File>()
        var savedCount = 0
        var completedCount = 0
        val failures = mutableListOf<BulkAttachmentFailure>()
        val failedAttachments = mutableListOf<Attachment>()

        try {
            val batchResult =
                runSuspendCatching {
                    coroutineContextEnsureActive()
                    when (key) {
                        is BulkAttachmentExportKey.Email -> {
                            val cacheDir = attachmentsCacheDirProvider().apply { mkdirs() }
                            mailRepository.saveAttachments(
                                emailId = key.emailId,
                                indices = attachments.map { it.index },
                                directory = cacheDir.absolutePath,
                            )
                        }

                        is BulkAttachmentExportKey.EmlFile -> {
                            val runDir = requireNotNull(emlRunDir).apply { mkdirs() }
                            mailRepository.saveAttachmentsFromFile(
                                path = key.filePath,
                                indices = attachments.map { it.index },
                                directory = runDir.absolutePath,
                            )
                        }
                    }
                }

            val extractedResults =
                batchResult.getOrElse { err ->
                    Log.w(TAG, "Batch attachment extraction failed for $key: ${err.message}", err)
                    val mapped =
                        UserFacingErrorMapper.map(
                            error = err,
                            fallbackRes = R.string.attach_error_save_all_failed,
                        )
                    attachments.forEach { attachment ->
                        failures +=
                            BulkAttachmentFailure(
                                index = attachment.index,
                                filename = attachment.filename,
                                error = mapped,
                            )
                        failedAttachments += attachment
                    }
                    synchronized(lock) {
                        lastFailedRuns[key] =
                            FailedExportRun(
                                attachments = failedAttachments.toList(),
                                exportToDownloads = exportToDownloads,
                            )
                    }
                    _events.tryEmit(
                        BulkAttachmentExportEvent(
                            key = key,
                            savedCount = 0,
                            totalCount = attachments.size,
                            failures = failures.toList(),
                            wasCancelled = false,
                        ),
                    )
                    return
                }

            if (key is BulkAttachmentExportKey.EmlFile) {
                extractedResults.forEach { res ->
                    res.path?.takeIf { it.isNotBlank() }?.let { emlExtractedFiles += File(it) }
                }
            }

            val resultsByIndex = extractedResults.associateBy { it.index }

            for (attachment in attachments) {
                coroutineContextEnsureActive()
                val result = resultsByIndex[attachment.index]
                val extractedPath = result?.path
                if (result == null || extractedPath.isNullOrBlank() || result.error != null) {
                    Log.w(
                        TAG,
                        "Failed to extract attachment ${attachment.filename} for $key: ${result?.error ?: "missing result"}",
                    )
                    failures +=
                        BulkAttachmentFailure(
                            index = attachment.index,
                            filename = attachment.filename,
                            error =
                                UserFacingErrorMapper.mapRawError(
                                    rawError = result?.error,
                                    fallbackRes = R.string.attach_error_download_failed,
                                ),
                        )
                    failedAttachments += attachment
                    completedCount++
                    updateProgress(key = key, completedCount = completedCount, totalCount = attachments.size)
                    continue
                }

                if (key is BulkAttachmentExportKey.Email) {
                    touchAttachmentFile(extractedPath)
                }

                val exported =
                    try {
                        exportToDownloads(
                            extractedPath,
                            attachment.filename,
                            attachment.mimeType,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (err: Throwable) {
                        Result.failure(err)
                    }

                exported
                    .onSuccess {
                        savedCount++
                    }.onFailure { err ->
                        Log.w(
                            TAG,
                            "Failed to save attachment ${attachment.filename} to Downloads: ${err.message}",
                            err,
                        )
                        failures +=
                            BulkAttachmentFailure(
                                index = attachment.index,
                                filename = attachment.filename,
                                error =
                                    UserFacingErrorMapper.map(
                                        error = err,
                                        fallbackRes = R.string.attach_error_save_failed,
                                    ),
                            )
                        failedAttachments += attachment
                    }

                completedCount++
                updateProgress(key = key, completedCount = completedCount, totalCount = attachments.size)
            }

            synchronized(lock) {
                if (failedAttachments.isNotEmpty()) {
                    lastFailedRuns[key] =
                        FailedExportRun(
                            attachments = failedAttachments.toList(),
                            exportToDownloads = exportToDownloads,
                        )
                } else {
                    lastFailedRuns.remove(key)
                }
            }

            _events.tryEmit(
                BulkAttachmentExportEvent(
                    key = key,
                    savedCount = savedCount,
                    totalCount = attachments.size,
                    failures = failures.toList(),
                    wasCancelled = false,
                ),
            )
        } catch (cancelled: CancellationException) {
            _events.tryEmit(
                BulkAttachmentExportEvent(
                    key = key,
                    savedCount = savedCount,
                    totalCount = attachments.size,
                    failures = emptyList(),
                    wasCancelled = true,
                ),
            )
            throw cancelled
        } finally {
            if (emlRunDir != null) {
                withContext(NonCancellable + ioDispatcher) {
                    emlExtractedFiles.forEach { file -> runCatching { file.delete() } }
                    runCatching { emlRunDir.deleteRecursively() }
                }
            }
            synchronized(lock) {
                activeJobs.remove(key)
                _activeExports.update { current -> current - key }
            }
        }
    }

    private fun updateProgress(
        key: BulkAttachmentExportKey,
        completedCount: Int,
        totalCount: Int,
    ) {
        _activeExports.update { current ->
            val existing = current[key] ?: return@update current
            current + (
                key to
                    existing.copy(
                        completedCount = completedCount,
                        totalCount = totalCount,
                    )
            )
        }
    }

    private suspend fun coroutineContextEnsureActive() {
        kotlin.coroutines.coroutineContext.ensureActive()
    }

    companion object {
        private const val TAG = "BulkAttachmentExporter"
        const val DIR_EML_BULK_SAVE = "eml_attachments_bulk_save"
    }
}

/**
 * Formats a [BulkAttachmentExportEvent] into a localized snackbar message and
 * displays it via [snackbarHostState], attaching a localized Retry action when
 * one or more attachments failed.
 */
internal suspend fun showBulkAttachmentExportSnackbar(
    event: BulkAttachmentExportEvent,
    resources: Resources,
    snackbarHostState: SnackbarHostState,
    onRetry: () -> Unit,
) {
    if (event.wasCancelled) {
        val message =
            if (event.savedCount > 0) {
                resources.getQuantityString(
                    R.plurals.attach_save_all_cancelled_partial,
                    event.savedCount,
                    event.savedCount,
                )
            } else {
                resources.getString(R.string.attach_save_all_cancelled)
            }
        snackbarHostState.showSnackbar(
            message = message,
            duration = SnackbarDuration.Short,
        )
        return
    }

    if (event.savedCount > 0 && event.failedCount == 0) {
        val message =
            resources.getQuantityString(
                R.plurals.attach_saved_all_to_downloads,
                event.savedCount,
                event.savedCount,
            )
        snackbarHostState.showSnackbar(
            message = message,
            duration = SnackbarDuration.Short,
        )
        return
    }

    val firstFailure = event.firstFailure
    if (firstFailure != null) {
        val reason = firstFailure.error.resolve(resources)
        val message =
            when {
                event.savedCount > 0 && event.failedCount == 1 -> {
                    resources.getQuantityString(
                        R.plurals.attach_saved_all_partial_named,
                        event.savedCount,
                        event.savedCount,
                        firstFailure.filename,
                        reason,
                    )
                }

                event.savedCount > 0 -> {
                    resources.getQuantityString(
                        R.plurals.attach_saved_all_partial_named_multi,
                        event.savedCount,
                        event.savedCount,
                        event.failedCount,
                        firstFailure.filename,
                        reason,
                    )
                }

                event.failedCount == 1 -> {
                    resources.getString(
                        R.string.attach_error_save_all_named,
                        firstFailure.filename,
                        reason,
                    )
                }

                else -> {
                    resources.getQuantityString(
                        R.plurals.attach_error_save_all_named_multi,
                        event.failedCount,
                        event.failedCount,
                        firstFailure.filename,
                        reason,
                    )
                }
            }
        val result =
            snackbarHostState.showSnackbar(
                message = message,
                actionLabel = resources.getString(R.string.thread_retry),
                duration = SnackbarDuration.Long,
            )
        if (result == SnackbarResult.ActionPerformed) {
            onRetry()
        }
        return
    }

    snackbarHostState.showSnackbar(
        message = resources.getString(R.string.attach_error_save_all_failed),
        duration = SnackbarDuration.Short,
    )
}
