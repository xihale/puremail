package top.xihale.puremail.feature.filters

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.data.FilterCriteria
import top.xihale.puremail.data.InboxSortOrder
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.accountColorFromArgb
import top.xihale.puremail.ui.components.StationeryMinTouchTarget
import top.xihale.puremail.ui.components.StationeryModalBottomSheet
import top.xihale.puremail.ui.components.StationerySheetTitle
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.components.thingsSheetItemContainerColor
import top.xihale.puremail.ui.icons.AttachFile
import top.xihale.puremail.ui.icons.MarkEmailUnread
import top.xihale.puremail.ui.icons.PersonOutline
import top.xihale.puremail.ui.icons.PushPin
import top.xihale.puremail.ui.icons.StarOutline
import java.util.concurrent.TimeUnit

internal enum class DateRangePreset(
    @StringRes val labelRes: Int,
    val days: Long?,
) {
    ANY(R.string.filter_date_any, null),
    TODAY(R.string.filter_date_today, 1L),
    WEEK(R.string.filter_date_week, 7L),
    MONTH(R.string.filter_date_month, 30L),
}

internal fun shouldShowAccountsFilter(
    accounts: List<Account>,
    scope: ThreadScope,
): Boolean = accounts.size > 1 && scope.isCrossAccount

internal fun shouldShowSortSelector(scope: ThreadScope): Boolean = scope !is ThreadScope.Snoozed

@StringRes
internal fun InboxSortOrder.labelRes(): Int =
    when (this) {
        InboxSortOrder.NEWEST_FIRST -> R.string.filter_sort_newest
        InboxSortOrder.OLDEST_FIRST -> R.string.filter_sort_oldest
        InboxSortOrder.UNREAD_FIRST -> R.string.filter_sort_unread
        InboxSortOrder.STARRED_FIRST -> R.string.filter_sort_starred
        InboxSortOrder.SENDER_ASC -> R.string.filter_sort_sender
    }

