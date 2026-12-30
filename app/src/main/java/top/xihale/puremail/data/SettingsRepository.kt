package top.xihale.puremail.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import top.xihale.puremail.core.BurstBundleConfig
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.ThreadFilter
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.core.ThreadSortOrder
import top.xihale.puremail.push.PushTransportMode
import top.xihale.puremail.util.isValidEmailAddress
import java.util.Locale

enum class ThemePreference {
    SYSTEM,
    LIGHT,
    DARK,
}

enum class SwipeAction {
    ARCHIVE,
    DELETE,
    MARK_READ,
    FLAG,
    PIN,
    REMIND,
    MUTE,
    REPORT_SPAM,
    NONE,
}

@Serializable
enum class AutoAdvanceBehavior {
    NEWER,
    OLDER,
    BACK_TO_LIST,
}

@Serializable
enum class DefaultReplyAction {
    REPLY,
    REPLY_ALL,
}

enum class TimeFormatPreference {
    SYSTEM,
    H12,
    H24,
}

@Serializable
enum class InboxDensity {
    COMFORTABLE,
    DEFAULT,
    COMPACT,
}

@Serializable
enum class BodyPrefetchPolicy {
    WIFI_ONLY,
    ALWAYS,
    OFF,
}

@Serializable
enum class NotificationTriageAction {
    ARCHIVE,
    DELETE,
}

enum class MailDeliveryMode {
    INSTANT,
    PERIODIC,
    MANUAL,
}

/**
 * Legacy per-stream cadence enum retained solely for backward-compatible DataStore
 * deserialization and one-time migration into SQLite [top.xihale.puremail.core.StreamRule].
 */
@Serializable
enum class StreamDeliveryCadence {
    INSTANT,
    BURST_COALESCED,
    SCHEDULED_DIGEST,
    SILENT_IN_INBOX,
}

@Serializable
data class UnbundledStreamRecord(
    val accountId: String,
    val mailboxId: String,
    val streamKey: String,
    val expiresAt: Long,
) {
    val key: String
        get() = BurstBundleConfig.streamUnbundleKey(accountId, mailboxId, streamKey)
}

@Serializable
enum class SignaturePlacement {
    ABOVE_QUOTE,
    BELOW_QUOTE,
}

@Serializable
data class AccountIdentity(
    val id: String,
    val name: String,
    val email: String,
    val replyTo: String? = null,
    val signature: String = "",
    val signaturePlacement: SignaturePlacement = SignaturePlacement.ABOVE_QUOTE,
    val includeSignatureOnReplies: Boolean = true,
    val isPrimary: Boolean = false,
) {
    companion object {
        const val PRIMARY_ID_PREFIX = "primary:"

        fun primaryId(accountId: String): String = "$PRIMARY_ID_PREFIX$accountId"
    }
}

@Serializable
enum class InboxSortOrder {
    NEWEST_FIRST,
    OLDEST_FIRST,
    UNREAD_FIRST,
    STARRED_FIRST,
    SENDER_ASC,
    ;

    fun toThreadSortOrder(): ThreadSortOrder =
        when (this) {
            NEWEST_FIRST -> ThreadSortOrder.NEWEST_FIRST
            OLDEST_FIRST -> ThreadSortOrder.OLDEST_FIRST
            UNREAD_FIRST -> ThreadSortOrder.UNREAD_FIRST
            STARRED_FIRST -> ThreadSortOrder.STARRED_FIRST
            SENDER_ASC -> ThreadSortOrder.SENDER_ASC
        }
}

@Serializable
data class FilterCriteria(
    val unread: Boolean = false,
    val flagged: Boolean = false,
    val pinned: Boolean = false,
    val toMe: Boolean = false,
    val ccMe: Boolean = false,
    val withAttachment: Boolean = false,
    val since: Double? = null,
    val accountIds: List<String> = emptyList(),
) {
    fun isEmpty(): Boolean = !unread && !flagged && !pinned && !toMe && !ccMe && !withAttachment && since == null && accountIds.isEmpty()

    fun scopedFor(scope: ThreadScope): FilterCriteria =
        when (scope) {
            is ThreadScope.Mailbox -> copy(accountIds = emptyList())

            is ThreadScope.Unified,
            is ThreadScope.UnifiedStarred,
            is ThreadScope.UnifiedSent,
            is ThreadScope.UnifiedDrafts,
            is ThreadScope.UnifiedAllMail,
            is ThreadScope.Snoozed,
            is ThreadScope.Muted,
            -> this
        }

    fun toThreadFilter(
        keepThreadIds: List<String> = emptyList(),
        sortOrder: ThreadSortOrder = ThreadSortOrder.NEWEST_FIRST,
    ): ThreadFilter =
        ThreadFilter(
            unread = unread,
            flagged = flagged,
            pinned = pinned,
            toMe = toMe,
            ccMe = ccMe,
            withAttachment = withAttachment,
            since = since,
            accountIds = accountIds,
            keepThreadIds = keepThreadIds,
            sortOrder = sortOrder,
        )
}

