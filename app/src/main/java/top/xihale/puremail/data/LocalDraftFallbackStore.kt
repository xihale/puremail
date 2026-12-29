package top.xihale.puremail.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Draft
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.feature.compose.ComposeBlock
import top.xihale.puremail.feature.compose.ComposeRichText
import top.xihale.puremail.feature.compose.InlineImageDisplaySize
import top.xihale.puremail.util.isValidEmailAddress
import java.io.File
import java.io.IOException

@Serializable
data class SerializableAddress(
    val name: String? = null,
    val email: String,
) {
    fun toAddress(): Address = Address(name = name, email = email)

    companion object {
        fun from(address: Address): SerializableAddress = SerializableAddress(name = address.name, email = address.email)
    }
}

@Serializable
data class SerializableAttachment(
    val path: String,
    val filename: String,
    val mimeType: String,
    val contentId: String? = null,
    val isInline: Boolean = false,
) {
    fun toOutgoingAttachment(): OutgoingAttachment =
        OutgoingAttachment(
            path = path,
            filename = filename,
            mimeType = mimeType,
            contentId = contentId,
            isInline = isInline,
        )

    companion object {
        fun from(attachment: OutgoingAttachment): SerializableAttachment =
            SerializableAttachment(
                path = attachment.path,
                filename = attachment.filename,
                mimeType = attachment.mimeType,
                contentId = attachment.contentId,
                isInline = attachment.isInline,
            )
    }
}

@Serializable
data class SerializableComposeBlock(
    val type: String,
    val text: String = "",
    val contentId: String? = null,
    val path: String? = null,
    val filename: String? = null,
    val mimeType: String? = null,
    val sizeBytes: Long = 0L,
    val displaySize: String = InlineImageDisplaySize.MEDIUM.name,
) {
    fun toComposeBlock(): ComposeBlock? =
        when (type) {
            TYPE_TEXT -> {
                ComposeBlock.Text(
                    value =
                        androidx.compose.ui.text.input
                            .TextFieldValue(text),
                )
            }

            TYPE_INLINE_IMAGE -> {
                val cid = contentId?.takeIf { it.isNotBlank() } ?: return null
                val filePath = path?.takeIf { it.isNotBlank() } ?: return null
                val size =
                    runCatching { InlineImageDisplaySize.valueOf(displaySize) }
                        .getOrDefault(InlineImageDisplaySize.MEDIUM)
                ComposeBlock.InlineImage(
                    contentId = cid,
                    path = filePath,
                    filename = filename.orEmpty(),
                    mimeType = mimeType ?: "image/jpeg",
                    sizeBytes = sizeBytes,
                    displaySize = size,
                )
            }

            else -> {
                null
            }
        }

    companion object {
        const val TYPE_TEXT = "text"
        const val TYPE_INLINE_IMAGE = "inline_image"

        fun from(block: ComposeBlock): SerializableComposeBlock? =
            when (block) {
                is ComposeBlock.Text -> {
                    SerializableComposeBlock(
                        type = TYPE_TEXT,
                        text = block.value.text,
                    )
                }

                is ComposeBlock.InlineImage -> {
                    SerializableComposeBlock(
                        type = TYPE_INLINE_IMAGE,
                        contentId = block.contentId,
                        path = block.path,
                        filename = block.filename,
                        mimeType = block.mimeType,
                        sizeBytes = block.sizeBytes,
                        displaySize = block.displaySize.name,
                    )
                }

                is ComposeBlock.PendingInlineImage -> {
                    null
                }
            }
    }
}

/**
 * Durable snapshot of an unsynced Compose draft persisted in app-private storage
 * when [MailRepository.saveDraft] fails (e.g. offline or before Drafts mailbox sync).
 *
 * Privacy: never log subject, body, recipients, or pending inputs from this record.
 */
