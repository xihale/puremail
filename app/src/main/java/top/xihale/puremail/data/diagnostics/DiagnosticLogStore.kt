package top.xihale.puremail.data.diagnostics

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.SyncStatus
import top.xihale.puremail.util.UserFacingErrorMapper
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class DiagnosticCategory {
    SYNC,
    AUTH,
    NETWORK,
    BACKUP,
    APP,
}

enum class DiagnosticLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

@Immutable
data class DiagnosticLogEntry(
    val timestampEpochMs: Long,
    val level: DiagnosticLevel,
    val category: DiagnosticCategory,
    val message: String,
) {
    fun formatLine(): String {
        val ts = ISO_UTC_FORMATTER.format(Instant.ofEpochMilli(timestampEpochMs))
        return "[$ts] [${level.name}] [${category.name}] $message"
    }

    companion object {
        private val ISO_UTC_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC)
    }
}

@Immutable
data class DiagnosticLogSnapshot(
    val entries: List<DiagnosticLogEntry> = emptyList(),
    val totalBytes: Long = 0L,
) {
    val entryCount: Int
        get() = entries.size
}

@Immutable
data class DiagnosticDeviceMetadata(
    val appVersionName: String,
    val appVersionCode: Int,
    val androidRelease: String,
    val androidSdkInt: Int,
    val deviceManufacturer: String,
    val deviceModel: String,
    val debugLoggingEnabled: Boolean,
)