@Serializable
data class UserSettings(
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val dynamicColor: Boolean = false,
    val pureDark: Boolean = false,
    val language: String = "system",
    val timeFormat: TimeFormatPreference = TimeFormatPreference.SYSTEM,
    val inboxDensity: InboxDensity = InboxDensity.DEFAULT,
    val previewLines: Int = SettingsRepository.DEFAULT_PREVIEW_LINES,
    val readingTextScalePercent: Int = SettingsRepository.DEFAULT_READING_TEXT_SCALE_PERCENT,
    val hapticsEnabled: Boolean = true,
    val reduceMotion: Boolean = false,
    val loadRemoteImages: Boolean = false,
    val allowedRemoteImageSenders: Set<String> = emptySet(),
    val contactPictures: Boolean = true,
    val deviceContactsSuggestionsEnabled: Boolean = true,
    val contactsPermissionBannerDismissed: Boolean = false,
    val contactsPermissionRequested: Boolean = false,
    val sentFromFooter: Boolean = false,
    val defaultAccountId: String? = null,
    val signatures: Map<String, String> = emptyMap(),
    val accountNames: Map<String, String> = emptyMap(),
    val identities: Map<String, List<AccountIdentity>> = emptyMap(),
    val notificationsEnabled: Boolean = true,
    val backgroundSyncEnabled: Boolean = true,
    val backgroundSyncIntervalMinutes: Int = 30,
    val pushEnabled: Boolean = false,
    val setupGuideCompleted: Boolean = false,
    val silencedAccountIds: Set<String> = emptySet(),
    val notificationCategories: Set<Category> = setOf(Category.PRIMARY, Category.TRANSACTIONS),
    val silentNotificationCategories: Set<Category> = setOf(Category.UPDATES, Category.PROMOTIONS),
    val categoriesEnabled: Boolean = true,
    val conversationView: Boolean = true,
    val pinnedSectionCollapsed: Boolean = false,
    val collapsedIds: Set<String> = emptySet(),
    val accountOrder: List<String> = emptyList(),
    val filterEnabled: Boolean = false,
    val filterCriteria: FilterCriteria = FilterCriteria(),
    val inboxSortOrder: InboxSortOrder = InboxSortOrder.NEWEST_FIRST,
    val inviteAnswers: Map<String, String> = emptyMap(),
    val swipeLeft: SwipeAction = SwipeAction.ARCHIVE,
    val swipeRight: SwipeAction = SwipeAction.MARK_READ,
    val autoAdvance: AutoAdvanceBehavior = AutoAdvanceBehavior.BACK_TO_LIST,
    val defaultReplyAction: DefaultReplyAction = DefaultReplyAction.REPLY,
    val undoSendDelaySeconds: Int = 5,
    val confirmBeforeDeleting: Boolean = false,
    val confirmBeforeArchiving: Boolean = false,
    val confirmBeforeSending: Boolean = false,
    // Security & Privacy
    val appLockEnabled: Boolean = false,
    val appLockTimeoutSeconds: Int = 0,
    val hideAppInRecents: Boolean = false,
    // Notification Optimization
    val notificationPrivacyHideContent: Boolean = false,
    val notificationQuietHoursEnabled: Boolean = false,
    val quietHoursStartHour: Int = 22,
    val quietHoursEndHour: Int = 7,
    val notificationGroupByAccount: Boolean = true,
    val notificationShowQuickActions: Boolean = true,
    val notificationPrimaryAction: NotificationTriageAction = NotificationTriageAction.ARCHIVE,
    val liveUpdatesEnabled: Boolean = true,
    val notificationBurstWindowMinutes: Int = 15,
    val notificationDigestEnabled: Boolean = false,
    val notificationDigestHour: Int = 8,
    val notificationDigestMinute: Int = 0,
    // Self-Hosted Push Relay
    val pushRelayEnabled: Boolean = false,
    val pushRelayUrl: String = "",
    val pushRelayMode: PushTransportMode = PushTransportMode.UNIFIED_PUSH,
    val unifiedPushEndpoint: String = "",
    val pushRelayAccountIds: Set<String> = emptySet(),
    val pushRelayAutoSyncNewAccounts: Boolean = true,
    val unifiedPushDistributorPackage: String = "",
    // Storage & Cache
    val attachmentCacheLimitMb: Int = 250,
    val bodyCacheLimitMb: Int = 250,
    val bodyCacheRetentionDays: Int = 90,
    val bodyPrefetchPolicy: BodyPrefetchPolicy = BodyPrefetchPolicy.WIFI_ONLY,
    // Virtual Burst Bundles & Per-Stream Delivery Cadence
    val unbundledStreams: Map<String, UnbundledStreamRecord> = emptyMap(),
    val streamCadences: Map<String, StreamDeliveryCadence> = emptyMap(),
    // Search History (local only, capped at 12)
    val recentSearchQueries: List<String> = emptyList(),
    // Diagnostics
    val debugLoggingEnabled: Boolean = false,
) {
    val selectedMailDeliveryMode: MailDeliveryMode
        get() =
            when {
                pushEnabled -> MailDeliveryMode.INSTANT
                backgroundSyncEnabled -> MailDeliveryMode.PERIODIC
                else -> MailDeliveryMode.MANUAL
            }

    fun activeUnbundledStreamKeys(nowMs: Long = System.currentTimeMillis()): List<String> =
        unbundledStreams.values
            .asSequence()
            .filter { it.expiresAt > nowMs }
            .map { it.key }
            .distinct()
            .toList()

    fun resolvePrimaryIdentity(
        accountId: String,
        accountEmail: String,
        accountDisplayName: String = "",
    ): AccountIdentity {
        val stored =
            identities[accountId].orEmpty().firstOrNull {
                it.isPrimary ||
                    it.id == AccountIdentity.primaryId(accountId) ||
                    it.email.equals(accountEmail, ignoreCase = true)
            }
        val fallbackName = accountNames[accountId]?.takeIf { it.isNotBlank() } ?: accountDisplayName
        return if (stored != null) {
            stored.copy(
                id = AccountIdentity.primaryId(accountId),
                name = stored.name.ifBlank { fallbackName },
                email = accountEmail,
                isPrimary = true,
            )
        } else {
            AccountIdentity(
                id = AccountIdentity.primaryId(accountId),
                name = fallbackName,
                email = accountEmail,
                signature = signatures[accountId].orEmpty(),
                isPrimary = true,
            )
        }
    }

    fun resolveAliasIdentities(
        accountId: String,
        accountEmail: String,
    ): List<AccountIdentity> =
        identities[accountId].orEmpty().filterNot {
            it.isPrimary ||
                it.id == AccountIdentity.primaryId(accountId) ||
                it.email.equals(accountEmail, ignoreCase = true)
        }

    fun resolveAllIdentities(
        accountId: String,
        accountEmail: String,
        accountDisplayName: String = "",
    ): List<AccountIdentity> =
        listOf(resolvePrimaryIdentity(accountId, accountEmail, accountDisplayName)) +
            resolveAliasIdentities(accountId, accountEmail)

    fun resolveIdentityForEmail(
        accountId: String,
        accountEmail: String,
        accountDisplayName: String = "",
        fromEmail: String? = null,
    ): AccountIdentity {
        val all = resolveAllIdentities(accountId, accountEmail, accountDisplayName)
        if (fromEmail.isNullOrBlank()) return all.first()
        return all.firstOrNull { it.email.equals(fromEmail.trim(), ignoreCase = true) } ?: all.first()
    }
}