@Serializable
data class LocalFallbackDraft(
    val id: String,
    val accountId: String,
    val from: SerializableAddress? = null,
    val replyTo: SerializableAddress? = null,
    val to: List<SerializableAddress> = emptyList(),
    val cc: List<SerializableAddress> = emptyList(),
    val bcc: List<SerializableAddress> = emptyList(),
    val toInput: String = "",
    val ccInput: String = "",
    val bccInput: String = "",
    val subject: String = "",
    val body: String = "",
    val blocks: List<SerializableComposeBlock> = emptyList(),
    val signature: String = "",
    val signaturePlacement: SignaturePlacement = SignaturePlacement.ABOVE_QUOTE,
    val includeSentFromFooter: Boolean = false,
    val quotedText: String? = null,
    val inReplyToEmailId: String? = null,
    val draftEmailId: String? = null,
    val attachments: List<SerializableAttachment> = emptyList(),
    val mode: String = "NEW",
    val followUpAtMillis: Long? = null,
    val updatedAtMs: Long,
) {
    fun toCoreDraft(): Draft =
        buildDraftPayload(
            accountId = accountId,
            from = from?.toAddress(),
            replyTo = replyTo?.toAddress(),
            to = to.map { it.toAddress() },
            cc = cc.map { it.toAddress() },
            bcc = bcc.map { it.toAddress() },
            subject = subject,
            body = body,
            blocks = blocks.mapNotNull { it.toComposeBlock() },
            signature = signature,
            signaturePlacement = signaturePlacement,
            includeSentFromFooter = includeSentFromFooter,
            quotedText = quotedText,
            inReplyToEmailId = inReplyToEmailId,
            draftEmailId = draftEmailId,
            attachments = attachments.map { it.toOutgoingAttachment() },
            followUpAt = followUpAtMillis,
        )
}

internal fun pruneOrphanedInlineAttachments(
    attachments: List<OutgoingAttachment>,
    blocks: List<ComposeBlock>,
): List<OutgoingAttachment> {
    if (attachments.none { it.isInline }) return attachments
    val activeContentIds =
        blocks
            .filterIsInstance<ComposeBlock.InlineImage>()
            .mapTo(HashSet()) { it.contentId }
    return attachments.filter { attachment ->
        !attachment.isInline || (attachment.contentId != null && attachment.contentId in activeContentIds)
    }
}

internal fun buildDraftPayload(
    accountId: String,
    from: Address?,
    to: List<Address>,
    cc: List<Address>,
    bcc: List<Address>,
    subject: String,
    body: String,
    signature: String,
    includeSentFromFooter: Boolean,
    quotedText: String?,
    inReplyToEmailId: String?,
    draftEmailId: String?,
    attachments: List<OutgoingAttachment>,
    followUpAt: Long? = null,
    blocks: List<ComposeBlock> = emptyList(),
    replyTo: Address? = null,
    signaturePlacement: SignaturePlacement = SignaturePlacement.ABOVE_QUOTE,
): Draft {
    val hasBlockInlineImages = blocks.any { it is ComposeBlock.InlineImage }
    val effectiveBlocks =
        if (blocks.isNotEmpty()) {
            blocks
        } else {
            listOf(
                ComposeBlock.Text(
                    value =
                        androidx.compose.ui.text.input
                            .TextFieldValue(body),
                ),
            )
        }
    val prunedAttachments =
        if (blocks.isNotEmpty()) {
            pruneOrphanedInlineAttachments(attachments, blocks)
        } else {
            attachments.filterNot { it.isInline }
        }
    val isSignatureRich = ComposeRichText.hasRichFormatting(signature)
    val isRich =
        hasBlockInlineImages ||
            ComposeRichText.hasRichFormatting(effectiveBlocks) ||
            isSignatureRich
    val plainSignature =
        if (isSignatureRich) {
            ComposeRichText.toPlainText(signature.trim())
        } else {
            signature.trim()
        }
    val plainCore =
        if (hasBlockInlineImages) {
            ComposeRichText.toPlainText(effectiveBlocks)
        } else if (isRich) {
            ComposeRichText.toPlainText(body.trimEnd())
        } else {
            body.trimEnd()
        }
    val fullBody =
        buildString {
            append(plainCore)

            fun appendSignatureAndFooter() {
                if (plainSignature.isNotBlank()) {
                    if (isNotEmpty()) append("\n\n")
                    append("-- \n")
                    append(plainSignature)
                }
                if (includeSentFromFooter) {
                    if (isNotEmpty()) append("\n\n")
                    append("Sent from PureMail")
                }
            }

            fun appendQuoted() {
                if (!quotedText.isNullOrBlank()) {
                    if (isNotEmpty()) append("\n\n")
                    append(quotedText)
                }
            }
            if (signaturePlacement == SignaturePlacement.BELOW_QUOTE && !quotedText.isNullOrBlank()) {
                appendQuoted()
                appendSignatureAndFooter()
            } else {
                appendSignatureAndFooter()
                appendQuoted()
            }
        }
    val htmlBody =
        if (isRich) {
            ComposeRichText.toHtml(
                blocks = effectiveBlocks,
                signature = signature,
                includeSentFromFooter = includeSentFromFooter,
                quotedText = quotedText,
                signaturePlacement = signaturePlacement,
            )
        } else {
            null
        }
    val validatedReplyTo =
        replyTo
            ?.let { addr ->
                val cleanEmail = addr.email.trim()
                if (isValidEmailAddress(cleanEmail)) {
                    addr.copy(email = cleanEmail)
                } else {
                    null
                }
            }

    return Draft(
        accountId = accountId,
        to = to,
        cc = cc,
        bcc = bcc,
        subject = subject.trim(),
        bodyText = fullBody,
        bodyHtml = htmlBody,
        inReplyToEmailId = inReplyToEmailId,
        draftEmailId = draftEmailId,
        attachments = prunedAttachments,
        from = from,
        replyTo = validatedReplyTo,
        followUpAt = followUpAt,
    )
}

