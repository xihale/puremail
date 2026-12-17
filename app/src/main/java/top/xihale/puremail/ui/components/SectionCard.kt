package top.xihale.puremail.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.theme.segmentedItemShape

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
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(
            start = OpenMailboxSpacing.lg,
            end = OpenMailboxSpacing.lg,
            top = OpenMailboxSpacing.lg,
            bottom = OpenMailboxSpacing.sm,
        ),
    )
}

/**
 * M3 Expressive segmented card group (20.dp outer / 4.dp inner radii, 2.dp vertical gap)
 * on `surfaceContainerLow` with crisp editorial hairline border per `DESIGN.md` §4 & §7.
 */
@Composable
fun SectionCard(
    itemCount: Int,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    border: BorderStroke? = editorialHairlineBorder(subtle = true),
    itemContent: @Composable (index: Int) -> Unit,
) {
    Column(
        modifier = modifier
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
 * Standard row inside a [SectionCard] with a 40.dp tonal squircle icon badge (vector [icon] or
 * bespoke monochrome drawable [iconRes]), title, optional subtitle, optional badge text, and
 * trailing content (defaults to a chevron when [onClick] is provided).
 */
@Composable
fun SectionItem(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    @DrawableRes iconRes: Int? = null,
    iconContainerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    iconTint: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    badgeText: String? = null,
    badgeContainerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    badgeContentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val rowModifier = modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = 64.dp)
        .let { base -> if (onClick != null) base.clickable(onClick = onClick) else base }
        .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.md)

    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null || iconRes != null) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(StationeryIconBadgeShape)
                    .background(iconContainerColor),
                contentAlignment = Alignment.Center,
            ) {
                if (iconRes != null) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(20.dp),
                    )
                } else if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.width(OpenMailboxSpacing.lg))
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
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
                    style = MaterialTheme.typography.labelMedium,
                    color = badgeContentColor,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }

        if (trailing != null) {
            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
            trailing()
        } else if (onClick != null) {
            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
