package top.xihale.puremail.feature.inbox

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.xihale.puremail.R
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Mailbox
import top.xihale.puremail.core.MailboxRole
import top.xihale.puremail.core.ThreadScope
import top.xihale.puremail.theme.LocalReduceMotion
import top.xihale.puremail.theme.OpenMailboxSpacing
import top.xihale.puremail.ui.components.AccountAvatar
import top.xihale.puremail.ui.components.StationeryFeaturedTileShape
import top.xihale.puremail.ui.components.StationeryInputShape
import top.xihale.puremail.ui.components.thingsFloatingOverlayContainerColor
import top.xihale.puremail.ui.components.thingsPaperBorder
import top.xihale.puremail.ui.haptics.PureMailHaptics
import top.xihale.puremail.ui.icons.AllInbox
import top.xihale.puremail.ui.icons.ExpandMore
import top.xihale.puremail.ui.motion.PureMailMotion
import kotlin.math.roundToInt
import kotlin.math.tanh

private val SwitcherCardShape = StationeryFeaturedTileShape
private val SwitcherItemShape = StationeryInputShape
private val SwitcherRowHeight = 56.dp
private val SwitcherRowGap = 4.dp
private val SwitcherCardPadding = 8.dp
private val SwitcherAnchorGap = 10.dp
private val SwitcherHorizontalSlop = 64.dp
private const val SWITCHER_LONG_PRESS_TIMEOUT_MS = 180L

@Immutable
internal sealed interface QuickSwitchTarget {
    val key: String
    val scope: ThreadScope
    val unreadCount: Int

    data class Unified(
        override val unreadCount: Int,
    ) : QuickSwitchTarget {
        override val key: String = "__unified__"
        override val scope: ThreadScope = ThreadScope.Unified
    }

    data class AccountInbox(
        val account: Account,
        val avatarUrl: String?,
        val inboxMailboxId: String,
        override val unreadCount: Int,
    ) : QuickSwitchTarget {
        override val key: String = account.id
        override val scope: ThreadScope = ThreadScope.Mailbox(inboxMailboxId)
    }
}

internal fun buildAccountSwitcherTargets(
    accounts: List<Account>,
    mailboxes: List<Mailbox>,
    accountAvatars: Map<String, String>,
): List<QuickSwitchTarget> {
    if (accounts.isEmpty()) return emptyList()
    val mailboxesByAccount = mailboxes.groupBy { it.accountId }
    val accountTargets = ArrayList<QuickSwitchTarget.AccountInbox>(accounts.size)
    accounts.forEach { account ->
        val accountMailboxes = mailboxesByAccount[account.id].orEmpty()
        val inbox =
            accountMailboxes.firstOrNull { it.role == MailboxRole.INBOX && it.selectable }
                ?: accountMailboxes.firstOrNull { it.role == MailboxRole.INBOX }
                ?: accountMailboxes.firstOrNull { it.selectable }
        if (inbox != null) {
            accountTargets +=
                QuickSwitchTarget.AccountInbox(
                    account = account,
                    avatarUrl = accountAvatars[account.id],
                    inboxMailboxId = inbox.id,
                    unreadCount = inbox.unreadCount,
                )
        }
    }
    if (accountTargets.isEmpty()) return emptyList()
    if (accounts.size <= 1) return accountTargets

    val unifiedUnread =
        mailboxes
            .filter { it.role == MailboxRole.INBOX }
            .sumOf { it.unreadCount }

    val targets = ArrayList<QuickSwitchTarget>(accountTargets.size + 1)
    targets += QuickSwitchTarget.Unified(unreadCount = unifiedUnread)
    targets += accountTargets
    return targets
}

@StringRes
internal fun quickSwitchCrossAccountLabelRes(scope: ThreadScope): Int =
    if (scope is ThreadScope.Unified) {
        R.string.drawer_unified_inbox
    } else {
        R.string.inbox_cd_all_accounts
    }