interface SettingsRepository {
    val settings: StateFlow<UserSettings>
    val isLoaded: StateFlow<Boolean>

    fun nowMs(): Long = System.currentTimeMillis()

    suspend fun update(transform: (UserSettings) -> UserSettings)

    suspend fun setThemePreference(preference: ThemePreference) = update { it.copy(themePreference = preference) }

    suspend fun setDynamicColor(enabled: Boolean) = update { it.copy(dynamicColor = enabled) }

    suspend fun setPureDark(enabled: Boolean) = update { it.copy(pureDark = enabled) }

    suspend fun setLanguage(language: String) = update { it.copy(language = language) }

    suspend fun setTimeFormat(format: TimeFormatPreference) = update { it.copy(timeFormat = format) }

    suspend fun setInboxDensity(density: InboxDensity) = update { it.copy(inboxDensity = density) }

    suspend fun setPreviewLines(lines: Int) = update { it.copy(previewLines = clampPreviewLines(lines)) }

    suspend fun setReadingTextScalePercent(percent: Int) = update { it.copy(readingTextScalePercent = clampReadingTextScalePercent(percent)) }

    suspend fun setHapticsEnabled(enabled: Boolean) = update { it.copy(hapticsEnabled = enabled) }

    suspend fun setReduceMotion(enabled: Boolean) = update { it.copy(reduceMotion = enabled) }

    suspend fun setLoadRemoteImages(enabled: Boolean) = update { it.copy(loadRemoteImages = enabled) }

    suspend fun allowRemoteImageSender(senderEmail: String) {
        val normalized = normalizeAllowedRemoteImageSender(senderEmail) ?: return
        update { current ->
            if (normalized in current.allowedRemoteImageSenders) {
                current
            } else {
                current.copy(allowedRemoteImageSenders = current.allowedRemoteImageSenders + normalized)
            }
        }
    }

