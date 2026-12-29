package top.xihale.puremail.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.InboxRule
import top.xihale.puremail.core.InboxRuleAction
import top.xihale.puremail.core.InboxRuleCondition
import top.xihale.puremail.core.InboxRuleInput
import top.xihale.puremail.core.InboxRuleMatchMode
import top.xihale.puremail.core.InboxRuleRunResult
import top.xihale.puremail.core.InboxRuleUndoEntry
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.util.runSuspendCatching

enum class InboxRuleConditionType {
    FROM_CONTAINS,
    FROM_EQUALS,
    TO_OR_CC_CONTAINS,
    SUBJECT_CONTAINS,
    HAS_ATTACHMENT,
}

data class InboxRuleConditionDraft(
    val id: Int,
    val type: InboxRuleConditionType,
    val value: String = "",
) {
    fun toModelOrNull(): InboxRuleCondition? =
        when (type) {
            InboxRuleConditionType.FROM_CONTAINS -> {
                value.trim().takeIf { it.isNotEmpty() }?.let { InboxRuleCondition.FromContains(it) }
            }

            InboxRuleConditionType.FROM_EQUALS -> {
                value.trim().takeIf { it.isNotEmpty() }?.let { InboxRuleCondition.FromEquals(it) }
            }

            InboxRuleConditionType.TO_OR_CC_CONTAINS -> {
                value.trim().takeIf { it.isNotEmpty() }?.let { InboxRuleCondition.ToOrCcContains(it) }
            }

            InboxRuleConditionType.SUBJECT_CONTAINS -> {
                value.trim().takeIf { it.isNotEmpty() }?.let { InboxRuleCondition.SubjectContains(it) }
            }

            InboxRuleConditionType.HAS_ATTACHMENT -> {
                InboxRuleCondition.HasAttachment
            }
        }
}

enum class InboxRuleValidationError {
    EMPTY_NAME,
    NO_VALID_CONDITIONS,
    NO_ACTIONS,
    MISSING_MOVE_FOLDER,
    MOVE_REQUIRES_ACCOUNT,
}

