package top.xihale.puremail.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import top.xihale.puremail.R
import top.xihale.puremail.core.Category
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.haptics.rememberPureMailHaptics
import top.xihale.puremail.ui.motion.PureMailMotion

/**
 * Material 3 Expressive connected button group for Inbox categories
 * (Primary, Transactions, Updates, Promotions).
 *
 * All selection morphing (per-corner pill radius, container color, border alpha,
 * press scale, and unread indicator dot) runs strictly in the draw/graphicsLayer
 * phase for zero per-frame recomposition at 120Hz.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CategoryButtonGroup(
    selected: Category,
    onSelect: (Category) -> Unit,
    modifier: Modifier = Modifier,
    unreadCategories: Set<Category> = emptySet(),
    categories: List<Category> = Category.entries,
    hapticsEnabled: Boolean = true,
) {
    val haptics = rememberPureMailHaptics(enabled = hapticsEnabled)
    val unselectedBorder = thingsPaperBorder()
    val hasBorder = unselectedBorder != null
    val borderWidthDp = unselectedBorder?.width ?: 1.dp
    val equalWidth = categories.size <= 4
    val rowModifier =
        if (equalWidth) {
            modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.lg)
        } else {
            modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = OpenMailboxSpacing.lg)
        }

    val unselectedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow
    val selectedContainerColor = MaterialTheme.colorScheme.primaryContainer
    val unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant
    val selectedContentColor = MaterialTheme.colorScheme.onPrimaryContainer
    val borderBaseColor = MaterialTheme.colorScheme.outlineVariant
    val unreadDotColor = MaterialTheme.colorScheme.primary

    Row(
        modifier = rowModifier,
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        categories.forEachIndexed { index, category ->
            val isSelected = category == selected
            val hasUnread = category in unreadCategories && !isSelected
            val interactionSource = remember(category) { MutableInteractionSource() }
            val isPressed by interactionSource.collectIsPressedAsState()

            val selectedFraction =
                animateFloatAsState(
                    targetValue = if (isSelected) 1f else 0f,
                    animationSpec = PureMailMotion.noBounceSpatialSpec(),
                    label = "categorySelected",
                )
            val pressFraction =
                animateFloatAsState(
                    targetValue = if (isPressed) 1f else 0f,
                    animationSpec = PureMailMotion.fastSpatialSpec(),
                    label = "categoryPress",
                )
            val unreadDotProgress =
                animateFloatAsState(
                    targetValue = if (hasUnread) 1f else 0f,
                    animationSpec = PureMailMotion.fastEffectsSpec(),
                    label = "categoryUnreadDot",
                )
            val pillPath = remember { Path() }
            val isFirst = index == 0
            val isLast = index == categories.lastIndex

            Box(
                modifier =
                    Modifier
                        .then(if (equalWidth) Modifier.weight(1f) else Modifier)
                        .height(40.dp)
                        .graphicsLayer {
                            val s = 1f - 0.04f * pressFraction.value
                            scaleX = s
                            scaleY = s
                        }.drawBehind {
                            val sel = selectedFraction.value.coerceIn(0f, 1f)
                            val press = pressFraction.value.coerceIn(0f, 1f)
                            val pillR = size.height / 2f
                            val innerR = 8.dp.toPx()
                            val pressR = 12.dp.toPx()

                            val baseStartR = if (isFirst) pillR else lerp(innerR, pressR, press)
                            val baseEndR = if (isLast) pillR else lerp(innerR, pressR, press)
                            val startR = lerp(baseStartR, pillR, sel)
                            val endR = lerp(baseEndR, pillR, sel)

                            val bgColor = lerp(unselectedContainerColor, selectedContainerColor, sel)
                            pillPath.rewind()
                            pillPath.addRoundRect(
                                RoundRect(
                                    left = 0f,
                                    top = 0f,
                                    right = size.width,
                                    bottom = size.height,
                                    topLeftCornerRadius = CornerRadius(startR, startR),
                                    bottomLeftCornerRadius = CornerRadius(startR, startR),
                                    topRightCornerRadius = CornerRadius(endR, endR),
                                    bottomRightCornerRadius = CornerRadius(endR, endR),
                                ),
                            )
                            drawPath(path = pillPath, color = bgColor)

                            val borderAlpha = 1f - sel
                            if (hasBorder && borderAlpha > 0.01f) {
                                drawPath(
                                    path = pillPath,
                                    color = borderBaseColor.copy(alpha = 0.65f * borderAlpha),
                                    style = Stroke(width = borderWidthDp.toPx()),
                                )
                            }

                            val dotP = unreadDotProgress.value
                            if (dotP > 0.01f) {
                                val dotRadius = 3.dp.toPx() * (0.5f + 0.5f * dotP)
                                drawCircle(
                                    color = unreadDotColor.copy(alpha = dotP),
                                    radius = dotRadius,
                                    center =
                                        Offset(
                                            x = size.width - 10.dp.toPx(),
                                            y = 10.dp.toPx(),
                                        ),
                                )
                            }
                        }.clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = {
                                if (!isSelected) {
                                    haptics.segmentTick()
                                    onSelect(category)
                                }
                            },
                        ).semantics {
                            role = Role.Tab
                            this.selected = isSelected
                        }.padding(horizontal = if (equalWidth) 8.dp else 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = category.displayLabel(),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isSelected) selectedContentColor else unselectedContentColor,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun Category.displayLabel(): String =
    when (this) {
        Category.PRIMARY -> stringResource(R.string.category_primary)
        Category.TRANSACTIONS -> stringResource(R.string.category_transactions)
        Category.UPDATES -> stringResource(R.string.category_updates)
        Category.PROMOTIONS -> stringResource(R.string.category_promotions)
    }
