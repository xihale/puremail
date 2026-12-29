package top.xihale.puremail.feature.thread

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.xihale.puremail.R
import top.xihale.puremail.core.Address
import top.xihale.puremail.core.AuthStatus
import top.xihale.puremail.core.AuthVerdict
import top.xihale.puremail.core.SenderAuth
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.StationeryIconBadgeShape
import top.xihale.puremail.ui.components.StationeryMinTouchTarget
import top.xihale.puremail.ui.components.politeLiveRegion

internal fun isMailingListMessage(
    listId: String?,
    streamKey: String? = null,
): Boolean {
    if (!listId.isNullOrBlank()) return true
    return streamKey?.startsWith("list:", ignoreCase = true) == true
}

internal fun hasReplyToMismatch(
    from: List<Address>,
    replyTo: List<Address>,
    listId: String? = null,
    streamKey: String? = null,
): Boolean {
    if (replyTo.isEmpty() || from.isEmpty()) return false
    if (isMailingListMessage(listId, streamKey)) return false
    val fromEmails =
        from
            .map { it.email.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
    if (fromEmails.isEmpty()) return false
    val replyToEmails =
        replyTo
            .map { it.email.trim().lowercase() }
            .filter { it.isNotEmpty() }
    if (replyToEmails.isEmpty()) return false
    return replyToEmails.any { it !in fromEmails }
}

internal fun hasSenderAuthFailure(senderAuth: SenderAuth?): Boolean {
    if (senderAuth == null) return false
    if (senderAuth.verdict == AuthVerdict.FAILED) return true
    if (senderAuth.dmarc == AuthStatus.FAIL) return true
    return senderAuth.spf == AuthStatus.FAIL && senderAuth.dkim == AuthStatus.FAIL
}

@Composable
internal fun ReplyToHeaderRow(
    replyTo: List<Address>,
    isMismatch: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
    ) {
        Text(
            text = stringResource(R.string.thread_header_reply_to),
            style =
                MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Medium,
                    lineHeight = 18.sp,
                ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(68.dp),
        )
        if (isMismatch) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f, fill = false),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = formatAddressList(replyTo),
                        style =
                            MaterialTheme.typography.bodySmall.copy(
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            ),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        } else {
            Text(
                text = formatAddressList(replyTo),
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
internal fun SenderAuthHeaderRows(senderAuth: SenderAuth) {
    val mailedBy = senderAuth.mailedBy?.takeIf { it.isNotBlank() }
    if (mailedBy != null) {
        HeaderDetailRow(
            label = stringResource(R.string.thread_header_mailed_by),
            value = mailedBy,
        )
    }

    val signedBy = senderAuth.signedBy?.takeIf { it.isNotBlank() }
    val showNotSigned = signedBy == null && hasSenderAuthFailure(senderAuth)
    if (signedBy != null || showNotSigned) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
        ) {
            Text(
                text = stringResource(R.string.thread_header_signed_by),
                style =
                    MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.Medium,
                        lineHeight = 18.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(68.dp),
            )
            Text(
                text = signedBy ?: stringResource(R.string.thread_auth_not_signed),
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    ),
                color =
                    if (signedBy != null) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                modifier = Modifier.weight(1f),
            )
        }
    }

    val isFailed = hasSenderAuthFailure(senderAuth)
    val isVerified = !isFailed && senderAuth.verdict == AuthVerdict.VERIFIED
    val securityColor =
        when {
            isFailed -> MaterialTheme.colorScheme.error
            isVerified -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    val securityIcon =
        when {
            isFailed -> Icons.Rounded.Warning
            isVerified -> Icons.Outlined.Lock
            else -> Icons.Outlined.Info
        }
    val securityText =
        when {
            isFailed -> {
                val reasons =
                    buildList {
                        if (senderAuth.spf == AuthStatus.FAIL) {
                            add(stringResource(R.string.thread_auth_reason_spf_fail))
                        }
                        if (senderAuth.dkim == AuthStatus.FAIL) {
                            add(stringResource(R.string.thread_auth_reason_dkim_fail))
                        }
                        if (senderAuth.dmarc == AuthStatus.FAIL) {
                            add(stringResource(R.string.thread_auth_reason_dmarc_fail))
                        }
                    }
                if (reasons.isNotEmpty()) {
                    stringResource(
                        R.string.thread_auth_failed_with_reasons,
                        reasons.joinToString(", "),
                    )
                } else {
                    stringResource(R.string.thread_auth_failed)
                }
            }

            isVerified -> {
                if (senderAuth.tls) {
                    stringResource(R.string.thread_auth_verified_tls)
                } else {
                    stringResource(R.string.thread_auth_verified)
                }
            }

            else -> {
                stringResource(R.string.thread_auth_unverified)
            }
        }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(OpenMailboxSpacing.md),
    ) {
        Text(
            text = stringResource(R.string.thread_header_security),
            style =
                MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Medium,
                    lineHeight = 18.sp,
                ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(68.dp),
        )
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = securityIcon,
                contentDescription = null,
                tint = securityColor,
                modifier = Modifier.padding(top = 2.dp).size(14.dp),
            )
            Text(
                text = securityText,
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    ),
                color = securityColor,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
internal fun SenderSecurityWarningStrip(
    from: List<Address>,
    replyTo: List<Address>,
    authFailed: Boolean,
    replyToMismatch: Boolean,
    detailsExpanded: Boolean,
    onToggleDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fromEmail =
        from
            .firstOrNull()
            ?.email
            ?.trim()
            .orEmpty()
    val replyToEmail =
        replyTo
            .firstOrNull()
            ?.email
            ?.trim()
            .orEmpty()
    val warningMessage =
        when {
            replyToMismatch && authFailed && replyToEmail.isNotEmpty() && fromEmail.isNotEmpty() -> {
                stringResource(R.string.thread_security_warning_both, replyToEmail, fromEmail)
            }

            replyToMismatch && replyToEmail.isNotEmpty() && fromEmail.isNotEmpty() -> {
                stringResource(R.string.thread_security_warning_reply_to, replyToEmail, fromEmail)
            }

            authFailed && fromEmail.isNotEmpty() -> {
                stringResource(R.string.thread_security_warning_auth_failed, fromEmail)
            }

            else -> {
                stringResource(R.string.thread_security_warning_auth_failed_generic)
            }
        }

    Surface(
        shape = StationeryIconBadgeShape,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = StationeryMinTouchTarget),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(vertical = 4.dp)
                        .politeLiveRegion(mergeDescendants = true),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 1.dp).size(18.dp),
                )
                Text(
                    text = warningMessage,
                    style =
                        MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                        ),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f),
                )
            }
            TextButton(
                onClick = onToggleDetails,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.heightIn(min = StationeryMinTouchTarget),
            ) {
                Text(
                    text =
                        stringResource(
                            if (detailsExpanded) {
                                R.string.thread_security_hide_details
                            } else {
                                R.string.thread_security_view_details
                            },
                        ),
                    style =
                        MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Medium,
                        ),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