data class InboxRuleDraft(
    val name: String = "",
    val accountId: String? = null,
    val enabled: Boolean = true,
    val matchMode: InboxRuleMatchMode = InboxRuleMatchMode.ALL,
    val stopProcessing: Boolean = false,
    val conditions: List<InboxRuleConditionDraft> =
        listOf(InboxRuleConditionDraft(id = 1, type = InboxRuleConditionType.FROM_CONTAINS, value = "")),
    val moveToFolderEnabled: Boolean = false,
    val moveToFolderId: String? = null,
    val archiveEnabled: Boolean = false,
    val markAsReadEnabled: Boolean = false,
    val starEnabled: Boolean = false,
    val deleteToTrashEnabled: Boolean = false,
    val runOnExistingWhenSaved: Boolean = false,
) {
    fun toActions(): List<InboxRuleAction> =
        buildList {
            if (moveToFolderEnabled && !moveToFolderId.isNullOrBlank()) {
                add(InboxRuleAction.MoveToFolder(moveToFolderId))
            }
            if (archiveEnabled) add(InboxRuleAction.Archive)
            if (markAsReadEnabled) add(InboxRuleAction.MarkAsRead)
            if (starEnabled) add(InboxRuleAction.Star)
            if (deleteToTrashEnabled) add(InboxRuleAction.DeleteToTrash)
        }

    fun withAccountId(newAccountId: String?): InboxRuleDraft {
        val normalizedCurrent = accountId?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedNew = newAccountId?.trim()?.takeIf { it.isNotEmpty() }
        return if (normalizedCurrent != normalizedNew) {
            copy(
                accountId = normalizedNew,
                moveToFolderId = null,
            )
        } else {
            copy(accountId = normalizedNew)
        }
    }

    fun resolveAccountForSave(accounts: List<Account>): InboxRuleDraft {
        val normalizedAccountId = accountId?.trim()?.takeIf { it.isNotEmpty() }
        return if (moveToFolderEnabled && normalizedAccountId == null && accounts.size == 1) {
            copy(accountId = accounts.single().id)
        } else {
            this
        }
    }

    fun validate(
        mailboxesById: Map<String, Mailbox>? = null,
        accountCount: Int = 1,
        singleAccountId: String? = null,
    ): InboxRuleValidationError? {
        if (name.trim().isEmpty()) return InboxRuleValidationError.EMPTY_NAME
        val validConditions = conditions.mapNotNull { it.toModelOrNull() }
        if (validConditions.isEmpty() || validConditions.size != conditions.size) {
            return InboxRuleValidationError.NO_VALID_CONDITIONS
        }
        if (moveToFolderEnabled) {
            val scopedAccountId =
                accountId?.trim()?.takeIf { it.isNotEmpty() }
                    ?: if (accountCount <= 1) singleAccountId?.trim()?.takeIf { it.isNotEmpty() } else null
            if (scopedAccountId == null && accountCount > 1) {
                return InboxRuleValidationError.MOVE_REQUIRES_ACCOUNT
            }
            val folderId = moveToFolderId?.trim().orEmpty()
            if (folderId.isEmpty()) {
                return InboxRuleValidationError.MISSING_MOVE_FOLDER
            }
            if (mailboxesById != null) {
                val mailbox = mailboxesById[folderId]
                if (mailbox == null || !mailbox.isValidMoveTargetFor(scopedAccountId)) {
                    return InboxRuleValidationError.MISSING_MOVE_FOLDER
                }
            }
        }
        if (toActions().isEmpty()) return InboxRuleValidationError.NO_ACTIONS
        return null
    }

    fun toInput(): InboxRuleInput =
        InboxRuleInput(
            name = name.trim(),
            accountId = accountId?.trim()?.takeIf { it.isNotEmpty() },
            enabled = enabled,
            matchMode = matchMode,
            stopProcessing = stopProcessing,
            conditions = conditions.mapNotNull { it.toModelOrNull() },
            actions = toActions(),
        )

    companion object {
        private val SUBJECT_PREFIX_REGEX = Regex("^(?:(?:re|fwd|fw)\\s*:\\s*)+", RegexOption.IGNORE_CASE)

        fun fromRule(rule: InboxRule): InboxRuleDraft {
            val moveAction = rule.actions.filterIsInstance<InboxRuleAction.MoveToFolder>().firstOrNull()
            return InboxRuleDraft(
                name = rule.name,
                accountId = rule.accountId,
                enabled = rule.enabled,
                matchMode = rule.matchMode,
                stopProcessing = rule.stopProcessing,
                conditions =
                    rule.conditions
                        .mapIndexed { index, condition ->
                            when (condition) {
                                is InboxRuleCondition.FromContains -> {
                                    InboxRuleConditionDraft(index + 1, InboxRuleConditionType.FROM_CONTAINS, condition.value)
                                }

                                is InboxRuleCondition.FromEquals -> {
                                    InboxRuleConditionDraft(index + 1, InboxRuleConditionType.FROM_EQUALS, condition.value)
                                }

                                is InboxRuleCondition.ToOrCcContains -> {
                                    InboxRuleConditionDraft(index + 1, InboxRuleConditionType.TO_OR_CC_CONTAINS, condition.value)
                                }

                                is InboxRuleCondition.SubjectContains -> {
                                    InboxRuleConditionDraft(index + 1, InboxRuleConditionType.SUBJECT_CONTAINS, condition.value)
                                }

                                InboxRuleCondition.HasAttachment -> {
                                    InboxRuleConditionDraft(index + 1, InboxRuleConditionType.HAS_ATTACHMENT)
                                }
                            }
                        }.ifEmpty {
                            listOf(InboxRuleConditionDraft(1, InboxRuleConditionType.FROM_CONTAINS, ""))
                        },
                moveToFolderEnabled = moveAction != null,
                moveToFolderId = moveAction?.mailboxId,
                archiveEnabled = rule.actions.any { it is InboxRuleAction.Archive },
                markAsReadEnabled = rule.actions.any { it is InboxRuleAction.MarkAsRead },
                starEnabled = rule.actions.any { it is InboxRuleAction.Star },
                deleteToTrashEnabled = rule.actions.any { it is InboxRuleAction.DeleteToTrash },
            )
        }

        fun fromMessagePrefill(
            accountId: String?,
            senderEmail: String?,
            subject: String?,
            hasAttachment: Boolean = false,
        ): InboxRuleDraft {
            val cleanSender = senderEmail?.trim().orEmpty()
            val cleanSubject =
                subject
                    ?.trim()
                    ?.replace(SUBJECT_PREFIX_REGEX, "")
                    ?.trim()
                    .orEmpty()
            var nextId = 1
            val conditions =
                buildList {
                    if (cleanSender.isNotEmpty()) {
                        add(
                            InboxRuleConditionDraft(
                                id = nextId++,
                                type = InboxRuleConditionType.FROM_EQUALS,
                                value = cleanSender,
                            ),
                        )
                    }
                    if (cleanSubject.isNotEmpty()) {
                        add(
                            InboxRuleConditionDraft(
                                id = nextId++,
                                type = InboxRuleConditionType.SUBJECT_CONTAINS,
                                value = cleanSubject,
                            ),
                        )
                    }
                    if (hasAttachment && isEmpty()) {
                        add(
                            InboxRuleConditionDraft(
                                id = nextId++,
                                type = InboxRuleConditionType.HAS_ATTACHMENT,
                            ),
                        )
                    }
                    if (isEmpty()) {
                        add(
                            InboxRuleConditionDraft(
                                id = nextId,
                                type = InboxRuleConditionType.FROM_CONTAINS,
                                value = "",
                            ),
                        )
                    }
                }
            val suggestedName =
                when {
                    cleanSender.isNotEmpty() -> cleanSender
                    cleanSubject.isNotEmpty() -> cleanSubject.take(40)
                    else -> ""
                }
            return InboxRuleDraft(
                name = suggestedName,
                accountId = accountId?.trim()?.takeIf { it.isNotEmpty() },
                enabled = true,
                matchMode = InboxRuleMatchMode.ALL,
                stopProcessing = false,
                conditions = conditions,
            )
        }
    }
}