/**
 * Material 3 Expressive modal bottom sheet for composing thread list sort and filters
 * (Sort by, Unread, Flagged, To Me, CC Me, Has Attachments, Date Range, and Account).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FiltersSheet(
    initialCriteria: FilterCriteria,
    accounts: List<Account>,
    initialSortOrder: InboxSortOrder = InboxSortOrder.NEWEST_FIRST,
    scope: ThreadScope = ThreadScope.Unified,
    onApply: (FilterCriteria, InboxSortOrder) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    StationeryModalBottomSheet(onDismiss = onDismiss) { dismiss ->
        FiltersSheetContent(
            initialCriteria = initialCriteria,
            initialSortOrder = initialSortOrder,
            accounts = accounts,
            scope = scope,
            onApply = { updatedCriteria, updatedSort ->
                dismiss { onApply(updatedCriteria, updatedSort) }
            },
            onReset = { dismiss { onReset() } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FiltersSheetContent(
    initialCriteria: FilterCriteria,
    accounts: List<Account>,
    scope: ThreadScope,
    onApply: (FilterCriteria, InboxSortOrder) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    initialSortOrder: InboxSortOrder = InboxSortOrder.NEWEST_FIRST,
) {
    var criteria by remember(initialCriteria) { mutableStateOf(initialCriteria) }
    var sortOrder by remember(initialSortOrder) { mutableStateOf(initialSortOrder) }
    var selectedDatePreset by remember(initialCriteria) {
        mutableStateOf(inferDatePreset(initialCriteria.since))
    }
    val showSortSection = shouldShowSortSelector(scope)
    val showAccountsSection = shouldShowAccountsFilter(accounts = accounts, scope = scope)
    val chipColors =
        FilterChipDefaults.filterChipColors(
            containerColor = thingsSheetItemContainerColor(),
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
            iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    val unselectedChipBorder = thingsPaperBorder()

    Column(
        modifier = modifier.fillMaxWidth(),
    ) {
        StationerySheetTitle(
            title = stringResource(R.string.filter_title),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpenMailboxSpacing.xl)
                    .padding(bottom = OpenMailboxSpacing.md),
        )

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = OpenMailboxSpacing.xl)
                    .padding(bottom = OpenMailboxSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.lg),
        ) {
            if (showSortSection) {
                Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                    Text(
                        text = stringResource(R.string.filter_section_sort_by),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                    ) {
                        InboxSortOrder.entries.forEach { option ->
                            val isSelected = sortOrder == option
                            FilterChip(
                                selected = isSelected,
                                onClick = { sortOrder = option },
                                label = { Text(stringResource(option.labelRes())) },
                                leadingIcon =
                                    if (isSelected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Outlined.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                shape = CircleShape,
                                colors = chipColors,
                                border = if (isSelected) null else unselectedChipBorder,
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                Text(
                    text = stringResource(R.string.filter_section_attributes),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    FilterChip(
                        selected = criteria.unread,
                        onClick = { criteria = criteria.copy(unread = !criteria.unread) },
                        label = { Text(stringResource(R.string.filter_unread)) },
                        leadingIcon = {
                            Icon(
                                imageVector = if (criteria.unread) Icons.Outlined.Check else Icons.Outlined.MarkEmailUnread,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        },
                        shape = CircleShape,
                        colors = chipColors,
                        border = if (criteria.unread) null else unselectedChipBorder,
                    )
                    FilterChip(
                        selected = criteria.flagged,
                        onClick = { criteria = criteria.copy(flagged = !criteria.flagged) },
                        label = { Text(stringResource(R.string.filter_flagged)) },
                        leadingIcon = {
                            Icon(
                                imageVector = if (criteria.flagged) Icons.Outlined.Check else Icons.Outlined.StarOutline,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        },
                        shape = CircleShape,
                        colors = chipColors,
                        border = if (criteria.flagged) null else unselectedChipBorder,
                    )
                    FilterChip(
                        selected = criteria.pinned,
                        onClick = { criteria = criteria.copy(pinned = !criteria.pinned) },
                        label = { Text(stringResource(R.string.filter_pinned)) },
                        leadingIcon = {
                            Icon(
                                imageVector = if (criteria.pinned) Icons.Outlined.Check else Icons.Outlined.PushPin,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        },
                        shape = CircleShape,
                        colors = chipColors,
                        border = if (criteria.pinned) null else unselectedChipBorder,
                    )
                    FilterChip(
                        selected = criteria.toMe,
                        onClick = { criteria = criteria.copy(toMe = !criteria.toMe) },
                        label = { Text(stringResource(R.string.filter_to_me)) },
                        leadingIcon = {
                            Icon(
                                imageVector = if (criteria.toMe) Icons.Outlined.Check else Icons.Outlined.PersonOutline,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        },
                        shape = CircleShape,
                        colors = chipColors,
                        border = if (criteria.toMe) null else unselectedChipBorder,
                    )
                    FilterChip(
                        selected = criteria.ccMe,
                        onClick = { criteria = criteria.copy(ccMe = !criteria.ccMe) },
                        label = { Text(stringResource(R.string.filter_cc_me)) },
                        leadingIcon =
                            if (criteria.ccMe) {
                                {
                                    Icon(
                                        imageVector = Icons.Outlined.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(FilterChipDefaults.IconSize),
                                    )
                                }
                            } else {
                                null
                            },
                        shape = CircleShape,
                        colors = chipColors,
                        border = if (criteria.ccMe) null else unselectedChipBorder,
                    )
                    FilterChip(
                        selected = criteria.withAttachment,
                        onClick = { criteria = criteria.copy(withAttachment = !criteria.withAttachment) },
                        label = { Text(stringResource(R.string.filter_attachments)) },
                        leadingIcon = {
                            Icon(
                                imageVector = if (criteria.withAttachment) Icons.Outlined.Check else Icons.Outlined.AttachFile,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        },
                        shape = CircleShape,
                        colors = chipColors,
                        border = if (criteria.withAttachment) null else unselectedChipBorder,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                Text(
                    text = stringResource(R.string.filter_section_date),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                ) {
                    DateRangePreset.entries.forEach { preset ->
                        val isSelected = selectedDatePreset == preset
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                selectedDatePreset = preset
                                val sinceMs =
                                    preset.days?.let { days ->
                                        (System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days)).toDouble()
                                    }
                                criteria = criteria.copy(since = sinceMs)
                            },
                            label = { Text(stringResource(preset.labelRes)) },
                            leadingIcon =
                                if (isSelected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Outlined.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(FilterChipDefaults.IconSize),
                                        )
                                    }
                                } else {
                                    null
                                },
                            shape = CircleShape,
                            colors = chipColors,
                            border = if (isSelected) null else unselectedChipBorder,
                        )
                    }
                }
            }

            if (showAccountsSection) {
                Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                    Text(
                        text = stringResource(R.string.filter_section_accounts),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm),
                    ) {
                        accounts.forEach { account ->
                            val isSelected = account.id in criteria.accountIds
                            val dotColor = remember(account.color) { accountColorFromArgb(account.color) }
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    val updated = criteria.accountIds.toMutableList()
                                    if (isSelected) updated.remove(account.id) else updated.add(account.id)
                                    criteria = criteria.copy(accountIds = updated)
                                },
                                label = { Text(account.displayName.ifBlank { account.email }) },
                                leadingIcon = {
                                    Box(
                                        modifier =
                                            Modifier
                                                .size(10.dp)
                                                .clip(CircleShape)
                                                .background(dotColor),
                                    )
                                },
                                shape = CircleShape,
                                colors = chipColors,
                                border = if (isSelected) null else unselectedChipBorder,
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = OpenMailboxSpacing.xl)
                    .padding(top = OpenMailboxSpacing.md, bottom = OpenMailboxSpacing.lg),
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = {
                    criteria = FilterCriteria()
                    sortOrder = InboxSortOrder.NEWEST_FIRST
                    selectedDatePreset = DateRangePreset.ANY
                    onReset()
                },
                shape = CircleShape,
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = StationeryMinTouchTarget),
            ) {
                Text(stringResource(R.string.filter_reset))
            }
            Button(
                onClick = { onApply(criteria, sortOrder) },
                shape = CircleShape,
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = StationeryMinTouchTarget),
            ) {
                Text(stringResource(R.string.filter_apply))
            }
        }
    }
}

internal fun inferDatePreset(
    since: Double?,
    nowMillis: Long = System.currentTimeMillis(),
): DateRangePreset {
    if (since == null) return DateRangePreset.ANY
    val deltaDays =
        TimeUnit.MILLISECONDS.toDays(
            (nowMillis - since.toLong()).coerceAtLeast(0L),
        )
    return when {
        deltaDays <= 2L -> DateRangePreset.TODAY
        deltaDays <= 10L -> DateRangePreset.WEEK
        else -> DateRangePreset.MONTH
    }
}
