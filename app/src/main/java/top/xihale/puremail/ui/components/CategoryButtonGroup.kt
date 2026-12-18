package top.xihale.puremail.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.core.Category
import top.xihale.puremail.theme.OpenMailboxSpacing

/**
 * Material 3 Expressive connected button group for Inbox categories
 * (Primary, Transactions, Updates, Promotions) with optional unread indicator dots.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CategoryButtonGroup(
    selected: Category,
    onSelect: (Category) -> Unit,
    modifier: Modifier = Modifier,
    unreadCategories: Set<Category> = emptySet(),
    categories: List<Category> = Category.entries,
) {
    val haptics = LocalHapticFeedback.current
    val unselectedBorder = thingsPaperBorder()
    val equalWidth = categories.size <= 4
    val rowModifier = if (equalWidth) {
        modifier
            .fillMaxWidth()
            .padding(horizontal = OpenMailboxSpacing.lg)
    } else {
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = OpenMailboxSpacing.lg)
    }

    Row(
        modifier = rowModifier,
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        categories.forEachIndexed { index, category ->
            val isSelected = category == selected
            val hasUnread = category in unreadCategories && !isSelected
            val shapes = when {
                categories.size <= 1 -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                index == categories.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            }

            ToggleButton(
                checked = isSelected,
                onCheckedChange = { checked ->
                    if (checked) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect(category)
                    }
                },
                modifier = Modifier
                    .then(if (equalWidth) Modifier.weight(1f) else Modifier)
                    .height(40.dp),
                shapes = shapes,
                border = if (isSelected) null else unselectedBorder,
                contentPadding = PaddingValues(
                    horizontal = if (equalWidth) 8.dp else 14.dp,
                    vertical = 0.dp,
                ),
                colors = ToggleButtonDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            ) {
                Text(
                    text = category.displayLabel(),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hasUnread) {
                    Spacer(modifier = Modifier.width(5.dp))
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
    }
}

@Composable
fun Category.displayLabel(): String = when (this) {
    Category.PRIMARY -> stringResource(R.string.category_primary)
    Category.TRANSACTIONS -> stringResource(R.string.category_transactions)
    Category.UPDATES -> stringResource(R.string.category_updates)
    Category.PROMOTIONS -> stringResource(R.string.category_promotions)
}