    suspend fun removeAllowedRemoteImageSender(senderEmail: String) {
        val normalized = normalizeAllowedRemoteImageSender(senderEmail) ?: senderEmail.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return
        update { current ->
            if (normalized !in current.allowedRemoteImageSenders) {
                current
            } else {
                current.copy(allowedRemoteImageSenders = current.allowedRemoteImageSenders - normalized)
            }
        }
    }

    suspend fun clearAllowedRemoteImageSenders() =
        update { current ->
            if (current.allowedRemoteImageSenders.isEmpty()) {
                current
            } else {
                current.copy(allowedRemoteImageSenders = emptySet())
            }
        }

    suspend fun setContactPictures(enabled: Boolean) = update { it.copy(contactPictures = enabled) }

    suspend fun setDeviceContactsSuggestionsEnabled(enabled: Boolean) =
        update {
            it.copy(
                deviceContactsSuggestionsEnabled = enabled,
                contactsPermissionBannerDismissed = if (enabled) false else it.contactsPermissionBannerDismissed,
            )
        }

    suspend fun setContactsPermissionBannerDismissed(dismissed: Boolean) = update { it.copy(contactsPermissionBannerDismissed = dismissed) }

    suspend fun setContactsPermissionRequested(requested: Boolean = true) = update { it.copy(contactsPermissionRequested = requested) }

    suspend fun setSentFromFooter(enabled: Boolean) = update { it.copy(sentFromFooter = enabled) }

    suspend fun setDefaultAccountId(accountId: String?) = update { it.copy(defaultAccountId = accountId) }

    suspend fun setSignature(
        accountId: String,
        signature: String,
    ) = update { current ->
        val existingList = current.identities[accountId].orEmpty()
        val primaryIdx =
            existingList.indexOfFirst {
                it.isPrimary || it.id == AccountIdentity.primaryId(accountId)
            }
        val updatedSigs = current.signatures.toMutableMap()
        if (primaryIdx >= 0) {
            val updatedList = existingList.toMutableList()
            updatedList[primaryIdx] = updatedList[primaryIdx].copy(signature = signature)
            val updatedIdentities = current.identities.toMutableMap()
            updatedIdentities[accountId] = updatedList
            updatedSigs.remove(accountId)
            current.copy(signatures = updatedSigs, identities = updatedIdentities)
        } else {
            if (signature.isBlank()) updatedSigs.remove(accountId) else updatedSigs[accountId] = signature
            current.copy(signatures = updatedSigs)
        }
    }

    suspend fun setAccountName(
        accountId: String,
        name: String,
    ) = update { current ->
        val updated = current.accountNames.toMutableMap()
        if (name.isBlank()) updated.remove(accountId) else updated[accountId] = name
        current.copy(accountNames = updated)
    }

    suspend fun setIdentities(
        accountId: String,
        identities: List<AccountIdentity>,
    ) = update { current ->
        val updated = current.identities.toMutableMap()
        if (identities.isEmpty()) updated.remove(accountId) else updated[accountId] = identities
        current.copy(identities = updated)
    }

    suspend fun upsertIdentity(
        accountId: String,
        identity: AccountIdentity,
    ) = update { current ->
        val existing = current.identities[accountId].orEmpty().toMutableList()
        val matchIdx =
            if (identity.isPrimary) {
                existing.indexOfFirst { it.isPrimary || it.id == AccountIdentity.primaryId(accountId) }
            } else {
                existing.indexOfFirst { it.id == identity.id }
            }
        val normalized =
            if (identity.isPrimary) {
                identity.copy(id = AccountIdentity.primaryId(accountId), isPrimary = true)
            } else {
                identity
            }
        if (matchIdx >= 0) {
            existing[matchIdx] = normalized
        } else if (normalized.isPrimary) {
            existing.add(0, normalized)
        } else {
            existing.add(normalized)
        }
        val updatedIdentities = current.identities.toMutableMap()
        updatedIdentities[accountId] = existing

        val updatedSignatures = current.signatures.toMutableMap()
        val updatedAccountNames = current.accountNames.toMutableMap()
        if (normalized.isPrimary) {
            // Once migrated onto the primary identity profile, clear the legacy account-level entry
            // so clearing the primary signature does not resurrect the old value.
            updatedSignatures.remove(accountId)
            if (normalized.name.isBlank()) {
                updatedAccountNames.remove(accountId)
            } else {
                updatedAccountNames[accountId] = normalized.name
            }
        }
        current.copy(
            identities = updatedIdentities,
            signatures = updatedSignatures,
            accountNames = updatedAccountNames,
        )
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) = update { it.copy(notificationsEnabled = enabled) }

    suspend fun setBackgroundSyncEnabled(enabled: Boolean) = update { it.copy(backgroundSyncEnabled = enabled) }