internal fun isAccountTargetSelected(
    target: QuickSwitchTarget,
    currentScope: ThreadScope,
    accountCount: Int,
): Boolean =
    when {
        target.scope == currentScope -> true
        accountCount == 1 && target is QuickSwitchTarget.AccountInbox && currentScope is ThreadScope.Unified -> true
        else -> false
    }

internal fun buildQuickSwitchTargets(
    accounts: List<Account>,
    mailboxes: List<Mailbox>,
    accountAvatars: Map<String, String>,
): List<QuickSwitchTarget> {
    if (accounts.size <= 1) return emptyList()
    val targets =
        buildAccountSwitcherTargets(
            accounts = accounts,
            mailboxes = mailboxes,
            accountAvatars = accountAvatars,
        )
    return if (targets.size > 1) targets else emptyList()
}

@Stable
internal class QuickAccountSwitcherState {
    var isOpen by mutableStateOf(false)
        private set
    var isPressed by mutableStateOf(false)
        private set
    var anchorBoundsInRoot by mutableStateOf(Rect.Zero)
    var cardBoundsInRoot by mutableStateOf(Rect.Zero)
    var containerOriginInRoot by mutableStateOf(Offset.Zero)
    var pointerPositionInRoot by mutableStateOf(Offset.Zero)
    var hoveredIndex by mutableStateOf<Int?>(null)
        private set

    // Geometry in pixels updated from layout so hit testing stays stable even during row/card springs.
    var horizontalSlopPx: Float = 0f
    var cardVerticalPaddingPx: Float = 0f
    var rowHeightPx: Float = 0f
    var rowGapPx: Float = 0f

    fun updatePressed(pressed: Boolean) {
        isPressed = pressed
    }

    fun open(initialPointerInRoot: Offset) {
        pointerPositionInRoot = initialPointerInRoot
        hoveredIndex = null
        isPressed = false
        isOpen = true
    }

    /**
     * Updates the pointer position and returns true when [hoveredIndex] changed.
     */
    fun updatePointer(
        pointerInRoot: Offset,
        itemCount: Int,
    ): Boolean {
        pointerPositionInRoot = pointerInRoot
        val next = hitTest(pointerInRoot, itemCount)
        if (next == hoveredIndex) return false
        hoveredIndex = next
        return true
    }

    fun close(): Int? {
        val selected = hoveredIndex
        isOpen = false
        isPressed = false
        hoveredIndex = null
        return selected
    }

    private fun hitTest(
        point: Offset,
        itemCount: Int,
    ): Int? {
        if (itemCount <= 0 || cardBoundsInRoot == Rect.Zero || rowHeightPx <= 0f) return null
        val rect = cardBoundsInRoot
        if (point.x < rect.left - horizontalSlopPx || point.x > rect.right + horizontalSlopPx) {
            return null
        }
        val contentTop = rect.top + cardVerticalPaddingPx
        val step = rowHeightPx + rowGapPx
        val contentBottom = contentTop + itemCount * rowHeightPx + (itemCount - 1) * rowGapPx
        if (point.y < contentTop - rowHeightPx * 0.25f || point.y > contentBottom + rowHeightPx * 0.25f) {
            return null
        }
        val rawIndex = ((point.y - contentTop) / step).toInt()
        return rawIndex.coerceIn(0, itemCount - 1)
    }
}

@Composable
internal fun rememberQuickAccountSwitcherState(): QuickAccountSwitcherState {
    val density = LocalDensity.current
    return remember { QuickAccountSwitcherState() }.also { state ->
        with(density) {
            state.horizontalSlopPx = SwitcherHorizontalSlop.toPx()
            state.cardVerticalPaddingPx = SwitcherCardPadding.toPx()
            state.rowHeightPx = SwitcherRowHeight.toPx()
            state.rowGapPx = SwitcherRowGap.toPx()
        }
    }
}

