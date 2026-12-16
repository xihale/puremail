package com.soluce.openmailbox.feature.filters

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.soluce.openmailbox.core.Account
import com.soluce.openmailbox.data.FilterCriteria
import com.soluce.openmailbox.theme.OpenMailboxSpacing
import com.soluce.openmailbox.theme.accountColorFromArgb
import java.util.concurrent.TimeUnit

private enum class DateRangePreset(val label: String, val days: Long?) {
    ANY("Any time", null),
    TODAY("Last 24h", 1L),
    WEEK("Last 7 days", 7L),
    MONTH("Last 30 days", 30L),
}

/**
 * Material 3 Expressive modal bottom sheet for composing thread list filters
 * (Unread, Flagged, To Me, CC Me, Has Attachments, Date Range, and Account).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FiltersSheet(
    initialCriteria: FilterCriteria,
    accounts: List<Account>,
    onApply: (FilterCriteria) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var criteria by remember(initialCriteria) { mutableStateOf(initialCriteria) }
    var selectedDatePreset by remember(initialCriteria) {
        mutableStateOf(inferDatePreset(initialCriteria.since))
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.xl)
                .padding(bottom = OpenMailboxSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.lg),
        ) {
            Text(
                text = "Filter conversations",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                Text(
                    text = "Attributes",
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
                        label = { Text("Unread") },
                        leadingIcon = {
                            Icon(
                                imageVector = if (criteria.unread) Icons.Outlined.Check else Icons.Outlined.MarkEmailUnread,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        },
                        shape = MaterialTheme.shapes.extraSmall,
                    )
                    FilterChip(
                        selected = criteria.flagged,
                        onClick = { criteria = criteria.copy(flagged = !criteria.flagged) },
                        label = { Text("Flagged") },
                        leadingIcon = {
                            Icon(
                                imageVector = if (criteria.flagged) Icons.Outlined.Check else Icons.Outlined.StarOutline,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        },
                        shape = MaterialTheme.shapes.extraSmall,
                    )
                    FilterChip(
                        selected = criteria.toMe,
                        onClick = { criteria = criteria.copy(toMe = !criteria.toMe) },
                        label = { Text("To Me") },
                        leadingIcon = {
                            Icon(
                                imageVector = if (criteria.toMe) Icons.Outlined.Check else Icons.Outlined.PersonOutline,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        },
                        shape = MaterialTheme.shapes.extraSmall,
                    )
                    FilterChip(
                        selected = criteria.ccMe,
                        onClick = { criteria = criteria.copy(ccMe = !criteria.ccMe) },
                        label = { Text("CC Me") },
                        leadingIcon = if (criteria.ccMe) {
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
                        shape = MaterialTheme.shapes.extraSmall,
                    )
                    FilterChip(
                        selected = criteria.withAttachment,
                        onClick = { criteria = criteria.copy(withAttachment = !criteria.withAttachment) },
                        label = { Text("Attachments") },
                        leadingIcon = {
                            Icon(
                                imageVector = if (criteria.withAttachment) Icons.Outlined.Check else Icons.Outlined.AttachFile,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        },
                        shape = MaterialTheme.shapes.extraSmall,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                Text(
                    text = "Date",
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
                                val sinceMs = preset.days?.let { days ->
                                    (System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days)).toDouble()
                                }
                                criteria = criteria.copy(since = sinceMs)
                            },
                            label = { Text(preset.label) },
                            shape = MaterialTheme.shapes.extraSmall,
                        )
                    }
                }
            }

            if (accounts.size > 1) {
                Column(verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.sm)) {
                    Text(
                        text = "Accounts",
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
                                        modifier = Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(dotColor),
                                    )
                                },
                                shape = MaterialTheme.shapes.extraSmall,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xs))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = {
                        criteria = FilterCriteria()
                        selectedDatePreset = DateRangePreset.ANY
                        onReset()
                    },
                    shape = CircleShape,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Reset")
                }
                Button(
                    onClick = { onApply(criteria) },
                    shape = CircleShape,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Apply")
                }
            }
        }
    }
}

private fun inferDatePreset(since: Double?): DateRangePreset {
    if (since == null) return DateRangePreset.ANY
    val deltaDays = TimeUnit.MILLISECONDS.toDays(
        (System.currentTimeMillis() - since.toLong()).coerceAtLeast(0L),
    )
    return when {
        deltaDays <= 2L -> DateRangePreset.TODAY
        deltaDays <= 10L -> DateRangePreset.WEEK
        else -> DateRangePreset.MONTH
    }
}
