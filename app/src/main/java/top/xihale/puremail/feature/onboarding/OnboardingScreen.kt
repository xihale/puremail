package top.xihale.puremail.feature.onboarding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.WorkOutline
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.xihale.puremail.R
import top.xihale.puremail.feature.accounts.EmailProvider
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.PureMailLogo

/**
 * Minimalist Material 3 Expressive welcome & provider selection screen
 * matching `stitch_design_spec.md` §5.6.
 */
@Composable
fun OnboardingScreen(
    onSelectProvider: (EmailProvider) -> Unit,
    onImportBackup: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OpenMailboxSpacing.lg, vertical = OpenMailboxSpacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(modifier = Modifier.height(OpenMailboxSpacing.lg))

            // Unified MD3 PureMail brand emblem
            PureMailLogo(
                size = 76.dp,
                contentDescription = stringResource(R.string.onboarding_brand_name),
            )

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))

            Text(
                text = stringResource(R.string.onboarding_welcome_title),
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.sm))

            Text(
                text = stringResource(R.string.onboarding_welcome_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
            ) {
                EmailProvider.entries.forEach { provider ->
                    ProviderCard(
                        provider = provider,
                        highlighted = provider == EmailProvider.CUSTOM,
                        onClick = { onSelectProvider(provider) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.lg))

            FilledTonalButton(
                onClick = onImportBackup,
                shape = CircleShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Restore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))
                Text(text = stringResource(R.string.onboarding_import_backup))
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.xl))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier.padding(horizontal = OpenMailboxSpacing.lg),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.onboarding_privacy_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(modifier = Modifier.height(OpenMailboxSpacing.md))
        }
    }
}

@Composable
private fun ProviderCard(
    provider: EmailProvider,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val containerColor = if (highlighted) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLowest
    }
    val border = if (highlighted) {
        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
    } else {
        null
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        border = border,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OpenMailboxSpacing.lg, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(providerBadgeContainerColor(provider)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = providerIcon(provider),
                    contentDescription = null,
                    tint = providerBadgeContentColor(provider),
                    modifier = Modifier.size(22.dp),
                )
            }

            Spacer(modifier = Modifier.width(OpenMailboxSpacing.lg))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = provider.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = provider.subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))

            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun providerIcon(provider: EmailProvider): ImageVector = when (provider) {
    EmailProvider.GOOGLE -> Icons.Rounded.Mail
    EmailProvider.MICROSOFT -> Icons.Rounded.WorkOutline
    EmailProvider.FASTMAIL -> Icons.Rounded.Speed
    EmailProvider.ICLOUD -> Icons.Rounded.Cloud
    EmailProvider.CUSTOM -> Icons.Rounded.Dns
}

@Composable
private fun providerBadgeContainerColor(provider: EmailProvider): Color = when (provider) {
    EmailProvider.GOOGLE -> MaterialTheme.colorScheme.errorContainer
    EmailProvider.MICROSOFT -> MaterialTheme.colorScheme.primaryContainer
    EmailProvider.FASTMAIL -> MaterialTheme.colorScheme.tertiaryContainer
    EmailProvider.ICLOUD -> MaterialTheme.colorScheme.secondaryContainer
    EmailProvider.CUSTOM -> MaterialTheme.colorScheme.primary
}

@Composable
private fun providerBadgeContentColor(provider: EmailProvider): Color = when (provider) {
    EmailProvider.GOOGLE -> MaterialTheme.colorScheme.onErrorContainer
    EmailProvider.MICROSOFT -> MaterialTheme.colorScheme.onPrimaryContainer
    EmailProvider.FASTMAIL -> MaterialTheme.colorScheme.onTertiaryContainer
    EmailProvider.ICLOUD -> MaterialTheme.colorScheme.onSecondaryContainer
    EmailProvider.CUSTOM -> MaterialTheme.colorScheme.onPrimary
}