@Composable
internal fun QuickSwitchAccountAvatarButton(
    activeAccount: Account?,
    activeAccountAvatarUrl: String?,
    isUnifiedScope: Boolean,
    targets: List<QuickSwitchTarget>,
    currentScope: ThreadScope,
    switcherState: QuickAccountSwitcherState,
    haptics: PureMailHaptics,
    onOpenAccountMenu: () -> Unit,
    onSelectScope: (ThreadScope) -> Unit,
    modifier: Modifier = Modifier,
    gestureEnabled: Boolean = true,
) {
    val switcherEnabled = targets.size > 1
    val reduceMotion = LocalReduceMotion.current
    val currentTargets by rememberUpdatedState(targets)
    val currentScopeState by rememberUpdatedState(currentScope)
    val currentSwitcherEnabled by rememberUpdatedState(switcherEnabled && gestureEnabled)
    val currentOnOpenMenu by rememberUpdatedState(onOpenAccountMenu)
    val currentOnSelectScope by rememberUpdatedState(onSelectScope)
    val currentHaptics by rememberUpdatedState(haptics)

    LaunchedEffect(gestureEnabled) {
        if (!gestureEnabled && switcherState.isOpen) {
            switcherState.close()
        }
    }

    val currentAccountLabel =
        when {
            isUnifiedScope && targets.size > 1 -> stringResource(quickSwitchCrossAccountLabelRes(currentScope))
            activeAccount != null -> activeAccount.displayName.takeIf { it.isNotBlank() } ?: activeAccount.email
            else -> null
        }
    val cdText =
        if (currentAccountLabel != null) {
            stringResource(R.string.inbox_cd_account_switcher_current, currentAccountLabel)
        } else {
            stringResource(R.string.inbox_cd_account_switcher)
        }

    val targetScale =
        when {
            reduceMotion -> 1f
            switcherState.isOpen -> 1.10f
            switcherState.isPressed -> 0.92f
            else -> 1f
        }
    val avatarScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = PureMailMotion.fastSpatialSpec(),
        label = "quick_switch_avatar_scale",
    )
    val ringAlpha by animateFloatAsState(
        targetValue = if (switcherState.isOpen) 1f else 0f,
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "quick_switch_avatar_ring",
    )
    val avatarKey = if (isUnifiedScope) "__unified__" else (activeAccount?.id ?: "__empty__")

    Box(
        modifier =
            modifier
                .size(48.dp)
                .clip(CircleShape)
                .onGloballyPositioned { coords ->
                    switcherState.anchorBoundsInRoot = coords.boundsInRoot()
                }.semantics {
                    role = Role.Button
                    contentDescription = cdText
                    onClick {
                        currentOnOpenMenu()
                        true
                    }
                }.pointerInput(switcherState) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        switcherState.updatePressed(true)

                        val longPressTimeoutMs =
                            minOf(
                                SWITCHER_LONG_PRESS_TIMEOUT_MS,
                                viewConfiguration.longPressTimeoutMillis,
                            )
                        val touchSlop = viewConfiguration.touchSlop
                        var cancelledByDrag = false
                        var openedByPull = false
                        var pointerUp = false
                        var lastPosition = down.position
                        var opened = false

                        try {
                            val quickRelease =
                                withTimeoutOrNull(longPressTimeoutMs) {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id }
                                        if (change == null) {
                                            pointerUp = true
                                            return@withTimeoutOrNull null
                                        }
                                        lastPosition = change.position
                                        if (!change.pressed) {
                                            pointerUp = true
                                            return@withTimeoutOrNull change
                                        }
                                        val delta = change.position - down.position
                                        val isPullDown =
                                            delta.y > touchSlop &&
                                                delta.y >= kotlin.math.abs(delta.x) * 0.7f
                                        if (isPullDown && currentSwitcherEnabled) {
                                            change.consume()
                                            openedByPull = true
                                            return@withTimeoutOrNull null
                                        }
                                        if (delta.y < -touchSlop * 1.5f || kotlin.math.abs(delta.x) > touchSlop * 2f) {
                                            cancelledByDrag = true
                                            return@withTimeoutOrNull null
                                        }
                                        change.consume()
                                    }
                                    null
                                }

                            if (quickRelease != null) {
                                switcherState.updatePressed(false)
                                quickRelease.consume()
                                currentOnOpenMenu()
                                return@awaitEachGesture
                            }

                            if (pointerUp || cancelledByDrag || !currentSwitcherEnabled) {
                                switcherState.updatePressed(false)
                                return@awaitEachGesture
                            }

                            val latest = currentEvent.changes.firstOrNull { it.id == down.id }
                            if (latest != null && !latest.pressed) {
                                switcherState.updatePressed(false)
                                return@awaitEachGesture
                            }
                            if (latest != null) {
                                lastPosition = latest.position
                                latest.consume()
                            }

                            currentHaptics.longPress()
                            val initialPointerInRoot = switcherState.anchorBoundsInRoot.topLeft + lastPosition
                            switcherState.open(initialPointerInRoot)
                            opened = true
                            if (openedByPull &&
                                switcherState.updatePointer(initialPointerInRoot, currentTargets.size) &&
                                switcherState.hoveredIndex != null
                            ) {
                                currentHaptics.segmentTick()
                            }

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                change.consume()
                                val pointerInRoot = switcherState.anchorBoundsInRoot.topLeft + change.position
                                if (switcherState.updatePointer(pointerInRoot, currentTargets.size)) {
                                    if (switcherState.hoveredIndex != null) {
                                        currentHaptics.segmentTick()
                                    }
                                }
                            }
                        } finally {
                            if (opened) {
                                val selectedIndex = switcherState.close()
                                val list = currentTargets
                                if (selectedIndex != null && selectedIndex in list.indices) {
                                    val chosen = list[selectedIndex]
                                    if (chosen.scope != currentScopeState) {
                                        currentHaptics.confirm()
                                        currentOnSelectScope(chosen.scope)
                                    } else {
                                        currentHaptics.segmentTick()
                                    }
                                }
                            } else {
                                switcherState.updatePressed(false)
                            }
                        }
                    }
                },
        contentAlignment = Alignment.Center,
    ) {
        if (switcherEnabled && !switcherState.isOpen) {
            Box(
                modifier =
                    Modifier
                        .size(36.dp)
                        .graphicsLayer {
                            scaleX = avatarScale
                            scaleY = avatarScale
                        }.border(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                            shape = CircleShape,
                        ),
            )
        }
        Box(
            modifier =
                Modifier
                    .size(38.dp)
                    .graphicsLayer {
                        scaleX = avatarScale
                        scaleY = avatarScale
                        alpha = ringAlpha
                    }.border(
                        width = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                        shape = CircleShape,
                    ),
        )
        Box(
            modifier =
                Modifier
                    .size(36.dp)
                    .graphicsLayer {
                        scaleX = avatarScale
                        scaleY = avatarScale
                    },
            contentAlignment = Alignment.Center,
        ) {
            val spatial = PureMailMotion.fastSpatialSpec<Float>()
            val effects = PureMailMotion.fastEffectsSpec<Float>()
            AnimatedContent(
                targetState = avatarKey,
                transitionSpec = {
                    if (reduceMotion) {
                        fadeIn(effects) togetherWith fadeOut(effects)
                    } else {
                        (fadeIn(effects) + scaleIn(spatial, initialScale = 0.80f)) togetherWith
                            (fadeOut(effects) + scaleOut(spatial, targetScale = 0.84f))
                    }
                },
                label = "active_account_avatar_switch",
            ) { key ->
                if (key == "__unified__" && currentTargets.size > 1) {
                    Box(
                        modifier =
                            Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AllInbox,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                } else {
                    AccountAvatar(
                        name = activeAccount?.displayName,
                        email = activeAccount?.email.orEmpty(),
                        size = 32.dp,
                        avatarUrl = activeAccountAvatarUrl,
                        showContactPicture = true,
                    )
                }
            }
            if (switcherEnabled) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.BottomEnd)
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .border(
                                width = 0.75.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                                shape = CircleShape,
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(10.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun QuickAccountSwitcherOverlay(
    state: QuickAccountSwitcherState,
    targets: List<QuickSwitchTarget>,
    currentScope: ThreadScope,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val reduceMotion = LocalReduceMotion.current
    val isLight = MaterialTheme.colorScheme.surface.luminance() >= 0.5f

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .zIndex(50f)
                .onGloballyPositioned { coords ->
                    state.containerOriginInRoot = coords.boundsInRoot().topLeft
                },
    ) {
        // Soft backdrop scrim behind the floating switcher card.
        AnimatedVisibility(
            visible = state.isOpen,
            enter = fadeIn(PureMailMotion.fastEffectsSpec()),
            exit = fadeOut(PureMailMotion.fastEffectsSpec()),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(
                            Color.Black.copy(alpha = if (isLight) 0.14f else 0.36f),
                        ),
            )
        }

        // Compute anchor position relative to this overlay container.
        val anchorGapPx = with(density) { SwitcherAnchorGap.toPx() }
        val edgeMarginPx = with(density) { OpenMailboxSpacing.lg.toPx() }
        val maxCardWidthPx = with(density) { 296.dp.toPx() }

        val topOffsetPx =
            if (state.anchorBoundsInRoot != Rect.Zero) {
                (state.anchorBoundsInRoot.bottom - state.containerOriginInRoot.y + anchorGapPx).roundToInt()
            } else {
                with(density) { 76.dp.toPx() }.roundToInt()
            }

        // Rubber-banded micro-tether following finger overscroll while holding.
        val rawTetherX =
            remember(state.isOpen, state.pointerPositionInRoot, state.cardBoundsInRoot) {
                if (!state.isOpen || state.cardBoundsInRoot == Rect.Zero || reduceMotion) {
                    0f
                } else {
                    val centerX = state.cardBoundsInRoot.center.x
                    val normalized = (state.pointerPositionInRoot.x - centerX) / (maxCardWidthPx * 0.8f)
                    tanh(normalized) * with(density) { 4.dp.toPx() }
                }
            }
        val rawTetherY =
            remember(state.isOpen, state.pointerPositionInRoot, state.cardBoundsInRoot) {
                if (!state.isOpen || state.cardBoundsInRoot == Rect.Zero || reduceMotion) {
                    0f
                } else {
                    val rect = state.cardBoundsInRoot
                    val overscroll =
                        when {
                            state.pointerPositionInRoot.y < rect.top -> state.pointerPositionInRoot.y - rect.top
                            state.pointerPositionInRoot.y > rect.bottom -> state.pointerPositionInRoot.y - rect.bottom
                            else -> 0f
                        }
                    val maxPull = with(density) { 8.dp.toPx() }
                    tanh(overscroll / with(density) { 120.dp.toPx() }) * maxPull
                }
            }
        val tetherX by animateFloatAsState(
            targetValue = rawTetherX,
            animationSpec = PureMailMotion.fastSpatialSpec(),
            label = "quick_switch_tether_x",
        )
        val tetherY by animateFloatAsState(
            targetValue = rawTetherY,
            animationSpec = PureMailMotion.fastSpatialSpec(),
            label = "quick_switch_tether_y",
        )

        val spatial = PureMailMotion.fastSpatialSpec<Float>()
        val effects = PureMailMotion.fastEffectsSpec<Float>()

        AnimatedVisibility(
            visible = state.isOpen && targets.isNotEmpty(),
            enter =
                if (reduceMotion) {
                    fadeIn(effects)
                } else {
                    scaleIn(
                        animationSpec = spatial,
                        initialScale = 0.76f,
                        transformOrigin = TransformOrigin(0.92f, 0f),
                    ) +
                        slideInVertically(
                            animationSpec = PureMailMotion.fastSpatialSpec(),
                            initialOffsetY = { -it / 5 },
                        ) + fadeIn(effects)
                },
            exit =
                if (reduceMotion) {
                    fadeOut(effects)
                } else {
                    scaleOut(
                        animationSpec = spatial,
                        targetScale = 0.88f,
                        transformOrigin = TransformOrigin(0.92f, 0f),
                    ) +
                        slideOutVertically(
                            animationSpec = PureMailMotion.fastSpatialSpec(),
                            targetOffsetY = { -it / 7 },
                        ) + fadeOut(effects)
                },
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .offset { IntOffset(x = -edgeMarginPx.roundToInt(), y = topOffsetPx) },
        ) {
            // Use a non-blocking Box instead of Material3 Surface because Surface installs a
            // pointerInput(Unit) {} modifier that swallows touches on the avatar while the
            // card slides upward during its exit animation.
            val cardColor = thingsFloatingOverlayContainerColor()
            val cardBorder = thingsPaperBorder()
            Box(
                modifier =
                    Modifier
                        .widthIn(min = 248.dp, max = 296.dp)
                        .graphicsLayer {
                            translationX = tetherX
                            translationY = tetherY
                        }.shadow(
                            elevation = if (isLight) 12.dp else 4.dp,
                            shape = SwitcherCardShape,
                            clip = false,
                        ).clip(SwitcherCardShape)
                        .background(cardColor)
                        .then(
                            if (cardBorder != null) {
                                Modifier.border(cardBorder, SwitcherCardShape)
                            } else {
                                Modifier
                            },
                        ).onGloballyPositioned { coords ->
                            state.cardBoundsInRoot = coords.boundsInRoot()
                        },
            ) {
                QuickAccountSwitcherList(
                    targets = targets,
                    currentScope = currentScope,
                    hoveredIndex = state.hoveredIndex,
                    isOpen = state.isOpen,
                )
            }
        }
    }
}

@Composable
private fun QuickAccountSwitcherList(
    targets: List<QuickSwitchTarget>,
    currentScope: ThreadScope,
    hoveredIndex: Int?,
    isOpen: Boolean,
) {
    val density = LocalDensity.current
    val reduceMotion = LocalReduceMotion.current
    val rowHeightPx = with(density) { SwitcherRowHeight.toPx() }
    val rowGapPx = with(density) { SwitcherRowGap.toPx() }
    val rowStepPx = rowHeightPx + rowGapPx

    // Single sliding magnetic highlight pill that materializes on first hover
    // and spring-glides between adjacent items without flying in from 0.
    val pillOffsetY = remember { Animatable(0f) }
    val pillAlpha = remember { Animatable(0f) }
    val pillScale = remember { Animatable(0.95f) }
    var wasHovering by remember { mutableStateOf(false) }

    val spatialSpec = PureMailMotion.fastSpatialSpec<Float>()
    val effectsSpec = PureMailMotion.fastEffectsSpec<Float>()

    LaunchedEffect(hoveredIndex, reduceMotion) {
        if (hoveredIndex == null) {
            wasHovering = false
            launch { pillAlpha.animateTo(0f, effectsSpec) }
            launch { pillScale.animateTo(0.95f, spatialSpec) }
        } else {
            val targetY = hoveredIndex * rowStepPx
            if (!wasHovering || reduceMotion) {
                pillOffsetY.snapTo(targetY)
                wasHovering = true
                launch { pillAlpha.animateTo(1f, effectsSpec) }
                launch { pillScale.animateTo(1f, spatialSpec) }
            } else {
                launch { pillOffsetY.animateTo(targetY, spatialSpec) }
                launch { pillAlpha.animateTo(1f, effectsSpec) }
                launch { pillScale.animateTo(1f, spatialSpec) }
            }
        }
    }

    Box(
        modifier = Modifier.padding(SwitcherCardPadding),
    ) {
        // Sliding magnetic pill backdrop
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(SwitcherRowHeight)
                    .graphicsLayer {
                        translationY = pillOffsetY.value
                        alpha = pillAlpha.value
                        scaleX = pillScale.value
                        scaleY = pillScale.value
                    }.clip(SwitcherItemShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
        )

        Column(
            verticalArrangement = Arrangement.spacedBy(SwitcherRowGap),
        ) {
            targets.forEachIndexed { index, target ->
                QuickAccountSwitcherRow(
                    target = target,
                    index = index,
                    isActive = target.scope == currentScope,
                    isHovered = hoveredIndex == index,
                    isOpen = isOpen,
                )
            }
        }
    }
}

@Composable
private fun QuickAccountSwitcherRow(
    target: QuickSwitchTarget,
    index: Int,
    isActive: Boolean,
    isHovered: Boolean,
    isOpen: Boolean,
) {
    val reduceMotion = LocalReduceMotion.current
    val density = LocalDensity.current

    // Staggered arrival settle for each row
    val enterProgress = remember { Animatable(if (reduceMotion) 1f else 0f) }
    LaunchedEffect(isOpen, reduceMotion) {
        if (isOpen) {
            if (reduceMotion) {
                enterProgress.snapTo(1f)
            } else {
                delay((index * 12L).coerceAtMost(60L))
                enterProgress.animateTo(1f, snap())
            }
        } else {
            enterProgress.snapTo(if (reduceMotion) 1f else 0f)
        }
    }
    val visualEnter by animateFloatAsState(
        targetValue = if (isOpen) enterProgress.value else 0f,
        animationSpec = PureMailMotion.fastSpatialSpec(),
        label = "quick_switch_row_enter_$index",
    )

    val rowScale by animateFloatAsState(
        targetValue = if (isHovered && !reduceMotion) 1.02f else 1f,
        animationSpec = PureMailMotion.fastSpatialSpec(),
        label = "quick_switch_row_scale_$index",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (isHovered && !reduceMotion) 1.08f else 1f,
        animationSpec = PureMailMotion.fastSpatialSpec(),
        label = "quick_switch_icon_scale_$index",
    )

    val titleColor by animateColorAsState(
        targetValue =
            when {
                isHovered -> MaterialTheme.colorScheme.onPrimaryContainer
                isActive -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurface
            },
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "quick_switch_title_color_$index",
    )
    val subtitleColor by animateColorAsState(
        targetValue =
            if (isHovered) {
                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        animationSpec = PureMailMotion.fastEffectsSpec(),
        label = "quick_switch_subtitle_color_$index",
    )
    val slideOffsetPx = with(density) { (-6).dp.toPx() }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(SwitcherRowHeight)
                .graphicsLayer {
                    scaleX = rowScale
                    scaleY = rowScale
                    alpha = if (reduceMotion) 1f else visualEnter.coerceIn(0f, 1f)
                    translationY = if (reduceMotion) 0f else (1f - visualEnter) * slideOffsetPx
                }.clip(SwitcherItemShape)
                .padding(horizontal = OpenMailboxSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier.graphicsLayer {
                    scaleX = iconScale
                    scaleY = iconScale
                },
            contentAlignment = Alignment.Center,
        ) {
            when (target) {
                is QuickSwitchTarget.Unified -> {
                    Box(
                        modifier =
                            Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isHovered) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainer
                                    },
                                ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AllInbox,
                            contentDescription = null,
                            tint = titleColor,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                is QuickSwitchTarget.AccountInbox -> {
                    AccountAvatar(
                        name = target.account.displayName,
                        email = target.account.email,
                        size = 34.dp,
                        avatarUrl = target.avatarUrl,
                        showContactPicture = true,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(OpenMailboxSpacing.md))

        Column(modifier = Modifier.weight(1f)) {
            val title =
                when (target) {
                    is QuickSwitchTarget.Unified -> {
                        stringResource(R.string.drawer_unified_inbox)
                    }

                    is QuickSwitchTarget.AccountInbox -> {
                        target.account.displayName.takeIf { it.isNotBlank() } ?: target.account.email
                    }
                }
            Text(
                text = title,
                style =
                    MaterialTheme.typography.titleSmall.copy(
                        fontWeight = if (isActive || isHovered) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (target is QuickSwitchTarget.AccountInbox && target.account.displayName.isNotBlank()) {
                Text(
                    text = target.account.email,
                    style = MaterialTheme.typography.labelSmall,
                    color = subtitleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(modifier = Modifier.width(OpenMailboxSpacing.sm))

        if (isActive) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint =
                    if (isHovered) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                modifier = Modifier.size(18.dp),
            )
        } else if (target.unreadCount > 0) {
            Text(
                text = if (target.unreadCount > 99) "99+" else target.unreadCount.toString(),
                style =
                    MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                color = subtitleColor,
            )
        }
    }
}