    suspend fun setBackgroundSyncIntervalMinutes(minutes: Int) =
        update {
            it.copy(backgroundSyncIntervalMinutes = minutes.coerceIn(1, 60))
        }

    suspend fun setPushEnabled(enabled: Boolean) = update { it.copy(pushEnabled = enabled) }

    suspend fun setMailDeliveryMode(mode: MailDeliveryMode) =
        update {
            when (mode) {
                MailDeliveryMode.INSTANT -> it.copy(pushEnabled = true, backgroundSyncEnabled = false)
                MailDeliveryMode.PERIODIC -> it.copy(pushEnabled = false, backgroundSyncEnabled = true)
                MailDeliveryMode.MANUAL -> it.copy(pushEnabled = false, backgroundSyncEnabled = false)
            }
        }

    suspend fun setSetupGuideCompleted(completed: Boolean) = update { it.copy(setupGuideCompleted = completed) }

    suspend fun applySetupGuideChoices(
        notificationsEnabled: Boolean,
        backgroundSyncEnabled: Boolean,
        pushEnabled: Boolean,
        backgroundSyncIntervalMinutes: Int? = null,
    ) = update {
        it.copy(
            notificationsEnabled = notificationsEnabled,
            backgroundSyncEnabled = backgroundSyncEnabled,
            pushEnabled = pushEnabled,
            backgroundSyncIntervalMinutes =
                backgroundSyncIntervalMinutes?.coerceIn(1, 60)
                    ?: it.backgroundSyncIntervalMinutes,
            setupGuideCompleted = true,
        )
    }

    suspend fun setAccountSilenced(
        accountId: String,
        silenced: Boolean,
    ) = update { current ->
        val updated = current.silencedAccountIds.toMutableSet()
        if (silenced) updated.add(accountId) else updated.remove(accountId)
        current.copy(silencedAccountIds = updated)
    }

    suspend fun setNotificationCategories(categories: Set<Category>) = update { it.copy(notificationCategories = categories) }

    suspend fun setNotificationCategorySilent(
        category: Category,
        silent: Boolean,
    ) = update { current ->
        val updated = current.silentNotificationCategories.toMutableSet()
        if (silent) updated.add(category) else updated.remove(category)
        current.copy(silentNotificationCategories = updated)
    }

    suspend fun setNotificationBurstWindowMinutes(minutes: Int) =
        update {
            it.copy(notificationBurstWindowMinutes = minutes.coerceIn(1, 120))
        }

    suspend fun setNotificationDigestEnabled(enabled: Boolean) =
        update {
            it.copy(notificationDigestEnabled = enabled)
        }

    suspend fun setNotificationDigestTime(
        hour: Int,
        minute: Int,
    ) = update {
        it.copy(
            notificationDigestHour = hour.coerceIn(0, 23),
            notificationDigestMinute = minute.coerceIn(0, 59),
        )
    }

    suspend fun setCategoriesEnabled(enabled: Boolean) = update { it.copy(categoriesEnabled = enabled) }

    suspend fun setConversationView(enabled: Boolean) = update { it.copy(conversationView = enabled) }

    suspend fun setPinnedSectionCollapsed(collapsed: Boolean) = update { it.copy(pinnedSectionCollapsed = collapsed) }

    suspend fun toggleCollapsed(id: String) =
        update { current ->
            val updated = current.collapsedIds.toMutableSet()
            if (!updated.add(id)) updated.remove(id)
            current.copy(collapsedIds = updated)
        }

    suspend fun setFilter(
        criteria: FilterCriteria,
        enabled: Boolean = !criteria.isEmpty(),
    ) = update { it.copy(filterCriteria = criteria, filterEnabled = enabled && !criteria.isEmpty()) }

    suspend fun setInboxSortOrder(sortOrder: InboxSortOrder) = update { it.copy(inboxSortOrder = sortOrder) }

    suspend fun setFilterAndSort(
        criteria: FilterCriteria,
        sortOrder: InboxSortOrder,
        enabled: Boolean = !criteria.isEmpty(),
    ) = update {
        it.copy(
            filterCriteria = criteria,
            filterEnabled = enabled && !criteria.isEmpty(),
            inboxSortOrder = sortOrder,
        )
    }

    suspend fun clearFilter() =
        update {
            it.copy(
                filterCriteria = FilterCriteria(),
                filterEnabled = false,
                inboxSortOrder = InboxSortOrder.NEWEST_FIRST,
            )
        }

    suspend fun recordSearchQuery(query: String) {
        val normalized = query.trim()
        if (normalized.isEmpty()) return
        update { current ->
            val updated =
                (
                    listOf(normalized) +
                        current.recentSearchQueries.filterNot {
                            it.equals(normalized, ignoreCase = true)
                        }
                ).take(MAX_RECENT_SEARCH_QUERIES)
            current.copy(recentSearchQueries = updated)
        }
    }