fun Mailbox.isValidMoveTargetFor(accountId: String?): Boolean =
    selectable &&
        role != MailboxRole.INBOX &&
        (accountId == null || this.accountId == accountId)

fun InboxRule.missingTargetFolderId(
    mailboxesById: Map<String, Mailbox>,
    accountCount: Int = 1,
): String? {
    val scopedAccountId = accountId?.trim()?.takeIf { it.isNotEmpty() }
    return actions
        .filterIsInstance<InboxRuleAction.MoveToFolder>()
        .firstOrNull { action ->
            if (scopedAccountId == null && accountCount > 1) {
                true
            } else {
                val mailbox = mailboxesById[action.mailboxId]
                mailbox == null || !mailbox.isValidMoveTargetFor(scopedAccountId)
            }
        }?.mailboxId
}

fun InboxRule.hasMissingTargetFolder(
    mailboxesById: Map<String, Mailbox>,
    accountCount: Int = 1,
): Boolean = missingTargetFolderId(mailboxesById, accountCount) != null

data class InboxRulesUiState(
    val rules: List<InboxRule> = emptyList(),
    val accounts: List<Account> = emptyList(),
    val mailboxes: List<Mailbox> = emptyList(),
    val isRunning: Boolean = false,
    val isSaving: Boolean = false,
) {
    val mailboxesById: Map<String, Mailbox>
        get() = mailboxes.associateBy { it.id }

    val hasEnabledRules: Boolean
        get() = rules.any { it.enabled }
}

class InboxRulesViewModel(
    private val mailRepository: MailRepository,
) : ViewModel() {
    private val isRunning = MutableStateFlow(false)
    private val isSaving = MutableStateFlow(false)

    val uiState: StateFlow<InboxRulesUiState> =
        combine(
            mailRepository.inboxRules,
            mailRepository.accounts,
            mailRepository.mailboxes,
            isRunning,
            isSaving,
        ) { rules, accounts, mailboxes, running, saving ->
            InboxRulesUiState(
                rules = rules,
                accounts = accounts,
                mailboxes = mailboxes,
                isRunning = running,
                isSaving = saving,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue =
                InboxRulesUiState(
                    rules = mailRepository.inboxRules.value,
                    accounts = mailRepository.accounts.value,
                    mailboxes = mailRepository.mailboxes.value,
                ),
        )

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            runSuspendCatching { mailRepository.refreshInboxRules() }
        }
    }

    fun toggleRule(
        ruleId: String,
        enabled: Boolean,
    ) {
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.setInboxRuleEnabled(ruleId, enabled)
            }
        }
    }

    fun moveRule(
        fromIndex: Int,
        toIndex: Int,
    ) {
        val current = uiState.value.rules
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) {
            return
        }
        val mutable = current.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        reorderRules(mutable.map { it.id })
    }

    fun reorderRules(orderedIds: List<String>) {
        viewModelScope.launch {
            runSuspendCatching {
                mailRepository.reorderInboxRules(orderedIds)
            }
        }
    }

    suspend fun saveRule(
        existingRuleId: String?,
        draft: InboxRuleDraft,
    ): Result<Pair<InboxRule, InboxRuleRunResult?>> {
        val currentState = uiState.value
        val resolvedDraft = draft.resolveAccountForSave(currentState.accounts)
        val validationError =
            resolvedDraft.validate(
                mailboxesById = currentState.mailboxesById,
                accountCount = currentState.accounts.size,
                singleAccountId = currentState.accounts.singleOrNull()?.id,
            )
        if (validationError != null) {
            return Result.failure(IllegalArgumentException(validationError.name))
        }
        isSaving.value = true
        return try {
            runSuspendCatching {
                val input = resolvedDraft.toInput()
                val saved =
                    if (existingRuleId == null) {
                        mailRepository.createInboxRule(input)
                    } else {
                        mailRepository.updateInboxRule(existingRuleId, input)
                    }
                val runResult =
                    if (existingRuleId == null && draft.runOnExistingWhenSaved) {
                        mailRepository.runInboxRule(saved.id)
                    } else {
                        null
                    }
                saved to runResult
            }
        } finally {
            isSaving.value = false
        }
    }

    suspend fun deleteRule(ruleId: String): Result<Boolean> =
        runSuspendCatching {
            mailRepository.deleteInboxRule(ruleId)
        }

    suspend fun runRule(ruleId: String): Result<InboxRuleRunResult> {
        isRunning.value = true
        return try {
            runSuspendCatching { mailRepository.runInboxRule(ruleId) }
        } finally {
            isRunning.value = false
        }
    }

    suspend fun runAllRules(): Result<InboxRuleRunResult> {
        isRunning.value = true
        return try {
            runSuspendCatching { mailRepository.runAllInboxRules() }
        } finally {
            isRunning.value = false
        }
    }

    suspend fun undoRuleRun(entries: List<InboxRuleUndoEntry>): Result<Int> =
        runSuspendCatching {
            mailRepository.undoInboxRuleRun(entries)
        }

    companion object {
        fun factory(mailRepository: MailRepository): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    InboxRulesViewModel(mailRepository)
                }
            }
    }
}