interface LocalDraftFallbackStore {
    val drafts: StateFlow<List<LocalFallbackDraft>>

    suspend fun load(): List<LocalFallbackDraft>

    suspend fun upsert(draft: LocalFallbackDraft)

    suspend fun removeById(id: String)

    suspend fun removeMatching(
        localDraftId: String? = null,
        accountId: String? = null,
        draftEmailId: String? = null,
    )
}

/**
 * In-memory implementation for unit tests when no app-private storage directory is provided.
 */
class InMemoryLocalDraftFallbackStore(
    initialDrafts: List<LocalFallbackDraft> = emptyList(),
) : LocalDraftFallbackStore {
    private val mutex = Mutex()
    private val _drafts = MutableStateFlow(initialDrafts.sortedByDescending { it.updatedAtMs })
    override val drafts: StateFlow<List<LocalFallbackDraft>> = _drafts.asStateFlow()

    override suspend fun load(): List<LocalFallbackDraft> = mutex.withLock { _drafts.value }

    override suspend fun upsert(draft: LocalFallbackDraft) {
        mutex.withLock {
            _drafts.value = mergeFallbackDraft(_drafts.value, draft)
        }
    }

    override suspend fun removeById(id: String) {
        mutex.withLock {
            _drafts.value = _drafts.value.filterNot { it.id == id }
        }
    }

    override suspend fun removeMatching(
        localDraftId: String?,
        accountId: String?,
        draftEmailId: String?,
    ) {
        if (localDraftId == null && draftEmailId == null) return
        mutex.withLock {
            _drafts.value = filterOutMatching(_drafts.value, localDraftId, accountId, draftEmailId)
        }
    }
}

/**
 * App-private file-backed fallback queue serialized with `kotlinx.serialization`.
 * Uses atomic temp-file replacement so partial writes never corrupt existing queued drafts.
 */
