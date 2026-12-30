package top.xihale.puremail.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.SingleChoicePickerDialog
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.StationeryMinTouchTarget
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.StationerySheetTitle
import top.xihale.puremail.ui.components.rememberSyncedTextFieldState
import top.xihale.puremail.ui.components.thingsDialogContainerColor
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsPaperShadowElevation
import top.xihale.puremail.ui.components.thingsSheetContainerColor
import top.xihale.puremail.ui.components.thingsSheetItemContainerColor
import top.xihale.puremail.ui.components.thingsTodayYellowColor
import top.xihale.puremail.ui.icons.AttachFile
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class ActivePeopleField {
    FROM,
    TO,
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SearchFiltersBottomSheet(
    initialScope: SearchScope,
    initialAccountId: String?,
    initialFilters: ParsedSearchFilters,
    accounts: List<Account>,
    mailboxes: List<Mailbox>,
    contactSuggestions: List<Address>,
    onContactQueryChange: (String) -> Unit,
    onClearContactSuggestions: () -> Unit,
    onDismiss: () -> Unit,
    onReset: () -> Unit,
    onApply: (
        scope: SearchScope,
        accountId: String?,
        from: String?,
        to: String?,
        hasAttachment: Boolean,
        isUnread: Boolean,
        isStarred: Boolean,
        afterDate: LocalDate?,
        beforeDate: LocalDate?,
    ) -> Unit,
) {
    val today = remember { LocalDate.now() }
    val resolvedInitialAccountId =
        remember(initialScope, initialAccountId, mailboxes) {
            initialAccountId ?: (initialScope as? SearchScope.SingleMailbox)?.let { single ->
                mailboxes.firstOrNull { it.id == single.mailboxId }?.accountId
            }
        }
    val initialAfter = remember(initialFilters.afterDate) { SearchQueryHelper.parseIsoDate(initialFilters.afterDate) }
    val initialBefore = remember(initialFilters.beforeDate) { SearchQueryHelper.parseIsoDate(initialFilters.beforeDate) }
    val initialMatchedPreset =
        remember(initialFilters.afterDate, initialFilters.beforeDate, today) {
            SearchQueryHelper.matchDatePreset(initialFilters.afterDate, initialFilters.beforeDate, today)
        }

    var draftScope by remember { mutableStateOf(initialScope) }
    var draftAccountId by remember { mutableStateOf(resolvedInitialAccountId) }
    var draftFrom by remember { mutableStateOf(initialFilters.from.orEmpty()) }
    var draftTo by remember { mutableStateOf(initialFilters.to.orEmpty()) }
    var draftHasAttachment by remember { mutableStateOf(initialFilters.hasAttachment) }
    var draftIsUnread by remember { mutableStateOf(initialFilters.isUnread) }
    var draftIsStarred by remember { mutableStateOf(initialFilters.isStarred) }
    var draftDatePreset by remember { mutableStateOf(initialMatchedPreset) }
    var draftAfterDate by remember { mutableStateOf(initialAfter) }
    var draftBeforeDate by remember { mutableStateOf(initialBefore) }

    var activePeopleField by remember { mutableStateOf<ActivePeopleField?>(null) }
    var showAccountPicker by remember { mutableStateOf(false) }
    var showFolderPicker by remember { mutableStateOf(false) }
    var showDateRangePicker by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { onClearContactSuggestions() }
    }

    val draftActiveCount =
        remember(
            draftScope,
            draftAccountId,
            draftFrom,
            draftTo,
            draftHasAttachment,
            draftIsUnread,
            draftIsStarred,
            draftDatePreset,
            draftAfterDate,
            draftBeforeDate,
        ) {
            var count = 0
            if (draftScope != SearchScope.AllMail || draftAccountId != null) count += 1
            if (draftFrom.isNotBlank()) count += 1
            if (draftTo.isNotBlank()) count += 1
            if (draftDatePreset != null || draftAfterDate != null || draftBeforeDate != null) count += 1
            if (draftHasAttachment) count += 1
            if (draftIsUnread) count += 1
            if (draftIsStarred && draftScope != SearchScope.UnifiedStarred) count += 1
            count
        }

    val locale = LocalLocale.current.platformLocale
    val selectedAccount = remember(draftAccountId, accounts) { accounts.firstOrNull { it.id == draftAccountId } }
    val accountDisplayLabel =
        if (selectedAccount != null) {
            formatAccountSelectorLabel(selectedAccount)
        } else {
            stringResource(R.string.search_filters_all_accounts)
        }
    val folderDisplayLabel = resolveScopeDisplayLabel(draftScope, mailboxes)
    val isCustomDateSelected = draftDatePreset == null && (draftAfterDate != null || draftBeforeDate != null)
    val customDateSummary =
        if (isCustomDateSelected) {
            formatSearchDateFilterLabel(
                afterDate = draftAfterDate,
                beforeDate = draftBeforeDate,
                locale = locale,
            )
        } else {
            null
        }

    val chipColors =
        FilterChipDefaults.filterChipColors(
            containerColor = thingsSheetNestedWellColor(),
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
            iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.primary,
            selectedLeadingIconColor = MaterialTheme.colorScheme.primary,
        )

    if (showAccountPicker) {
        val accountOptions: List<Account?> = remember(accounts) { listOf(null) + accounts }
        SingleChoicePickerDialog(
            title = stringResource(R.string.search_filters_account_label),
            options = accountOptions,
            selected = selectedAccount,
            optionLabel = { account ->
                account?.displayName?.takeIf { it.isNotBlank() }
                    ?: account?.email
                    ?: stringResource(R.string.search_filters_all_accounts)
            },
            optionSubtitle = { account ->
                account?.takeIf { it.displayName.isNotBlank() }?.email
            },
            onSelect = { account ->
                draftAccountId = account?.id
                if (account != null && draftScope is SearchScope.SingleMailbox) {
                    val mailbox = mailboxes.firstOrNull { it.id == (draftScope as SearchScope.SingleMailbox).mailboxId }
                    if (mailbox?.accountId != account.id) {
                        draftScope = SearchScope.AllMail
                    }
                }
                showAccountPicker = false
            },
            onDismiss = { showAccountPicker = false },
        )
    }

    if (showFolderPicker) {
        val selectableMailboxes =
            remember(mailboxes, draftAccountId) {
                mailboxes.filter { mb ->
                    mb.selectable && (draftAccountId == null || mb.accountId == draftAccountId)
                }
            }
        val accountEmailById = remember(accounts) { accounts.associate { it.id to it.email } }
        val folderOptions: List<Mailbox?> = remember(selectableMailboxes) { listOf(null) + selectableMailboxes }
        val selectedMailbox =
            remember(draftScope, selectableMailboxes) {
                (draftScope as? SearchScope.SingleMailbox)?.let { single ->
                    selectableMailboxes.firstOrNull { it.id == single.mailboxId }
                }
            }
        SingleChoicePickerDialog(
            title = stringResource(R.string.search_filters_folder_label),
            options = folderOptions,
            selected = selectedMailbox,
            optionLabel = { mailbox ->
                mailbox?.name ?: stringResource(R.string.search_filters_all_folders)
            },
            optionSubtitle = { mailbox ->
                if (mailbox != null && draftAccountId == null && accounts.size > 1) {
                    accountEmailById[mailbox.accountId]
                } else {
                    null
                }
            },
            onSelect = { mailbox ->
                if (mailbox == null) {
                    draftScope = SearchScope.AllMail
                } else {
                    draftScope = SearchScope.SingleMailbox(mailbox.id)
                    draftAccountId = mailbox.accountId
                }
                showFolderPicker = false
            },
            onDismiss = { showFolderPicker = false },
        )
    }

    if (showDateRangePicker) {
        SearchDateRangePickerDialog(
            initialStartDate = draftAfterDate,
            initialEndDate = draftBeforeDate,
            onDismiss = { showDateRangePicker = false },
            onConfirm = { start, end ->
                draftDatePreset = null
                draftAfterDate = start
                draftBeforeDate = end
                showDateRangePicker = false
            },
        )
    }

    StationeryModalBottomSheet(
        onDismiss = onDismiss,
        animateOnDismissRequest = false,
    ) { _ ->
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding(),
        ) {
            StationerySheetTitle(
                title = stringResource(R.string.search_filters_title),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.sm),
                trailing =
                    if (draftActiveCount > 0) {
                        {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                Text(
                                    text =
                                        pluralStringResource(
                                            R.plurals.search_filters_active_count,
                                            draftActiveCount,
                                            draftActiveCount,
                                        ),
                                    style =
                                        MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                    } else {
                        null
                    },
            )

            Column(
                modifier =
                    Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            ) {
                // 1. Scope section
                FilterSectionCard(title = stringResource(R.string.search_filters_section_scope)) {
                    ScopeSelectorRow(
                        label = stringResource(R.string.search_filters_account_label),
                        value = accountDisplayLabel,
                        onClick = { showAccountPicker = true },
                        modifier = Modifier.testTag("search_filter_account_row"),
                    )
                    ScopeSelectorRow(
                        label = stringResource(R.string.search_filters_folder_label),
                        value = folderDisplayLabel,
                        onClick = { showFolderPicker = true },
                        modifier = Modifier.testTag("search_filter_folder_row"),
                    )
                }

                // 2. People section
                FilterSectionCard(title = stringResource(R.string.search_filters_section_people)) {
                    PeopleInputRow(
                        label = stringResource(R.string.search_filters_from_label),
                        value = draftFrom,
                        placeholder = stringResource(R.string.search_filters_people_placeholder),
                        clearContentDescription = stringResource(R.string.search_filters_clear_from_cd),
                        onValueChange = { next ->
                            draftFrom = next
                            activePeopleField = ActivePeopleField.FROM
                            onContactQueryChange(next)
                        },
                        onClear = {
                            draftFrom = ""
                            onClearContactSuggestions()
                        },
                        onFocusChanged = { focused ->
                            if (focused) {
                                activePeopleField = ActivePeopleField.FROM
                                if (draftFrom.isNotBlank()) {
                                    onContactQueryChange(draftFrom)
                                } else {
                                    onClearContactSuggestions()
                                }
                            }
                        },
                        inputTestTag = "search_filter_from_input",
                    )
                    PeopleInputRow(
                        label = stringResource(R.string.search_filters_to_label),
                        value = draftTo,
                        placeholder = stringResource(R.string.search_filters_people_placeholder),
                        clearContentDescription = stringResource(R.string.search_filters_clear_to_cd),
                        onValueChange = { next ->
                            draftTo = next
                            activePeopleField = ActivePeopleField.TO
                            onContactQueryChange(next)
                        },
                        onClear = {
                            draftTo = ""
                            onClearContactSuggestions()
                        },
                        onFocusChanged = { focused ->
                            if (focused) {
                                activePeopleField = ActivePeopleField.TO
                                if (draftTo.isNotBlank()) {
                                    onContactQueryChange(draftTo)
                                } else {
                                    onClearContactSuggestions()
                                }
                            }
                        },
                        inputTestTag = "search_filter_to_input",
                    )

                    if (activePeopleField != null && contactSuggestions.isNotEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                        ) {
                            contactSuggestions.take(4).forEach { suggestion ->
                                ContactSuggestionRow(
                                    address = suggestion,
                                    onClick = {
                                        when (activePeopleField) {
                                            ActivePeopleField.FROM -> {
                                                draftFrom = suggestion.email
                                            }

                                            ActivePeopleField.TO -> {
                                                draftTo = suggestion.email
                                            }

                                            null -> {}
                                        }
                                        activePeopleField = null
                                        onClearContactSuggestions()
                                    },
                                )
                            }
                        }
                    }
                }

                // 3. Date section
                FilterSectionCard(title = stringResource(R.string.search_filters_section_date)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val anyTimeSelected = draftDatePreset == null && draftAfterDate == null && draftBeforeDate == null
                        FilterChip(
                            selected = anyTimeSelected,
                            onClick = {
                                draftDatePreset = null
                                draftAfterDate = null
                                draftBeforeDate = null
                            },
                            label = { Text(stringResource(R.string.search_date_any)) },
                            shape = CircleShape,
                            border = null,
                            colors = chipColors,
                        )
                        val presets =
                            listOf(
                                SearchDatePreset.LAST_7_DAYS to R.string.search_date_last_7_days,
                                SearchDatePreset.LAST_30_DAYS to R.string.search_date_last_30_days,
                                SearchDatePreset.LAST_6_MONTHS to R.string.search_date_last_6_months,
                                SearchDatePreset.OLDER_THAN_30_DAYS to R.string.search_date_older_than_30_days,
                            )
                        presets.forEach { (preset, labelRes) ->
                            FilterChip(
                                selected = draftDatePreset == preset,
                                onClick = {
                                    draftDatePreset = preset
                                    when (preset) {
                                        SearchDatePreset.LAST_7_DAYS -> {
                                            draftAfterDate = today.minusDays(7)
                                            draftBeforeDate = null
                                        }

                                        SearchDatePreset.LAST_30_DAYS -> {
                                            draftAfterDate = today.minusDays(30)
                                            draftBeforeDate = null
                                        }

                                        SearchDatePreset.LAST_6_MONTHS -> {
                                            draftAfterDate = today.minusMonths(6)
                                            draftBeforeDate = null
                                        }

                                        SearchDatePreset.OLDER_THAN_30_DAYS -> {
                                            draftAfterDate = null
                                            draftBeforeDate = today.minusDays(30)
                                        }
                                    }
                                },
                                label = { Text(stringResource(labelRes)) },
                                shape = CircleShape,
                                border = null,
                                colors = chipColors,
                            )
                        }
                        val customLabel =
                            if (customDateSummary != null) {
                                stringResource(R.string.search_filters_date_custom_value, customDateSummary)
                            } else {
                                stringResource(R.string.search_filters_date_custom)
                            }
                        FilterChip(
                            selected = isCustomDateSelected,
                            onClick = { showDateRangePicker = true },
                            label = {
                                Text(
                                    text = customLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            shape = CircleShape,
                            border = null,
                            colors = chipColors,
                            modifier = Modifier.testTag("search_filter_date_custom"),
                        )
                    }
                }

                // 4. Flags section
                FilterSectionCard(title = stringResource(R.string.search_filters_section_flags)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        FilterChip(
                            selected = draftHasAttachment,
                            onClick = { draftHasAttachment = !draftHasAttachment },
                            label = { Text(stringResource(R.string.search_has_attachment)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.AttachFile,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            shape = CircleShape,
                            border = null,
                            colors = chipColors,
                            modifier = Modifier.testTag("search_filter_flag_attachment"),
                        )
                        FilterChip(
                            selected = draftIsUnread,
                            onClick = { draftIsUnread = !draftIsUnread },
                            label = { Text(stringResource(R.string.search_filter_unread)) },
                            leadingIcon = {
                                Box(
                                    modifier =
                                        Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (draftIsUnread) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                                },
                                            ),
                                )
                            },
                            shape = CircleShape,
                            border = null,
                            colors = chipColors,
                            modifier = Modifier.testTag("search_filter_flag_unread"),
                        )
                        FilterChip(
                            selected = draftIsStarred,
                            onClick = { draftIsStarred = !draftIsStarred },
                            label = { Text(stringResource(R.string.search_filters_flag_starred)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Star,
                                    contentDescription = null,
                                    tint =
                                        if (draftIsStarred) {
                                            thingsTodayYellowColor()
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            shape = CircleShape,
                            border = null,
                            colors = chipColors,
                            modifier = Modifier.testTag("search_filter_flag_starred"),
                        )
                    }
                }
            }

            // Sticky footer bar
            Surface(
                color = thingsSheetContainerColor(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(
                                horizontal = OpenMailboxSpacing.lg,
                                vertical = OpenMailboxSpacing.md,
                            ),
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(
                        onClick = {
                            draftScope = SearchScope.AllMail
                            draftAccountId = null
                            draftFrom = ""
                            draftTo = ""
                            draftHasAttachment = false
                            draftIsUnread = false
                            draftIsStarred = false
                            draftDatePreset = null
                            draftAfterDate = null
                            draftBeforeDate = null
                            activePeopleField = null
                            onClearContactSuggestions()
                            onReset()
                        },
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                        modifier =
                            Modifier
                                .defaultMinSize(minHeight = StationeryMinTouchTarget)
                                .testTag("search_filters_reset_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.search_filters_reset),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    Button(
                        onClick = {
                            val resolvedAfter =
                                when (draftDatePreset) {
                                    SearchDatePreset.LAST_7_DAYS -> today.minusDays(7)
                                    SearchDatePreset.LAST_30_DAYS -> today.minusDays(30)
                                    SearchDatePreset.LAST_6_MONTHS -> today.minusMonths(6)
                                    SearchDatePreset.OLDER_THAN_30_DAYS -> null
                                    null -> draftAfterDate
                                }
                            val resolvedBefore =
                                when (draftDatePreset) {
                                    SearchDatePreset.OLDER_THAN_30_DAYS -> today.minusDays(30)

                                    SearchDatePreset.LAST_7_DAYS,
                                    SearchDatePreset.LAST_30_DAYS,
                                    SearchDatePreset.LAST_6_MONTHS,
                                    -> null

                                    null -> draftBeforeDate
                                }
                            onApply(
                                draftScope,
                                draftAccountId,
                                draftFrom.trim().takeIf { it.isNotEmpty() },
                                draftTo.trim().takeIf { it.isNotEmpty() },
                                draftHasAttachment,
                                draftIsUnread,
                                draftIsStarred,
                                resolvedAfter,
                                resolvedBefore,
                            )
                        },
                        shape = CircleShape,
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                        modifier =
                            Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = StationeryMinTouchTarget)
                                .testTag("search_filters_apply_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.search_filters_apply),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterSectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = StationeryInputShape,
        color = thingsSheetItemContainerColor(),
        border = thingsPaperBorder(),
        shadowElevation = thingsPaperShadowElevation(),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(OpenMailboxSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            content()
        }
    }
}

@Composable
private fun ScopeSelectorRow(
    label: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = StationeryMinTouchTarget)
                .clip(StationeryInputShape)
                .clickable(onClick = onClick)
                .padding(vertical = OpenMailboxSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.xs),
            modifier = Modifier.weight(1f, fill = false),
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun PeopleInputRow(
    label: String,
    value: String,
    placeholder: String,
    clearContentDescription: String,
    onValueChange: (String) -> Unit,
    onClear: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    inputTestTag: String,
) {
    Surface(
        shape = StationeryInputShape,
        color = thingsSheetNestedWellColor(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = StationeryMinTouchTarget)
                    .padding(start = OpenMailboxSpacing.md, end = OpenMailboxSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(44.dp),
            )
            Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val fieldState = rememberSyncedTextFieldState(value, onValueChange)
                BasicTextField(
                    state = fieldState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle =
                        MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Email,
                            imeAction = ImeAction.Done,
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onFocusChanged(it.isFocused) }
                            .semantics { contentDescription = label }
                            .testTag(inputTestTag),
                )
            }
            if (value.isNotEmpty()) {
                IconButton(onClick = onClear) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = clearContentDescription,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ContactSuggestionRow(
    address: Address,
    onClick: () -> Unit,
) {
    val displayName = address.name?.trim().orEmpty()
    val initials =
        remember(displayName, address.email) {
            val source = displayName.ifEmpty { address.email }
            source
                .split(' ', '.', '_', '-')
                .filter { it.isNotBlank() }
                .take(2)
                .joinToString("") { it.first().uppercaseChar().toString() }
                .ifEmpty { "?" }
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = StationeryMinTouchTarget)
                .clip(StationeryInputShape)
                .clickable(onClick = onClick)
                .padding(horizontal = OpenMailboxSpacing.sm, vertical = OpenMailboxSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
    ) {
        Box(
            modifier =
                Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initials,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                maxLines = 1,
            )
        }
        if (displayName.isNotEmpty()) {
            Text(
                text = "$displayName · ${address.email}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        } else {
            Text(
                text = address.email,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchDateRangePickerDialog(
    initialStartDate: LocalDate?,
    initialEndDate: LocalDate?,
    onDismiss: () -> Unit,
    onConfirm: (startDate: LocalDate?, endDate: LocalDate?) -> Unit,
) {
    val pickerState =
        rememberDateRangePickerState(
            initialSelectedStartDateMillis = initialStartDate?.toUtcMidnightMillis(),
            initialSelectedEndDateMillis = initialEndDate?.toUtcMidnightMillis(),
        )
    val datePickerColors =
        DatePickerDefaults.colors(
            containerColor = thingsDialogContainerColor(),
        )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        colors = datePickerColors,
        confirmButton = {
            Button(
                enabled = pickerState.selectedStartDateMillis != null || pickerState.selectedEndDateMillis != null,
                onClick = {
                    val start = pickerState.selectedStartDateMillis?.toUtcLocalDate()
                    val end = pickerState.selectedEndDateMillis?.toUtcLocalDate()
                    onConfirm(start, end)
                },
                shape = CircleShape,
                modifier = Modifier.defaultMinSize(minHeight = StationeryMinTouchTarget),
            ) {
                Text(stringResource(R.string.search_filters_apply))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                shape = CircleShape,
                modifier = Modifier.defaultMinSize(minHeight = StationeryMinTouchTarget),
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    ) {
        DateRangePicker(
            state = pickerState,
            colors = datePickerColors,
            title = {
                Text(
                    text = stringResource(R.string.search_filters_date_picker_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp),
                )
            },
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
private fun thingsSheetNestedWellColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() >= 0.5f) {
        MaterialTheme.colorScheme.surfaceContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }

internal fun formatAccountSelectorLabel(account: Account): String =
    if (account.displayName.isNotBlank() && !account.displayName.equals(account.email, ignoreCase = true)) {
        "${account.displayName} (${account.email})"
    } else {
        account.email
    }

@Composable
internal fun resolveScopeDisplayLabel(
    scope: SearchScope,
    mailboxes: List<Mailbox>,
): String =
    when (scope) {
        SearchScope.AllMail -> {
            stringResource(R.string.search_filters_all_folders)
        }

        is SearchScope.SingleMailbox -> {
            mailboxes.firstOrNull { it.id == scope.mailboxId }?.name
                ?: stringResource(R.string.search_filters_all_folders)
        }

        is SearchScope.UnifiedRole -> {
            stringResource(
                when (scope.role) {
                    MailboxRole.INBOX -> R.string.mailbox_role_inbox
                    MailboxRole.DRAFTS -> R.string.mailbox_role_drafts
                    MailboxRole.SENT -> R.string.mailbox_role_sent
                    MailboxRole.ARCHIVE -> R.string.mailbox_role_archive
                    MailboxRole.TRASH -> R.string.mailbox_role_trash
                    MailboxRole.JUNK -> R.string.mailbox_role_junk
                    MailboxRole.FLAGGED -> R.string.mailbox_role_flagged
                    MailboxRole.ALL -> R.string.mailbox_role_all
                },
            )
        }

        SearchScope.UnifiedStarred -> {
            stringResource(R.string.mailbox_role_flagged)
        }
    }

@Composable
internal fun formatSearchDateFilterLabel(
    afterDate: LocalDate?,
    beforeDate: LocalDate?,
    locale: Locale,
): String {
    val currentYear = remember { LocalDate.now().year }
    val shortFormatter = remember(locale) { DateTimeFormatter.ofPattern("MMM d", locale) }
    val yearFormatter = remember(locale) { DateTimeFormatter.ofPattern("MMM d, yyyy", locale) }

    fun formatDate(date: LocalDate): String = if (date.year == currentYear) date.format(shortFormatter) else date.format(yearFormatter)

    return when {
        afterDate != null && beforeDate != null -> {
            stringResource(
                R.string.search_filters_date_range_value,
                formatDate(afterDate),
                formatDate(beforeDate),
            )
        }

        afterDate != null -> {
            stringResource(R.string.search_filter_date_after, formatDate(afterDate))
        }

        beforeDate != null -> {
            stringResource(R.string.search_filter_date_before, formatDate(beforeDate))
        }

        else -> {
            stringResource(R.string.search_filter_date)
        }
    }
}

private fun LocalDate.toUtcMidnightMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun Long.toUtcLocalDate(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()