    suspend fun removeSearchQuery(query: String) =
        update { current ->
            current.copy(recentSearchQueries = current.recentSearchQueries.filterNot { it == query })
        }

    suspend fun clearSearchHistory() =
        update { current ->
            if (current.recentSearchQueries.isEmpty()) current else current.copy(recentSearchQueries = emptyList())
        }

    suspend fun setInviteAnswer(
        emailId: String,
        answer: String,
    ) = update { current ->
        current.copy(inviteAnswers = current.inviteAnswers + (emailId to answer))
    }

    suspend fun setSwipeLeft(action: SwipeAction) = update { it.copy(swipeLeft = action) }

    suspend fun setSwipeRight(action: SwipeAction) = update { it.copy(swipeRight = action) }

    suspend fun setAutoAdvance(behavior: AutoAdvanceBehavior) = update { it.copy(autoAdvance = behavior) }

    suspend fun setDefaultReplyAction(action: DefaultReplyAction) = update { it.copy(defaultReplyAction = action) }

    suspend fun setUndoSendDelaySeconds(seconds: Int) =
        update {
            it.copy(undoSendDelaySeconds = seconds.coerceIn(0, 30))
        }

    suspend fun setConfirmBeforeDeleting(enabled: Boolean) = update { it.copy(confirmBeforeDeleting = enabled) }

    suspend fun setConfirmBeforeArchiving(enabled: Boolean) = update { it.copy(confirmBeforeArchiving = enabled) }

    suspend fun setConfirmBeforeSending(enabled: Boolean) = update { it.copy(confirmBeforeSending = enabled) }

    // Virtual Burst Bundles & Legacy Per-Stream Delivery Cadence (migrated to SQLite StreamRule on boot)
    suspend fun unbundleBurst(
        accountId: String,
        mailboxId: String,
        streamKey: String,
        ttlMs: Long = DEFAULT_UNBUNDLE_TTL_MS,
    ) {
        val now = nowMs()
        val effectiveTtlMs = ttlMs.coerceAtLeast(1L)
        val record =
            UnbundledStreamRecord(
                accountId = accountId,
                mailboxId = mailboxId,
                streamKey = streamKey,
                expiresAt = now + effectiveTtlMs,
            )
        update { current ->
            val pruned =
                pruneUnbundledStreams(
                    records = current.unbundledStreams + (record.key to record),
                    nowMs = now,
                    maxEntries = MAX_UNBUNDLED_STREAMS,
                )
            current.copy(unbundledStreams = pruned)
        }
    }

    suspend fun rebundleBurst(
        accountId: String,
        mailboxId: String,
        streamKey: String,
    ) {
        val targetKey = BurstBundleConfig.streamUnbundleKey(accountId, mailboxId, streamKey)
        update { current ->
            if (targetKey !in current.unbundledStreams) {
                current
            } else {
                current.copy(unbundledStreams = current.unbundledStreams - targetKey)
            }
        }
    }

    fun activeUnbundledStreamKeys(): List<String> = settings.value.activeUnbundledStreamKeys(nowMs())

    /**
     * Clears legacy DataStore-backed per-stream cadence overrides after they have been migrated
     * into SQLite `stream_rule`.
     */
    suspend fun clearLegacyStreamCadences() =
        update { current ->
            if (current.streamCadences.isEmpty()) current else current.copy(streamCadences = emptyMap())
        }

    // Security & Privacy
    suspend fun setAppLockEnabled(enabled: Boolean) = update { it.copy(appLockEnabled = enabled) }

    suspend fun setAppLockTimeoutSeconds(seconds: Int) = update { it.copy(appLockTimeoutSeconds = seconds) }

    suspend fun setHideAppInRecents(enabled: Boolean) = update { it.copy(hideAppInRecents = enabled) }

    // Notification Optimization
    suspend fun setNotificationPrivacyHideContent(enabled: Boolean) = update { it.copy(notificationPrivacyHideContent = enabled) }

    suspend fun setNotificationQuietHoursEnabled(enabled: Boolean) = update { it.copy(notificationQuietHoursEnabled = enabled) }

    suspend fun setQuietHoursStartHour(hour: Int) = update { it.copy(quietHoursStartHour = hour.coerceIn(0, 23)) }

    suspend fun setQuietHoursEndHour(hour: Int) = update { it.copy(quietHoursEndHour = hour.coerceIn(0, 23)) }

    suspend fun setNotificationGroupByAccount(enabled: Boolean) = update { it.copy(notificationGroupByAccount = enabled) }

    suspend fun setNotificationShowQuickActions(enabled: Boolean) = update { it.copy(notificationShowQuickActions = enabled) }