/**
 * Bounded, privacy-preserving on-device ring buffer for redacted diagnostic events.
 *
 * Enforces both [maxEntries] (default 500) and [maxBytes] (default 256 KiB) limits.
 * Every recorded message is sanitized via [DiagnosticRedactor.sanitizeEntry] before
 * being stored in memory or persisted to cache.
 *
 * All disk operations on `diagnostics/` run sequentially on a single serialized IO
 * dispatcher so construction, [record], and [clear] never block the calling thread
 * with file I/O.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticLogStore(
    private val cacheDirectory: File? = null,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val clock: () -> Long = { System.currentTimeMillis() },
    scope: CoroutineScope? = null,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val flushDelayMs: Long = DEFAULT_FLUSH_DELAY_MS,
) {
    private val serializedIoDispatcher: CoroutineDispatcher = ioDispatcher.limitedParallelism(1)
    private val storeScope: CoroutineScope =
        scope ?: CoroutineScope(SupervisorJob() + serializedIoDispatcher)

    private val lock = Any()
    private val buffer = ArrayDeque<DiagnosticLogEntry>()
    private var currentBytes: Long = 0L
    private var generation: Long = 0L
    private val pendingWrites = ArrayDeque<DiagnosticLogEntry>()
    private var flushScheduled: Boolean = false
    private var activeFlushJob: Job? = null
    private val pendingIoJobs = mutableSetOf<Job>()

    // Tracked exclusively on serializedIoDispatcher.
    private var onDiskBytes: Long = 0L
    private var onDiskLineCount: Int = 0
    private var needsLeadingNewline: Boolean = false

    @Volatile
    private var verboseEnabled: Boolean = false

    private val _snapshot = MutableStateFlow(DiagnosticLogSnapshot())
    val snapshot: StateFlow<DiagnosticLogSnapshot> = _snapshot.asStateFlow()

    private val hydrationJob: Job? =
        if (cacheDirectory != null) {
            val loadGeneration = synchronized(lock) { generation }
            launchTrackedIo {
                loadFromCacheAsync(loadGeneration)
            }
        } else {
            null
        }

    fun isVerboseEnabled(): Boolean = verboseEnabled

    fun setVerboseEnabled(enabled: Boolean) {
        verboseEnabled = enabled
    }

    /**
     * Records a redacted event into the ring buffer.
     *
     * Events at [DiagnosticLevel.DEBUG] are only recorded when [verboseEnabled] is true.
     * Events at [DiagnosticLevel.INFO], [DiagnosticLevel.WARN], and [DiagnosticLevel.ERROR]
     * are always recorded so sync/auth/backup failures are captured when they occur.
     */
    fun record(
        category: DiagnosticCategory,
        level: DiagnosticLevel,
        message: String?,
        accountIndex: Int? = null,
    ) {
        if (level == DiagnosticLevel.DEBUG && !verboseEnabled) return
        val sanitized = DiagnosticRedactor.sanitizeEntry(message) ?: return
        val formattedMessage =
            if (accountIndex != null) {
                "account=#$accountIndex $sanitized"
            } else {
                sanitized
            }
        val finalMessage = DiagnosticRedactor.sanitizeEntry(formattedMessage) ?: return
        val entry =
            DiagnosticLogEntry(
                timestampEpochMs = clock(),
                level = level,
                category = category,
                message = finalMessage,
            )
        val entryBytes = serializedByteSize(entry)

        var shouldScheduleFlush = false
        var flushGeneration = 0L
        synchronized(lock) {
            buffer.addLast(entry)
            currentBytes += entryBytes
            trimToBoundsLocked()
            _snapshot.value =
                DiagnosticLogSnapshot(
                    entries = buffer.toList(),
                    totalBytes = currentBytes,
                )
            if (cacheDirectory != null && buffer.lastOrNull() === entry) {
                pendingWrites.addLast(entry)
                if (!flushScheduled) {
                    flushScheduled = true
                    shouldScheduleFlush = true
                    flushGeneration = generation
                }
            }
        }

        if (shouldScheduleFlush) {
            scheduleFlush(flushGeneration)
        }
    }

    /**
     * Deletes all buffered diagnostic entries from memory immediately and removes
     * cached log and export files asynchronously on the serialized IO dispatcher.
     */
    fun clear() {
        val clearGeneration: Long
        val previousFlushJob: Job?
        synchronized(lock) {
            buffer.clear()
            currentBytes = 0L
            pendingWrites.clear()
            flushScheduled = false
            generation += 1L
            clearGeneration = generation
            _snapshot.value = DiagnosticLogSnapshot()
            previousFlushJob = activeFlushJob
            activeFlushJob = null
        }
        previousFlushJob?.cancel()

        if (cacheDirectory != null) {
            launchTrackedIo {
                clearCacheDirectoryOnIo(clearGeneration)
            }
        }
    }

    /**
     * Builds a complete, redacted `.txt` diagnostic bundle suitable for preview or sharing.
     */
    fun buildExportBundle(
        metadata: DiagnosticDeviceMetadata,
        accounts: List<Account>,
        syncStates: Map<String, SyncStatus>,
        authRequiredAccountIds: Set<String>,
    ): String {
        val entriesSnapshot = synchronized(lock) { buffer.toList() }
        val generatedAt =
            DateTimeFormatter.ISO_INSTANT
                .withZone(ZoneOffset.UTC)
                .format(Instant.ofEpochMilli(clock()))

        val builder = StringBuilder()
        builder.appendLine("PureMail Diagnostics Report")
        builder.appendLine("Generated: $generatedAt")
        builder.appendLine("App version: ${metadata.appVersionName} (${metadata.appVersionCode})")
        builder.appendLine("Android: ${metadata.androidRelease} (API ${metadata.androidSdkInt})")
        builder.appendLine("Device: ${metadata.deviceManufacturer} ${metadata.deviceModel}".trim())
        builder.appendLine("Debug logging: ${if (metadata.debugLoggingEnabled) "enabled" else "paused"}")
        builder.appendLine()
        builder.appendLine("=== Sync & Connection Health (${accounts.size}) ===")
        if (accounts.isEmpty()) {
            builder.appendLine("No accounts configured")
        } else {
            accounts.forEachIndexed { idx, account ->
                val accountNum = idx + 1
                val needsAuth = account.id in authRequiredAccountIds
                val status = syncStates[account.id]
                val statusSummary =
                    when {
                        needsAuth -> {
                            val failedDetail =
                                (status as? SyncStatus.Failed)
                                    ?.let { UserFacingErrorMapper.mapSyncFailure(it).diagnosticDetail }
                            if (failedDetail != null) {
                                "AUTH_REQUIRED - $failedDetail"
                            } else {
                                "AUTH_REQUIRED"
                            }
                        }

                        status is SyncStatus.Failed -> {
                            val detail = UserFacingErrorMapper.mapSyncFailure(status).diagnosticDetail
                            if (detail != null) {
                                "FAILED (${status.kind.name}) - $detail"
                            } else {
                                "FAILED (${status.kind.name})"
                            }
                        }

                        status is SyncStatus.Syncing -> {
                            "SYNCING"
                        }

                        status is SyncStatus.Offline -> {
                            "OFFLINE"
                        }

                        status is SyncStatus.Idle -> {
                            val synced =
                                status.lastSyncedAt?.let { secs ->
                                    DateTimeFormatter.ISO_INSTANT
                                        .withZone(ZoneOffset.UTC)
                                        .format(Instant.ofEpochSecond(secs.toLong()))
                                }
                            if (synced != null) "HEALTHY (last sync $synced)" else "HEALTHY"
                        }

                        else -> {
                            "HEALTHY"
                        }
                    }
                builder.appendLine("Account #$accountNum (${account.authentication.name}): $statusSummary")
            }
        }
        builder.appendLine()
        builder.appendLine("=== Recent Diagnostic Events (${entriesSnapshot.size}) ===")
        if (entriesSnapshot.isEmpty()) {
            builder.appendLine("No diagnostic events recorded.")
        } else {
            entriesSnapshot.forEach { entry ->
                builder.appendLine(entry.formatLine())
            }
        }

        return DiagnosticRedactor.sanitizeExportBundle(builder.toString().trimEnd())
    }

    /**
     * Writes the sanitized diagnostic bundle to a `.txt` file inside the diagnostics cache directory.
     *
     * Awaits any in-flight background cache hydration so prior-session logs are included.
     */
    fun writeExportFile(
        metadata: DiagnosticDeviceMetadata,
        accounts: List<Account>,
        syncStates: Map<String, SyncStatus>,
        authRequiredAccountIds: Set<String>,
    ): File {
        val dir = requireNotNull(cacheDirectory) { "cacheDirectory must be configured to export logs" }
        val pendingHydration = hydrationJob
        if (pendingHydration != null && !pendingHydration.isCompleted) {
            runBlocking { pendingHydration.join() }
        }
        return runBlocking(serializedIoDispatcher) {
            val diagnosticsDir = File(dir, DIR_DIAGNOSTICS).apply { mkdirs() }
            // Remove stale export files so cache stays tidy.
            diagnosticsDir
                .listFiles { file ->
                    file.isFile && file.name.startsWith(EXPORT_FILE_PREFIX) && file.name.endsWith(".txt")
                }?.forEach { it.delete() }

            val content =
                buildExportBundle(
                    metadata = metadata,
                    accounts = accounts,
                    syncStates = syncStates,
                    authRequiredAccountIds = authRequiredAccountIds,
                )
            val fileName = "${EXPORT_FILE_PREFIX}${clock()}.txt"
            val exportFile = File(diagnosticsDir, fileName)
            exportFile.writeText(content, Charsets.UTF_8)
            exportFile
        }
    }

    /**
     * Suspends until all in-flight background IO operations (hydration, batched appends,
     * compactions, and asynchronous clears) have completed.
     */
    internal suspend fun awaitPendingIo() {
        while (true) {
            val jobs = synchronized(lock) { pendingIoJobs.toList() }
            if (jobs.isEmpty()) break
            jobs.forEach { it.join() }
        }
    }

    private fun launchTrackedIo(block: suspend CoroutineScope.() -> Unit): Job {
        val job = storeScope.launch(serializedIoDispatcher, start = CoroutineStart.LAZY, block = block)
        synchronized(lock) {
            pendingIoJobs.add(job)
        }
        job.invokeOnCompletion {
            synchronized(lock) {
                pendingIoJobs.remove(job)
            }
        }
        job.start()
        return job
    }

    private fun scheduleFlush(scheduledGeneration: Long) {
        val job =
            launchTrackedIo {
                if (flushDelayMs > 0L) {
                    delay(flushDelayMs)
                }
                flushPendingWritesOnIo(scheduledGeneration)
            }
        synchronized(lock) {
            if (generation == scheduledGeneration) {
                activeFlushJob = job
            }
        }
    }

    private fun trimToBoundsLocked() {
        while (buffer.size > maxEntries || (currentBytes > maxBytes && buffer.size > 1)) {
            val removed = buffer.removeFirst()
            currentBytes = (currentBytes - serializedByteSize(removed)).coerceAtLeast(0L)
        }
        if (buffer.size == 1 && currentBytes > maxBytes) {
            buffer.clear()
            currentBytes = 0L
        }
    }

    private fun serializedByteSize(entry: DiagnosticLogEntry): Long = (entry.formatLine().toByteArray(Charsets.UTF_8).size + 1).toLong()

    private fun ringBufferFile(): File? = cacheDirectory?.let { File(File(it, DIR_DIAGNOSTICS), RING_BUFFER_FILENAME) }

    private fun loadFromCacheAsync(loadGeneration: Long) {
        if (synchronized(lock) { generation != loadGeneration }) return
        val file = ringBufferFile() ?: return
        if (!file.isFile) return

        val rawContent = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return
        val initialFileBytes = runCatching { file.length() }.getOrDefault(0L)
        val rawLines =
            if (rawContent.isEmpty()) {
                emptyList()
            } else {
                rawContent.split('\n').let { split ->
                    if (split.isNotEmpty() && split.last().isEmpty()) split.dropLast(1) else split
                }
            }
        val parsedEntries = rawLines.mapNotNull { parsePersistedLine(it) }

        var snapshotForCompaction: List<DiagnosticLogEntry>? = null
        synchronized(lock) {
            if (generation != loadGeneration) return
            if (parsedEntries.isNotEmpty()) {
                val preHydrationEntries = buffer.toList()
                buffer.clear()
                currentBytes = 0L
                for (entry in parsedEntries) {
                    buffer.addLast(entry)
                    currentBytes += serializedByteSize(entry)
                }
                for (entry in preHydrationEntries) {
                    buffer.addLast(entry)
                    currentBytes += serializedByteSize(entry)
                }
                trimToBoundsLocked()
                _snapshot.value =
                    DiagnosticLogSnapshot(
                        entries = buffer.toList(),
                        totalBytes = currentBytes,
                    )
            }
            if (pendingWrites.isEmpty() && (initialFileBytes > maxBytes * 2L || rawLines.size > maxEntries * 2)) {
                snapshotForCompaction = buffer.toList()
            }
        }

        onDiskBytes = initialFileBytes
        onDiskLineCount = rawLines.size
        needsLeadingNewline = rawContent.isNotEmpty() && !rawContent.endsWith('\n')

        val compactEntries = snapshotForCompaction
        if (compactEntries != null && synchronized(lock) { generation == loadGeneration }) {
            compactFileOnIo(file, compactEntries)
        }
    }

    private fun flushPendingWritesOnIo(scheduledGeneration: Long) {
        val batch: List<DiagnosticLogEntry>
        val snapshotForCompaction: List<DiagnosticLogEntry>
        synchronized(lock) {
            if (generation != scheduledGeneration) return
            flushScheduled = false
            activeFlushJob = null
            if (pendingWrites.isEmpty()) return
            batch = pendingWrites.toList()
            pendingWrites.clear()
            snapshotForCompaction = buffer.toList()
        }

        val file = ringBufferFile() ?: return
        if (synchronized(lock) { generation != scheduledGeneration }) return

        runCatching {
            file.parentFile?.mkdirs()
            val payload =
                buildString {
                    if (needsLeadingNewline && file.isFile && file.length() > 0L) {
                        append('\n')
                    }
                    for (entry in batch) {
                        append(entry.formatLine()).append('\n')
                    }
                }
            val payloadBytes = payload.toByteArray(Charsets.UTF_8)
            FileOutputStream(file, true).use { output ->
                output.write(payloadBytes)
            }
            onDiskBytes += payloadBytes.size.toLong()
            onDiskLineCount += batch.size
            needsLeadingNewline = false
        }

        if (onDiskBytes > maxBytes * 2L || onDiskLineCount > maxEntries * 2) {
            if (synchronized(lock) { generation == scheduledGeneration }) {
                compactFileOnIo(file, snapshotForCompaction)
            }
        }
    }

    private fun compactFileOnIo(
        file: File,
        entries: List<DiagnosticLogEntry>,
    ) {
        runCatching {
            val parent = file.parentFile ?: return
            parent.mkdirs()
            val tempFile = File(parent, "$RING_BUFFER_FILENAME.tmp")
            val payload =
                if (entries.isEmpty()) {
                    ""
                } else {
                    buildString {
                        for (entry in entries) {
                            append(entry.formatLine()).append('\n')
                        }
                    }
                }
            val bytes = payload.toByteArray(Charsets.UTF_8)
            tempFile.writeBytes(bytes)
            val moved =
                runCatching {
                    Files.move(
                        tempFile.toPath(),
                        file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE,
                    )
                    true
                }.getOrElse {
                    runCatching {
                        Files.move(
                            tempFile.toPath(),
                            file.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                        true
                    }.getOrElse {
                        tempFile.renameTo(file)
                    }
                }
            if (moved) {
                onDiskBytes = bytes.size.toLong()
                onDiskLineCount = entries.size
                needsLeadingNewline = false
            } else {
                tempFile.delete()
            }
        }
    }

    private fun clearCacheDirectoryOnIo(clearGeneration: Long) {
        if (synchronized(lock) { generation != clearGeneration }) return
        val dir = cacheDirectory?.let { File(it, DIR_DIAGNOSTICS) } ?: return
        runCatching {
            if (dir.isDirectory) {
                dir.listFiles()?.forEach { child -> child.deleteRecursively() }
            }
        }
        onDiskBytes = 0L
        onDiskLineCount = 0
        needsLeadingNewline = false
    }

    private fun parsePersistedLine(line: String): DiagnosticLogEntry? {
        val match = PERSISTED_LINE_REGEX.matchEntire(line.trim()) ?: return null
        val epochMs = runCatching { Instant.parse(match.groupValues[1]).toEpochMilli() }.getOrNull() ?: return null
        val level =
            runCatching { DiagnosticLevel.valueOf(match.groupValues[2].uppercase(Locale.US)) }.getOrNull()
                ?: return null
        val category =
            runCatching { DiagnosticCategory.valueOf(match.groupValues[3].uppercase(Locale.US)) }.getOrNull()
                ?: return null
        val sanitizedMessage = DiagnosticRedactor.sanitizeEntry(match.groupValues[4]) ?: return null
        return DiagnosticLogEntry(
            timestampEpochMs = epochMs,
            level = level,
            category = category,
            message = sanitizedMessage,
        )
    }

    companion object {
        const val DIR_DIAGNOSTICS = "diagnostics"
        const val RING_BUFFER_FILENAME = "diagnostic_events.log"
        const val EXPORT_FILE_PREFIX = "puremail-diagnostics-"
        const val DEFAULT_MAX_ENTRIES = 500
        const val DEFAULT_MAX_BYTES = 256L * 1024L
        const val DEFAULT_FLUSH_DELAY_MS = 200L

        private val PERSISTED_LINE_REGEX =
            Regex("""^\[([^\]]+)]\s+\[([A-Z]+)]\s+\[([A-Z]+)]\s+(.+)$""")
    }
}