class FileLocalDraftFallbackStore(
    private val storageDir: File,
    private val fileName: String = DEFAULT_FILE_NAME,
) : LocalDraftFallbackStore {
    private val mutex = Mutex()
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }
    private val queueFile: File
        get() = File(storageDir, fileName)

    private val _drafts = MutableStateFlow<List<LocalFallbackDraft>>(emptyList())
    override val drafts: StateFlow<List<LocalFallbackDraft>> = _drafts.asStateFlow()

    @Volatile
    private var loadedFromDisk = false

    override suspend fun load(): List<LocalFallbackDraft> =
        mutex.withLock {
            loadLocked()
        }

    override suspend fun upsert(draft: LocalFallbackDraft) {
        mutex.withLock {
            val current = if (loadedFromDisk) _drafts.value else loadLocked()
            val updated = mergeFallbackDraft(current, draft)
            writeLocked(updated)
            _drafts.value = updated
        }
    }

    override suspend fun removeById(id: String) {
        mutex.withLock {
            val current = if (loadedFromDisk) _drafts.value else loadLocked()
            val updated = current.filterNot { it.id == id }
            if (updated.size == current.size) return
            writeLocked(updated)
            _drafts.value = updated
        }
    }

    override suspend fun removeMatching(
        localDraftId: String?,
        accountId: String?,
        draftEmailId: String?,
    ) {
        if (localDraftId == null && draftEmailId == null) return
        mutex.withLock {
            val current = if (loadedFromDisk) _drafts.value else loadLocked()
            val updated = filterOutMatching(current, localDraftId, accountId, draftEmailId)
            if (updated.size == current.size) return
            writeLocked(updated)
            _drafts.value = updated
        }
    }

    private suspend fun loadLocked(): List<LocalFallbackDraft> =
        withContext(Dispatchers.IO) {
            val file = queueFile
            if (!file.isFile) {
                loadedFromDisk = true
                _drafts.value = emptyList()
                return@withContext emptyList()
            }
            val parsed =
                runCatching {
                    val raw = file.readText(Charsets.UTF_8)
                    if (raw.isBlank()) {
                        emptyList()
                    } else {
                        json
                            .decodeFromString<List<LocalFallbackDraft>>(raw)
                            .sortedByDescending { it.updatedAtMs }
                    }
                }.onFailure { err ->
                    Log.w(TAG, "Failed to read local draft fallback store (${err::class.simpleName})")
                }.getOrDefault(emptyList())
            loadedFromDisk = true
            _drafts.value = parsed
            parsed
        }

    private suspend fun writeLocked(entries: List<LocalFallbackDraft>) =
        withContext(Dispatchers.IO) {
            if (!storageDir.exists() && !storageDir.mkdirs()) {
                throw IOException("Could not create local draft storage directory")
            }
            if (!storageDir.isDirectory) {
                throw IOException("Local draft storage path is not a directory")
            }
            val target = queueFile
            if (entries.isEmpty()) {
                if (target.exists() && !target.delete()) {
                    throw IOException("Could not delete empty local draft store file")
                }
                return@withContext
            }
            val encoded = json.encodeToString(entries)
            val tmpFile = File(storageDir, "$fileName.tmp")
            tmpFile.outputStream().use { out ->
                out.write(encoded.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!tmpFile.renameTo(target)) {
                if (target.exists()) {
                    target.delete()
                }
                if (!tmpFile.renameTo(target)) {
                    tmpFile.copyTo(target, overwrite = true)
                    tmpFile.delete()
                }
            }
        }

    companion object {
        private const val TAG = "LocalDraftFallbackStore"
        const val DEFAULT_FILE_NAME = "local_draft_fallback_queue.json"
    }
}

private fun mergeFallbackDraft(
    current: List<LocalFallbackDraft>,
    incoming: LocalFallbackDraft,
): List<LocalFallbackDraft> {
    val filtered =
        current.filterNot { existing ->
            existing.id == incoming.id ||
                (
                    incoming.draftEmailId != null &&
                        existing.accountId == incoming.accountId &&
                        existing.draftEmailId == incoming.draftEmailId
                )
        }
    return (filtered + incoming).sortedByDescending { it.updatedAtMs }
}

private fun filterOutMatching(
    current: List<LocalFallbackDraft>,
    localDraftId: String?,
    accountId: String?,
    draftEmailId: String?,
): List<LocalFallbackDraft> =
    current.filterNot { existing ->
        val matchesId = localDraftId != null && existing.id == localDraftId
        val matchesServerDraft =
            draftEmailId != null &&
                existing.draftEmailId == draftEmailId &&
                (accountId == null || existing.accountId == accountId)
        matchesId || matchesServerDraft
    }
