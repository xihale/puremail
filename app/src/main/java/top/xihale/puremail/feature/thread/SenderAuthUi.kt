package top.xihale.puremail.feature.thread

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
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
import top.xihale.puremail.ui.components.thingsOnTodayYellowContainerColor
import top.xihale.puremail.ui.components.thingsTodayYellowContainerColor
import top.xihale.puremail.ui.components.thingsTodayYellowTextColor
import top.xihale.puremail.ui.icons.ExpandMore
import top.xihale.puremail.ui.motion.PureMailMotion

enum class ReplyToMismatchLevel {
    NONE,
    SAME_DOMAIN,
    CROSS_DOMAIN,
}

@Immutable
internal data class ReplyToMismatchSummary(
    val level: ReplyToMismatchLevel,
    val primaryAddress: Address?,
    val additionalMismatchCount: Int,
) {
    val isCrossDomain: Boolean
        get() = level == ReplyToMismatchLevel.CROSS_DOMAIN

    val isSameDomain: Boolean
        get() = level == ReplyToMismatchLevel.SAME_DOMAIN

    val hasAnyMismatch: Boolean
        get() = level != ReplyToMismatchLevel.NONE

    companion object {
        val None =
            ReplyToMismatchSummary(
                level = ReplyToMismatchLevel.NONE,
                primaryAddress = null,
                additionalMismatchCount = 0,
            )
    }
}

internal fun isMailingListMessage(
    listId: String?,
    streamKey: String? = null,
): Boolean {
    if (!listId.isNullOrBlank()) return true
    return streamKey?.startsWith("list:", ignoreCase = true) == true
}

internal fun extractEmailDomain(email: String): String? {
    val normalized = email.trim().lowercase()
    val atIndex = normalized.lastIndexOf('@')
    if (atIndex <= 0 || atIndex == normalized.lastIndex) return null
    val domain = normalized.substring(atIndex + 1).trimEnd('.')
    return domain.takeIf { it.isNotEmpty() }
}

private data class MailingListTargets(
    val addresses: Set<String>,
    val domains: Set<String>,
) {
    val isEmpty: Boolean
        get() = addresses.isEmpty() && domains.isEmpty()
}

private fun isValidDomainLabelSet(domain: String): Boolean {
    if (domain.isEmpty() || !domain.contains('.') || domain.any { it.isWhitespace() || it == '@' }) {
        return false
    }
    return domain.split('.').all { it.isNotEmpty() }
}

private fun normalizeDomain(raw: String?): String? {
    val normalized =
        raw
            ?.trim()
            ?.trimEnd('.')
            ?.lowercase()
            .orEmpty()
    return normalized.takeIf(::isValidDomainLabelSet)
}

private fun normalizeListIdentifier(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val angleStart = trimmed.indexOf('<')
    val angleEnd = if (angleStart >= 0) trimmed.indexOf('>', startIndex = angleStart + 1) else -1
    val candidate =
        if (angleStart >= 0 && angleEnd > angleStart) {
            trimmed.substring(angleStart + 1, angleEnd)
        } else {
            trimmed
        }
    val cleaned =
        candidate
            .trim()
            .trim('<', '>', '"', '\'')
            .trimEnd('.')
            .lowercase()
    if (cleaned.isEmpty() || cleaned.any { it.isWhitespace() }) return null
    return cleaned
}