    suspend fun setNotificationPrimaryAction(action: NotificationTriageAction) = update { it.copy(notificationPrimaryAction = action) }

    suspend fun setLiveUpdatesEnabled(enabled: Boolean) = update { it.copy(liveUpdatesEnabled = enabled) }

    // Self-Hosted Push Relay
    suspend fun setUnifiedPushEndpoint(endpoint: String) = update { it.copy(unifiedPushEndpoint = endpoint.trim()) }

    suspend fun setUnifiedPushDistributorPackage(packageName: String) = update { it.copy(unifiedPushDistributorPackage = packageName.trim()) }

    suspend fun setPushRelayAccountIds(accountIds: Set<String>) = update { it.copy(pushRelayAccountIds = accountIds) }

    suspend fun updatePushRelayConfig(
        enabled: Boolean,
        url: String,
        mode: PushTransportMode,
        accountIds: Set<String>? = null,
        autoSyncNewAccounts: Boolean? = null,
    ) = update {
        it.copy(
            pushRelayEnabled = enabled,
            pushRelayUrl = url.trim(),
            pushRelayMode = mode,
            pushRelayAccountIds = accountIds ?: it.pushRelayAccountIds,
            pushRelayAutoSyncNewAccounts = autoSyncNewAccounts ?: it.pushRelayAutoSyncNewAccounts,
        )
    }

    // Storage & Cache
    suspend fun setAttachmentCacheLimitMb(limitMb: Int) = update { it.copy(attachmentCacheLimitMb = limitMb.coerceAtLeast(0)) }

    suspend fun setBodyCacheLimitMb(limitMb: Int) = update { it.copy(bodyCacheLimitMb = limitMb.coerceAtLeast(0)) }

    suspend fun setBodyCacheRetentionDays(days: Int) = update { it.copy(bodyCacheRetentionDays = days.coerceAtLeast(0)) }

    suspend fun setBodyPrefetchPolicy(policy: BodyPrefetchPolicy) = update { it.copy(bodyPrefetchPolicy = policy) }

    // Diagnostics
    suspend fun setDebugLoggingEnabled(enabled: Boolean) = update { it.copy(debugLoggingEnabled = enabled) }

    suspend fun resetAll() = update { UserSettings() }

    companion object {
        const val MIN_PREVIEW_LINES: Int = 0
        const val MAX_PREVIEW_LINES: Int = 3
        const val DEFAULT_PREVIEW_LINES: Int = 2
        const val MIN_READING_TEXT_SCALE_PERCENT: Int = 75
        const val MAX_READING_TEXT_SCALE_PERCENT: Int = 200
        const val DEFAULT_READING_TEXT_SCALE_PERCENT: Int = 100
        val READING_TEXT_SCALE_PRESETS: List<Int> = listOf(85, 100, 115, 130, 150, 175, 200)
        const val MAX_RECENT_SEARCH_QUERIES: Int = 12
        const val MAX_UNBUNDLED_STREAMS: Int = 64
        const val DEFAULT_UNBUNDLE_TTL_MS: Long = 24L * 60L * 60L * 1000L

        internal val settingsJson: Json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = false
            }

        fun clampPreviewLines(lines: Int): Int = lines.coerceIn(MIN_PREVIEW_LINES, MAX_PREVIEW_LINES)

        fun clampReadingTextScalePercent(percent: Int): Int = percent.coerceIn(MIN_READING_TEXT_SCALE_PERCENT, MAX_READING_TEXT_SCALE_PERCENT)

        fun readingTextScaleMultiplier(percent: Int): Float = clampReadingTextScalePercent(percent) / 100f

        fun decodeUserSettings(raw: String?): UserSettings {
            if (raw.isNullOrBlank()) return UserSettings()
            val parsed = runCatching { settingsJson.decodeFromString<UserSettings>(raw) }.getOrDefault(UserSettings())
            val clampedPreviewLines = clampPreviewLines(parsed.previewLines)
            val clampedReadingTextScale = clampReadingTextScalePercent(parsed.readingTextScalePercent)
            return if (
                clampedPreviewLines == parsed.previewLines &&
                clampedReadingTextScale == parsed.readingTextScalePercent
            ) {
                parsed
            } else {
                parsed.copy(
                    previewLines = clampedPreviewLines,
                    readingTextScalePercent = clampedReadingTextScale,
                )
            }
        }

        fun normalizeAllowedRemoteImageSender(raw: String): String? {
            val normalized = raw.trim().lowercase(Locale.ROOT)
            return normalized.takeIf { isValidEmailAddress(it) }
        }

