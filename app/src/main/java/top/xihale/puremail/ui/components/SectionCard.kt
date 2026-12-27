package top.xihale.puremail.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.xihale.puremail.R
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.segmentedItemShape
import top.xihale.puremail.ui.motion.PureMailMotion

/**
 * Unified top app bar for Settings subpages so typography, back button, and scrolled
 * container elevation stay consistent across every settings screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSubpageTopBar(
    title: String,
    onNavigateBack: () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        scrollBehavior = scrollBehavior,
        title = {
            Text(
                text = title,
                style =
                    MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.3).sp,
                    ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            IconButton(onClick = onNavigateBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.settings_back),
                )
            }
        },
        actions = actions,
        colors =
            TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface,
                scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
    )
}

/**
 * Section label displayed above a [SectionCard] group.
 */
@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style =
            MaterialTheme.typography.labelLarge.copy(
                fontWeight = FontWeight.SemiBold,
            ),
        color = MaterialTheme.colorScheme.primary,
        modifier =
            modifier
                .semantics { heading() }
                .padding(
                    start = 24.dp,
                    end = OpenMailboxSpacing.lg,
                    top = 20.dp,
                    bottom = OpenMailboxSpacing.sm,
                ),
    )
}

/**
 * M3 Expressive segmented card group (`20.dp` outer / `4.dp` inner radii, `2.dp` tonal gap)
 * on `surfaceContainerLow` with no border in Light mode and a whisper-quiet `0.5.dp` rim in
 * Dark / Pure Dark mode via [thingsPaperBorder].
 *
 * Prefer this divider-free tonal grouping (or vertical spacing) over inner `HorizontalDivider`
 * / [EditorialHairline] calls; reserve hairlines only for dense key-value rows.
 */
@Composable
fun SectionCard(
    itemCount: Int,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    border: BorderStroke? = thingsPaperBorder(),
    itemContent: @Composable (index: Int) -> Unit,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.segmentedGap),
    ) {
        for (index in 0 until itemCount) {
            Surface(
                shape = segmentedItemShape(index, itemCount),
                color = containerColor,
                border = border,
                shadowElevation = thingsPaperShadowElevation(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                itemContent(index)
            }
        }
    }
}

/**
 * Standard row inside a [SectionCard] with optional leading icon (clean borderless icon by
 * default for subpages, or a subtle 36.dp rounded container when [showIconBadge] is true for
 * top-level hub entries), title, optional subtitle, optional badge text, and trailing content.
 */
@Composable
fun SectionItem(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    @DrawableRes iconRes: Int? = null,
    showIconBadge: Boolean = false,
    iconContainerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    iconTint: Color =
        if (showIconBadge) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    badgeText: String? = null,
    badgeContainerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    badgeContentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    clickRole: Role? = null,
    interactionModifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val rowAlpha =
        animateFloatAsState(
            targetValue = if (enabled) 1f else 0.42f,
            animationSpec = PureMailMotion.fastEffectsSpec(),
            label = "sectionItemAlpha",
        )
    val needsAlphaLayer by remember(enabled) {
        derivedStateOf { !enabled || rowAlpha.value < 1f }
    }
    val rowModifier =
        modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .then(interactionModifier)
            .let { base ->
                if (onClick != null) {
                    base.clickable(enabled = enabled, role = clickRole, onClick = onClick)
                } else {
                    base
                }
            }.then(
                if (needsAlphaLayer) {
                    Modifier.graphicsLayer { alpha = rowAlpha.value }
                } else {
                    Modifier
                },
            ).padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md)

    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null || iconRes != null) {
            if (showIconBadge) {
                Box(
                    modifier =
                        Modifier
                            .size(36.dp)
                            .clip(StationeryIconBadgeShape)
                            .background(iconContainerColor),
                    contentAlignment = Alignment.Center,
                ) {
                    if (iconRes != null) {
                        Icon(
                            painter = painterResource(iconRes),
                            contentDescription = null,
                            tint = iconTint,
                            modifier = Modifier.size(19.dp),
                        )
                    } else if (icon != null) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = iconTint,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.width(14.dp))
            } else {
                if (iconRes != null) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(21.dp),
                    )
                } else if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(21.dp),
                    )
                }
                Spacer(modifier = Modifier.width(16.dp))
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style =
                    MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = FontWeight.Medium,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (!badgeText.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
            Surface(
                shape = CircleShape,
                color = badgeContainerColor,
            ) {
                Text(
                    text = badgeText,
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                    color = badgeContentColor,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }

        if (trailing != null) {
            Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))
            trailing()
        } else if (onClick != null) {
            Spacer(modifier = Modifier.width(OpenMailboxSpacing.xs))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * Full-row tappable toggle item inside a [SectionCard].
 */
@Composable
fun SectionSwitchItem(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    SectionItem(
        title = title,
        subtitle = subtitle,
        icon = icon,
        enabled = enabled,
        interactionModifier =
            Modifier.toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
            )
        },
        modifier = modifier,
    )
}

/**
 * Full-row tappable radio option inside a [SectionCard].
 */
@Composable
fun SectionRadioItem(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    SectionItem(
        title = title,
        subtitle = subtitle,
        icon = icon,
        iconTint =
            if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        enabled = enabled,
        interactionModifier =
            Modifier.selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            ),
        trailing = {
            RadioButton(
                selected = selected,
                onClick = null,
                enabled = enabled,
            )
        },
        modifier = modifier,
    )
}