private fun extractMailingListTargets(
    listId: String?,
    streamKey: String?,
): MailingListTargets {
    val rawCandidates =
        buildList {
            listId?.takeIf { it.isNotBlank() }?.let(::add)
            if (streamKey != null && streamKey.startsWith("list:", ignoreCase = true)) {
                streamKey.substring(5).takeIf { it.isNotBlank() }?.let(::add)
            }
        }
    if (rawCandidates.isEmpty()) {
        return MailingListTargets(addresses = emptySet(), domains = emptySet())
    }

    val addresses = mutableSetOf<String>()
    val domains = mutableSetOf<String>()
    for (raw in rawCandidates) {
        val normalized = normalizeListIdentifier(raw) ?: continue
        if ('@' in normalized) {
            val domain = extractEmailDomain(normalized)?.takeIf(::isValidDomainLabelSet) ?: continue
            addresses.add(normalized)
            domains.add(domain)
        } else if (isValidDomainLabelSet(normalized)) {
            domains.add(normalized)
            val firstDot = normalized.indexOf('.')
            if (firstDot > 0 && firstDot < normalized.lastIndex) {
                val localPart = normalized.substring(0, firstDot)
                val parentDomain = normalized.substring(firstDot + 1)
                if (isValidDomainLabelSet(parentDomain)) {
                    addresses.add("$localPart@$parentDomain")
                    domains.add(parentDomain)
                }
            }
        }
    }
    return MailingListTargets(addresses = addresses, domains = domains)
}

private fun isDomainAligned(
    first: String,
    second: String,
): Boolean {
    val normalizedFirst = normalizeDomain(first) ?: return false
    val normalizedSecond = normalizeDomain(second) ?: return false
    return normalizedFirst == normalizedSecond ||
        normalizedFirst.endsWith(".$normalizedSecond") ||
        normalizedSecond.endsWith(".$normalizedFirst")
}

private fun isVerifiedMailingListReply(
    normalizedEmail: String,
    domain: String?,
    listTargets: MailingListTargets,
    recipientEmails: Set<String>,
    signedByDomain: String?,
): Boolean {
    val matchesList =
        normalizedEmail in listTargets.addresses ||
            (domain != null && domain in listTargets.domains)
    if (!matchesList) return false
    if (normalizedEmail in recipientEmails) return true
    return signedByDomain != null && domain != null && isDomainAligned(signedByDomain, domain)
}