        fun pruneUnbundledStreams(
            records: Map<String, UnbundledStreamRecord>,
            nowMs: Long,
            maxEntries: Int = MAX_UNBUNDLED_STREAMS,
        ): Map<String, UnbundledStreamRecord> {
            if (records.isEmpty()) return emptyMap()
            val active = records.values.filter { it.expiresAt > nowMs }
            if (active.isEmpty()) return emptyMap()
            val bounded =
                if (active.size > maxEntries) {
                    active.sortedBy { it.expiresAt }.takeLast(maxEntries)
                } else {
                    active
                }
            return bounded.associateByTo(LinkedHashMap(bounded.size)) { it.key }
        }
    }
}

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "puremail_settings")

class DataStoreSettingsRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clock: () -> Long = System::currentTimeMillis,
) : SettingsRepository {
    constructor(
        context: Context,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        clock: () -> Long = System::currentTimeMillis,
    ) : this(
        dataStore = context.applicationContext.settingsDataStore,
        scope = scope,
        clock = clock,
    )

    private val json = SettingsRepository.settingsJson

    private val _settings = MutableStateFlow(UserSettings())
    override val settings: StateFlow<UserSettings> = _settings.asStateFlow()

    private val _isLoaded = MutableStateFlow(false)
    override val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    override fun nowMs(): Long = clock()

    init {
        dataStore.data
            .map { prefs -> decode(prefs[SETTINGS_JSON_KEY]) }
            .onEach { persisted ->
                _settings.value = persisted
                _isLoaded.value = true
            }.launchIn(scope)
    }

    override suspend fun update(transform: (UserSettings) -> UserSettings) {
        dataStore.edit { prefs ->
            val current = decode(prefs[SETTINGS_JSON_KEY])
            val next = sanitizeSettings(transform(current))
            if (next != current) {
                prefs[SETTINGS_JSON_KEY] = json.encodeToString(next)
            }
        }
    }

    private fun decode(raw: String?): UserSettings = sanitizeSettings(SettingsRepository.decodeUserSettings(raw))

    private fun sanitizeSettings(settings: UserSettings): UserSettings {
        val clampedPreviewLines = SettingsRepository.clampPreviewLines(settings.previewLines)
        val clampedReadingTextScale = SettingsRepository.clampReadingTextScalePercent(settings.readingTextScalePercent)
        val pruned =
            if (settings.unbundledStreams.isEmpty()) {
                settings.unbundledStreams
            } else {
                SettingsRepository.pruneUnbundledStreams(
                    records = settings.unbundledStreams,
                    nowMs = clock(),
                    maxEntries = SettingsRepository.MAX_UNBUNDLED_STREAMS,
                )
            }
        return if (
            clampedPreviewLines == settings.previewLines &&
            clampedReadingTextScale == settings.readingTextScalePercent &&
            pruned == settings.unbundledStreams
        ) {
            settings
        } else {
            settings.copy(
                previewLines = clampedPreviewLines,
                readingTextScalePercent = clampedReadingTextScale,
                unbundledStreams = pruned,
            )
        }
    }

    companion object {
        private val SETTINGS_JSON_KEY = stringPreferencesKey("user_settings_json")
    }
}

class InMemorySettingsRepository(
    initial: UserSettings = UserSettings(),
    private val clock: () -> Long = System::currentTimeMillis,
) : SettingsRepository {
    private val _settings =
        MutableStateFlow(
            initial.copy(
                previewLines = SettingsRepository.clampPreviewLines(initial.previewLines),
                readingTextScalePercent = SettingsRepository.clampReadingTextScalePercent(initial.readingTextScalePercent),
                unbundledStreams =
                    SettingsRepository.pruneUnbundledStreams(
                        records = initial.unbundledStreams,
                        nowMs = clock(),
                        maxEntries = SettingsRepository.MAX_UNBUNDLED_STREAMS,
                    ),
            ),
        )
    override val settings: StateFlow<UserSettings> = _settings.asStateFlow()
    private val _isLoaded = MutableStateFlow(true)
    override val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    override fun nowMs(): Long = clock()

    override suspend fun update(transform: (UserSettings) -> UserSettings) {
        _settings.update { current ->
            val next = transform(current)
            val clampedPreviewLines = SettingsRepository.clampPreviewLines(next.previewLines)
            val clampedReadingTextScale = SettingsRepository.clampReadingTextScalePercent(next.readingTextScalePercent)
            val pruned =
                SettingsRepository.pruneUnbundledStreams(
                    records = next.unbundledStreams,
                    nowMs = clock(),
                    maxEntries = SettingsRepository.MAX_UNBUNDLED_STREAMS,
                )
            if (
                clampedPreviewLines == next.previewLines &&
                clampedReadingTextScale == next.readingTextScalePercent &&
                pruned == next.unbundledStreams
            ) {
                next
            } else {
                next.copy(
                    previewLines = clampedPreviewLines,
                    readingTextScalePercent = clampedReadingTextScale,
                    unbundledStreams = pruned,
                )
            }
        }
    }
}