internal fun analyzeReplyToMismatch(
    from: List<Address>,
    replyTo: List<Address>,
    listId: String? = null,
    streamKey: String? = null,
    to: List<Address> = emptyList(),
    cc: List<Address> = emptyList(),
    senderAuth: SenderAuth? = null,
): ReplyToMismatchSummary {
    if (replyTo.isEmpty() || from.isEmpty()) return ReplyToMismatchSummary.None

    val fromEmails =
        from
            .map { it.email.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
    if (fromEmails.isEmpty()) return ReplyToMismatchSummary.None

    val listTargets =
        if (!hasSenderAuthFailure(senderAuth) && isMailingListMessage(listId, streamKey)) {
            extractMailingListTargets(listId = listId, streamKey = streamKey)
        } else {
            MailingListTargets(addresses = emptySet(), domains = emptySet())
        }
    val recipientEmails =
        if (listTargets.isEmpty) {
            emptySet()
        } else {
            (to + cc)
                .map { it.email.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .toSet()
        }
    val signedByDomain =
        if (listTargets.isEmpty || senderAuth?.dkim == AuthStatus.FAIL) {
            null
        } else {
            normalizeDomain(senderAuth?.signedBy)
        }

    val fromDomains = fromEmails.mapNotNull(::extractEmailDomain).toSet()
    val mismatched =
        replyTo
            .filter { address ->
                val normalized = address.email.trim().lowercase()
                if (normalized.isEmpty() || normalized in fromEmails) {
                    false
                } else if (!listTargets.isEmpty) {
                    !isVerifiedMailingListReply(
                        normalizedEmail = normalized,
                        domain = extractEmailDomain(normalized),
                        listTargets = listTargets,
                        recipientEmails = recipientEmails,
                        signedByDomain = signedByDomain,
                    )
                } else {
                    true
                }
            }.distinctBy { it.email.trim().lowercase() }
    if (mismatched.isEmpty()) return ReplyToMismatchSummary.None

    val (crossDomain, sameDomain) =
        mismatched.partition { address ->
            val domain = extractEmailDomain(address.email)
            domain == null || domain !in fromDomains
        }

    return if (crossDomain.isNotEmpty()) {
        ReplyToMismatchSummary(
            level = ReplyToMismatchLevel.CROSS_DOMAIN,
            primaryAddress = crossDomain.first(),
            additionalMismatchCount = mismatched.size - 1,
        )
    } else {
        ReplyToMismatchSummary(
            level = ReplyToMismatchLevel.SAME_DOMAIN,
            primaryAddress = sameDomain.first(),
            additionalMismatchCount = sameDomain.size - 1,
        )
    }
}

internal fun classifyReplyToMismatch(
    from: List<Address>,
    replyTo: List<Address>,
    listId: String? = null,
    streamKey: String? = null,
    to: List<Address> = emptyList(),
    cc: List<Address> = emptyList(),
    senderAuth: SenderAuth? = null,
): ReplyToMismatchLevel =
    analyzeReplyToMismatch(
        from = from,
        replyTo = replyTo,
        listId = listId,
        streamKey = streamKey,
        to = to,
        cc = cc,
        senderAuth = senderAuth,
    ).level

internal fun hasReplyToMismatch(
    from: List<Address>,
    replyTo: List<Address>,
    listId: String? = null,
    streamKey: String? = null,
    to: List<Address> = emptyList(),
    cc: List<Address> = emptyList(),
    senderAuth: SenderAuth? = null,
): Boolean =
    classifyReplyToMismatch(
        from = from,
        replyTo = replyTo,
        listId = listId,
        streamKey = streamKey,
        to = to,
        cc = cc,
        senderAuth = senderAuth,
    ) == ReplyToMismatchLevel.CROSS_DOMAIN

internal fun formatMismatchedReplyToTarget(
    primaryAddress: Address?,
    additionalMismatchCount: Int,
    formatWithAdditional: (primaryEmail: String, additionalCount: Int) -> String,
): String {
    val primaryEmail = primaryAddress?.email?.trim().orEmpty()
    if (primaryEmail.isEmpty()) return ""
    return if (additionalMismatchCount > 0) {
        formatWithAdditional(primaryEmail, additionalMismatchCount)
    } else {
        primaryEmail
    }
}

@Composable
internal fun rememberFormattedMismatchedReplyToTarget(
    primaryAddress: Address?,
    additionalMismatchCount: Int,
): String {
    val primaryEmail = primaryAddress?.email?.trim().orEmpty()
    if (primaryEmail.isEmpty()) return ""
    return if (additionalMismatchCount > 0) {
        stringResource(R.string.reply_to_additional_addresses_format, primaryEmail, additionalMismatchCount)
    } else {
        primaryEmail
    }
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
    mismatchLevel: ReplyToMismatchLevel,
) {
    val showCautionPill = mismatchLevel == ReplyToMismatchLevel.CROSS_DOMAIN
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
        if (showCautionPill) {
            val containerColor = thingsTodayYellowContainerColor()
            val contentColor = thingsOnTodayYellowContainerColor()
            val accentColor = thingsTodayYellowTextColor()
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = containerColor,
                contentColor = contentColor,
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
                        tint = accentColor,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = formatAddressList(replyTo),
                        style =
                            MaterialTheme.typography.bodySmall.copy(
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            ),
                        color = contentColor,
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
    val securityIconTint =
        when {
            isFailed -> MaterialTheme.colorScheme.error
            isVerified -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    val securityTextColor =
        when {
            isFailed -> MaterialTheme.colorScheme.onSurface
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
                stringResource(R.string.thread_auth_failed)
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
    val technicalFailureDetails =
        if (isFailed) {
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
                reasons.joinToString(", ")
            } else {
                stringResource(R.string.thread_auth_technical_details_fallback)
            }
        } else {
            null
        }
    var showTechnicalDetails by remember(senderAuth) { mutableStateOf(false) }
    val technicalDetailsChevronRotation by
        animateFloatAsState(
            targetValue = if (showTechnicalDetails) 180f else 0f,
            animationSpec = PureMailMotion.noBounceSpatialSpec(),
            label = "technicalDetailsChevronRotation",
        )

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
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = securityIcon,
                    contentDescription = null,
                    tint = securityIconTint,
                    modifier = Modifier.padding(top = 2.dp).size(14.dp),
                )
                Text(
                    text = securityText,
                    style =
                        MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                        ),
                    color = securityTextColor,
                    modifier = Modifier.weight(1f),
                )
            }
            if (technicalFailureDetails != null) {
                Row(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { showTechnicalDetails = !showTechnicalDetails }
                            .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.thread_auth_technical_details),
                        style =
                            MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Medium,
                            ),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Icon(
                        imageVector = Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier =
                            Modifier
                                .size(16.dp)
                                .graphicsLayer { rotationZ = technicalDetailsChevronRotation },
                    )
                }
                AnimatedVisibility(
                    visible = showTechnicalDetails,
                    enter = PureMailMotion.expandEnter(),
                    exit = PureMailMotion.shrinkExit(),
                ) {
                    Text(
                        text = technicalFailureDetails,
                        style =
                            MaterialTheme.typography.labelMedium.copy(
                                lineHeight = 16.sp,
                            ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SenderSecurityWarningStrip(
    from: List<Address>,
    replyToMismatch: ReplyToMismatchSummary,
    authFailed: Boolean,
    detailsExpanded: Boolean,
    onToggleDetails: () -> Unit,
    modifier: Modifier = Modifier,
    onReportSpam: (() -> Unit)? = null,
) {
    val fromEmail =
        from
            .firstOrNull()
            ?.email
            ?.trim()
            .orEmpty()
    val replyToTarget =
        rememberFormattedMismatchedReplyToTarget(
            primaryAddress = replyToMismatch.primaryAddress,
            additionalMismatchCount = replyToMismatch.additionalMismatchCount,
        )
    val showCrossDomainReplyTo = replyToMismatch.isCrossDomain && replyToTarget.isNotEmpty() && fromEmail.isNotEmpty()
    val warningMessage =
        when {
            showCrossDomainReplyTo && authFailed -> {
                stringResource(R.string.thread_security_warning_both, replyToTarget, fromEmail)
            }

            showCrossDomainReplyTo -> {
                stringResource(R.string.thread_security_warning_reply_to, replyToTarget, fromEmail)
            }

            authFailed && fromEmail.isNotEmpty() -> {
                stringResource(R.string.thread_security_warning_auth_failed, fromEmail)
            }

            else -> {
                stringResource(R.string.thread_security_warning_auth_failed_generic)
            }
        }

    val containerColor =
        if (authFailed) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            thingsTodayYellowContainerColor()
        }
    val contentColor =
        if (authFailed) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            thingsOnTodayYellowContainerColor()
        }
    val iconTint =
        if (authFailed) {
            MaterialTheme.colorScheme.error
        } else {
            thingsTodayYellowTextColor()
        }
    val showReportSpam = authFailed && onReportSpam != null
    val detailsActionColor =
        when {
            showReportSpam -> MaterialTheme.colorScheme.onSurfaceVariant
            authFailed -> MaterialTheme.colorScheme.error
            else -> thingsTodayYellowTextColor()
        }

    Surface(
        shape = StationeryIconBadgeShape,
        color = containerColor,
        contentColor = contentColor,
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = StationeryMinTouchTarget),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .politeLiveRegion(mergeDescendants = true),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.padding(top = 1.dp).size(18.dp),
                )
                Text(
                    text = warningMessage,
                    style =
                        MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                        ),
                    color = contentColor,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showReportSpam) {
                    TextButton(
                        onClick = onReportSpam,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.heightIn(min = StationeryMinTouchTarget),
                    ) {
                        Text(
                            text = stringResource(R.string.spam_action_report),
                            style =
                                MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.Medium,
                                ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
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
                        color = detailsActionColor,
                    )
                }
            }
        }
    }
}
