package top.xihale.puremail.navigation

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.enableSavedStateHandles
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.compose.LocalSavedStateRegistryOwner
import kotlinx.coroutines.CancellationException
import top.xihale.puremail.ui.motion.PureMailMotion
import java.util.UUID

@Immutable
internal data class BackStackEntry(
    val id: String = UUID.randomUUID().toString(),
    val route: Route,
)

internal class RouteViewModelStoreOwner :
    ViewModelStoreOwner,
    SavedStateRegistryOwner {
    private var lifecycleRegistry: LifecycleRegistry? = null
    private var savedStateRegistryController: SavedStateRegistryController? = null
    private var savedStateInitialized = false

    override val viewModelStore = ViewModelStore()

    override val lifecycle: Lifecycle
        get() = ensureSavedStateInitialized().let { checkNotNull(lifecycleRegistry) }

    override val savedStateRegistry: SavedStateRegistry
        get() = ensureSavedStateInitialized().savedStateRegistry

    fun ensureSavedStateInitialized(): SavedStateRegistryController {
        val existing = savedStateRegistryController
        if (existing != null && savedStateInitialized) return existing
        val registry = lifecycleRegistry ?: LifecycleRegistry(this).also { lifecycleRegistry = it }
        val controller = existing ?: SavedStateRegistryController.create(this).also { savedStateRegistryController = it }
        if (!savedStateInitialized) {
            savedStateInitialized = true
            controller.performAttach()
            enableSavedStateHandles()
            controller.performRestore(null)
            registry.currentState = Lifecycle.State.CREATED
        }
        return controller
    }

    fun clear() {
        val registry = lifecycleRegistry
        if (registry != null && registry.currentState != Lifecycle.State.DESTROYED) {
            registry.currentState = Lifecycle.State.DESTROYED
        }
        viewModelStore.clear()
    }
}

internal fun Route.isMailboxDetailRoute(): Boolean = this is Route.Thread || this is Route.BurstDigest

@Immutable
internal data class TwoPaneStackLayout(
    val masterEntry: BackStackEntry,
    val detailEntry: BackStackEntry?,
    val previousDetailEntry: BackStackEntry?,
    val rootDetailEntry: BackStackEntry? = previousDetailEntry ?: detailEntry,
    val isDirectMailboxDetail: Boolean = detailEntry != null && previousDetailEntry == null,
)

internal fun resolveTwoPaneStackLayout(
    entries: List<BackStackEntry>,
    isTwoPane: Boolean,
): TwoPaneStackLayout? {
    if (!isTwoPane || entries.isEmpty()) return null
    val mailboxIndex = entries.indexOfLast { it.route is Route.Mailbox }
    if (mailboxIndex < 0) return null
    val aboveMailbox = entries.drop(mailboxIndex + 1)
    if (aboveMailbox.any { !it.route.isMailboxDetailRoute() }) return null
    val detailEntry = aboveMailbox.lastOrNull()
    val previousDetailEntry = aboveMailbox.getOrNull(aboveMailbox.lastIndex - 1)
    return TwoPaneStackLayout(
        masterEntry = entries[mailboxIndex],
        detailEntry = detailEntry,
        previousDetailEntry = previousDetailEntry,
        rootDetailEntry = aboveMailbox.firstOrNull(),
        isDirectMailboxDetail = detailEntry != null && previousDetailEntry == null,
    )
}

internal fun isDirectMailboxDetailEntry(
    entry: BackStackEntry,
    layout: TwoPaneStackLayout,
    detailTransition: StackTransition?,
): Boolean {
    if (detailTransition is StackTransition.Pop && entry.id == detailTransition.from.id) {
        return detailTransition.to.route is Route.Mailbox
    }
    return layout.rootDetailEntry?.id == entry.id
}

internal class PureMailBackStackController(
    initialRoutes: List<Route>,
    private val onStackChanged: (List<Route>) -> Unit = {},
) {
    constructor(
        initialRoute: Route,
        onStackChanged: (List<Route>) -> Unit = {},
    ) : this(
        initialRoutes = listOf(initialRoute),
        onStackChanged = onStackChanged,
    )

    init {
        require(initialRoutes.isNotEmpty()) { "Back stack must contain at least one route." }
    }

    var entries by mutableStateOf(initialRoutes.map { BackStackEntry(route = it) })
        private set

    var lastTransition by mutableStateOf<StackTransition?>(null)
        internal set

    val canPop: Boolean get() = entries.size > 1
    val current: BackStackEntry get() = entries.last()
    val previous: BackStackEntry? get() = entries.getOrNull(entries.lastIndex - 1)

    internal val viewModelStores = mutableMapOf<String, RouteViewModelStoreOwner>()
    private val pendingStateCleanups = mutableListOf<String>()
    internal var releaseVersion by mutableIntStateOf(0)
        private set

    internal fun ownerFor(entryId: String): RouteViewModelStoreOwner = viewModelStores.getOrPut(entryId) { RouteViewModelStoreOwner() }

    internal fun drainReleasedEntryIds(): List<String> {
        if (pendingStateCleanups.isEmpty()) return emptyList()
        val drained = pendingStateCleanups.toList()
        pendingStateCleanups.clear()
        return drained
    }

    private fun notifyStackChanged() {
        onStackChanged(entries.map(BackStackEntry::route))
    }

    fun push(route: Route) {
        val top = entries.lastOrNull()
        if (top != null && top.route == route) return
        val from = top
        val next = BackStackEntry(route = route)
        entries = entries + next
        if (from != null) {
            lastTransition = StackTransition.Push(from = from, to = next)
        }
        notifyStackChanged()
    }

    fun openDetailAboveMailbox(
        detailRoute: Route,
        animate: Boolean = true,
    ) {
        val mailboxIndex = entries.indexOfLast { it.route is Route.Mailbox }
        if (mailboxIndex < 0) {
            push(detailRoute)
            return
        }
        val baseEntries = entries.take(mailboxIndex + 1)
        val removedEntries = entries.drop(mailboxIndex + 1)
        if (removedEntries.size == 1 && removedEntries.first().route == detailRoute) {
            return
        }
        val next = BackStackEntry(route = detailRoute)
        entries = baseEntries + next
        removedEntries.forEach { releaseEntry(it.id) }
        lastTransition =
            if (animate) {
                StackTransition.Push(from = baseEntries.last(), to = next)
            } else {
                null
            }
        notifyStackChanged()
    }

    fun clearDetailAboveMailbox(animate: Boolean = false): Boolean {
        val mailboxIndex = entries.indexOfLast { it.route is Route.Mailbox }
        if (mailboxIndex < 0 || mailboxIndex == entries.lastIndex) return false
        val aboveMailbox = entries.drop(mailboxIndex + 1)
        if (aboveMailbox.any { !it.route.isMailboxDetailRoute() }) return false
        if (animate) {
            return popTo { it is Route.Mailbox }
        }
        entries = entries.take(mailboxIndex + 1)
        aboveMailbox.forEach { releaseEntry(it.id) }
        lastTransition = null
        notifyStackChanged()
        return true
    }

    fun pop() {
        if (entries.size <= 1) return
        val from = entries.last()
        val to = entries[entries.lastIndex - 1]
        entries = entries.dropLast(1)
        lastTransition = StackTransition.Pop(from = from, to = to)
        notifyStackChanged()
    }

    fun popTo(predicate: (Route) -> Boolean): Boolean {
        val targetIndex = entries.indexOfLast { predicate(it.route) }
        if (targetIndex < 0) return false
        if (targetIndex == entries.lastIndex) return true
        val from = entries.last()
        val to = entries[targetIndex]
        val intermediateEntries = entries.subList(targetIndex + 1, entries.lastIndex)
        entries = entries.take(targetIndex + 1)
        intermediateEntries.forEach { releaseEntry(it.id) }
        lastTransition = StackTransition.Pop(from = from, to = to)
        notifyStackChanged()
        return true
    }

    fun commitPredictivePop() {
        if (entries.size <= 1) return
        val popped = entries.last()
        entries = entries.dropLast(1)
        lastTransition = null
        releaseEntry(popped.id)
        notifyStackChanged()
    }

    fun reset(route: Route) {
        val oldIds = entries.map { it.id }
        val fresh = BackStackEntry(route = route)
        entries = listOf(fresh)
        lastTransition = null
        oldIds.forEach(::releaseEntry)
        notifyStackChanged()
    }

    fun releaseEntry(entryId: String) {
        viewModelStores.remove(entryId)?.clear()
        pendingStateCleanups.add(entryId)
        releaseVersion++
    }

    fun clearAll() {
        viewModelStores.values.forEach(RouteViewModelStoreOwner::clear)
        viewModelStores.clear()
        pendingStateCleanups.clear()
    }
}

internal sealed interface StackTransition {
    val from: BackStackEntry
    val to: BackStackEntry

    data class Push(
        override val from: BackStackEntry,
        override val to: BackStackEntry,
    ) : StackTransition

    data class Pop(
        override val from: BackStackEntry,
        override val to: BackStackEntry,
    ) : StackTransition
}

/**
 * Custom single-Activity stack container implementing the exact Material 3 predictive back spec:
 * - Top screen strictly above previous screen (zero z-index inversion, zero bleed-through).
 * - Scales top screen `1.0f -> 0.90f` with `(width / 20) - 8dp` shift away from swipe edge.
 * - Subtle vertical drag follow, dynamic rounded corners (`0dp -> 28dp`), and elevation shadow.
 * - Soft black scrim over the revealed previous screen (`0.22f -> 0f`).
 * - Spring cancel recovery and smooth commit fade-out.
 * - Per-entry `SaveableStateHolder` + `ViewModelStoreOwner`.
 * - Two-pane pairing for `[Route.Mailbox, Route.Thread]` and `[Route.Mailbox, Route.BurstDigest]`
 *   with predictive-back animation scoped to the right detail pane.
 */
@Composable
internal fun PredictiveBackNavContainer(
    controller: PureMailBackStackController,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    isTwoPane: Boolean = false,
    emptyDetailContent: @Composable () -> Unit = {},
    content: @Composable (route: Route, isInTwoPaneDetail: Boolean, twoPaneDetailPane: (@Composable () -> Unit)?) -> Unit,
) {
    val density = LocalDensity.current
    val saveableStateHolder = rememberSaveableStateHolder()
    val surfaceColor = MaterialTheme.colorScheme.surface

    var containerWidthPx by remember { mutableFloatStateOf(0f) }

    // Predictive back gesture state
    val backProgress = remember { Animatable(0f) }
    val commitProgress = remember { Animatable(0f) }
    var isPredictiveDragging by remember { mutableStateOf(false) }
    var isPredictiveCommitting by remember { mutableStateOf(false) }
    var swipeEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    var startTouchY by remember { mutableFloatStateOf(0f) }
    var currentTouchY by remember { mutableFloatStateOf(0f) }

    androidx.compose.runtime.LaunchedEffect(controller.releaseVersion) {
        controller.drainReleasedEntryIds().forEach { releasedId ->
            saveableStateHolder.removeState(releasedId)
        }
    }

    // Tap/push transition state: keyed by activeTransition so Frame 1 ALWAYS starts at 0f
    // (avoids the 1-frame flash where LaunchedEffect hasn't snapped Animatable from 1f to 0f yet).
    val activeTransition = controller.lastTransition
    val transitionProgress = remember(activeTransition) { Animatable(0f) }

    androidx.compose.runtime.LaunchedEffect(activeTransition, reduceMotion) {
        val transition = activeTransition ?: return@LaunchedEffect
        if (reduceMotion) {
            transitionProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(PureMailMotion.ReducedMotionFadeDurationMs),
            )
        } else {
            transitionProgress.animateTo(
                targetValue = 1f,
                animationSpec =
                    spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
            )
        }
        if (transition is StackTransition.Pop) {
            controller.releaseEntry(transition.from.id)
        }
        if (controller.lastTransition === transition) {
            controller.lastTransition = null
        }
    }

    val currentEntry = controller.current
    val previousEntry = controller.previous
    val currentReduceMotion by rememberUpdatedState(reduceMotion)

    PredictiveBackHandler(enabled = controller.canPop && !isPredictiveCommitting) { progress ->
        val edge =
            try {
                isPredictiveDragging = true
                commitProgress.snapTo(0f)
                var capturedStartY = false
                var lastEdge = BackEventCompat.EDGE_LEFT
                progress.collect { backEvent ->
                    lastEdge = backEvent.swipeEdge
                    swipeEdge = backEvent.swipeEdge
                    if (!capturedStartY) {
                        startTouchY = backEvent.touchY
                        capturedStartY = true
                    }
                    currentTouchY = backEvent.touchY
                    backProgress.snapTo(backEvent.progress.coerceIn(0f, 1f))
                }
                lastEdge
            } catch (_: CancellationException) {
                if (currentReduceMotion) {
                    backProgress.snapTo(0f)
                } else {
                    backProgress.animateTo(
                        targetValue = 0f,
                        animationSpec =
                            spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMedium,
                            ),
                    )
                }
                isPredictiveDragging = false
                startTouchY = 0f
                currentTouchY = 0f
                return@PredictiveBackHandler
            }

        // Gesture committed!
        swipeEdge = edge
        isPredictiveDragging = false
        isPredictiveCommitting = true
        if (currentReduceMotion) {
            commitProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(PureMailMotion.ReducedMotionFadeDurationMs),
            )
        } else {
            commitProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 190, easing = FastOutSlowInEasing),
            )
        }
        controller.commitPredictivePop()
        backProgress.snapTo(0f)
        commitProgress.snapTo(0f)
        startTouchY = 0f
        currentTouchY = 0f
        isPredictiveCommitting = false
    }

    val motionMetrics =
        remember(density) {
            with(density) {
                TransitionMotionMetrics(
                    cornerMaxPx = 28.dp.toPx(),
                    shadowMaxPx = 18.dp.toPx(),
                    edgeGapPx = 8.dp.toPx(),
                    maxYShiftPx = 24.dp.toPx(),
                    parallaxMaxPx = 18.dp.toPx(),
                )
            }
        }

    val predictiveActive = (isPredictiveDragging || isPredictiveCommitting) && previousEntry != null
    val direction = if (swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f

    val topTwoPane = resolveTwoPaneStackLayout(controller.entries, isTwoPane)
    val underEntriesForOverlay =
        when {
            predictiveActive -> controller.entries.dropLast(1)
            activeTransition is StackTransition.Push -> controller.entries.dropLast(1)
            activeTransition is StackTransition.Pop -> controller.entries
            else -> emptyList()
        }
    val underTwoPane = resolveTwoPaneStackLayout(underEntriesForOverlay, isTwoPane)

    val isOverlayPop =
        isTwoPane &&
            activeTransition is StackTransition.Pop &&
            !activeTransition.from.route.isMailboxDetailRoute() &&
            topTwoPane != null
    val isTwoPaneDetailPredictive =
        isTwoPane && predictiveActive && topTwoPane?.detailEntry != null
    val isTwoPaneDetailTransition =
        isTwoPane &&
            !predictiveActive &&
            activeTransition != null &&
            topTwoPane != null &&
            !isOverlayPop &&
            (
                (activeTransition is StackTransition.Pop && activeTransition.from.route.isMailboxDetailRoute()) ||
                    (activeTransition is StackTransition.Push && activeTransition.to.route.isMailboxDetailRoute())
            )

    val outerPredictiveActive = predictiveActive && !isTwoPaneDetailPredictive
    val outerActiveTransition = if (isTwoPaneDetailTransition) null else activeTransition
    val isOuterPushTransition = outerActiveTransition is StackTransition.Push

    val underEntry: BackStackEntry? =
        when {
            outerPredictiveActive -> {
                underTwoPane?.masterEntry ?: previousEntry
            }

            outerActiveTransition != null -> {
                if (isOuterPushTransition) {
                    underTwoPane?.masterEntry ?: outerActiveTransition.from
                } else {
                    topTwoPane?.masterEntry ?: outerActiveTransition.to
                }
            }

            else -> {
                null
            }
        }
    val overEntry: BackStackEntry =
        when {
            outerPredictiveActive -> {
                currentEntry
            }

            outerActiveTransition != null -> {
                if (isOuterPushTransition) {
                    outerActiveTransition.to
                } else {
                    outerActiveTransition.from
                }
            }

            else -> {
                topTwoPane?.masterEntry ?: currentEntry
            }
        }

    val visibleEntries =
        if (underEntry != null && underEntry.id != overEntry.id) {
            listOf(underEntry, overEntry)
        } else {
            listOf(overEntry)
        }

    val activeTwoPaneLayout =
        when {
            topTwoPane != null -> topTwoPane
            underTwoPane != null -> underTwoPane
            else -> null
        }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(surfaceColor)
                .onSizeChanged { containerWidthPx = it.width.toFloat() },
    ) {
        // Render visible entries in a single keyed list (no `when` branch switching) so
        // EntrySlot & WebView subtrees are never torn down when transitions start or finish.
        visibleEntries.forEach { entry ->
            val isUnder = underEntry != null && entry.id == underEntry.id
            val pairedTwoPane = activeTwoPaneLayout?.takeIf { it.masterEntry.id == entry.id }
            val detailPaneComposable: (@Composable () -> Unit)? =
                pairedTwoPane?.let { layout ->
                    {
                        TwoPaneDetailSlot(
                            layout = layout,
                            controller = controller,
                            saveableStateHolder = saveableStateHolder,
                            surfaceColor = surfaceColor,
                            reduceMotion = reduceMotion,
                            predictiveActive = isTwoPaneDetailPredictive,
                            isPredictiveCommitting = isPredictiveCommitting,
                            backProgress = { backProgress.value },
                            commitProgress = { commitProgress.value },
                            direction = direction,
                            startTouchY = startTouchY,
                            currentTouchY = currentTouchY,
                            detailTransition = if (isTwoPaneDetailTransition) activeTransition else null,
                            detailTransitionProgress = { transitionProgress.value },
                            motionMetrics = motionMetrics,
                            emptyDetailContent = emptyDetailContent,
                            content = content,
                        )
                    }
                }
            key(entry.id) {
                TransitionEntryLayer(
                    entry = entry,
                    controller = controller,
                    saveableStateHolder = saveableStateHolder,
                    surfaceColor = surfaceColor,
                    containerWidthPx = containerWidthPx,
                    isUnder = isUnder,
                    reduceMotion = reduceMotion,
                    predictiveActive = outerPredictiveActive,
                    isPredictiveCommitting = isPredictiveCommitting,
                    backProgress = { backProgress.value },
                    commitProgress = { commitProgress.value },
                    direction = direction,
                    startTouchY = startTouchY,
                    currentTouchY = currentTouchY,
                    hasActiveTransition = outerActiveTransition != null,
                    isPushTransition = isOuterPushTransition,
                    transitionProgress = { transitionProgress.value },
                    motionMetrics = motionMetrics,
                    isInTwoPaneDetail = false,
                    twoPaneDetailPane = detailPaneComposable,
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun TwoPaneDetailSlot(
    layout: TwoPaneStackLayout,
    controller: PureMailBackStackController,
    saveableStateHolder: androidx.compose.runtime.saveable.SaveableStateHolder,
    surfaceColor: Color,
    reduceMotion: Boolean,
    predictiveActive: Boolean,
    isPredictiveCommitting: Boolean,
    backProgress: () -> Float,
    commitProgress: () -> Float,
    direction: Float,
    startTouchY: Float,
    currentTouchY: Float,
    detailTransition: StackTransition?,
    detailTransitionProgress: () -> Float,
    motionMetrics: TransitionMotionMetrics,
    emptyDetailContent: @Composable () -> Unit,
    content: @Composable (route: Route, isInTwoPaneDetail: Boolean, twoPaneDetailPane: (@Composable () -> Unit)?) -> Unit,
) {
    var detailWidthPx by remember { mutableFloatStateOf(0f) }
    val isDetailPush = detailTransition is StackTransition.Push
    val underDetailEntry: BackStackEntry? =
        when {
            predictiveActive -> {
                layout.previousDetailEntry
            }

            detailTransition != null -> {
                if (isDetailPush) {
                    detailTransition.from.takeIf { it.route.isMailboxDetailRoute() }
                } else {
                    detailTransition.to.takeIf { it.route.isMailboxDetailRoute() }
                }
            }

            else -> {
                null
            }
        }
    val overDetailEntry: BackStackEntry? =
        when {
            predictiveActive -> {
                layout.detailEntry
            }

            detailTransition != null -> {
                if (isDetailPush) {
                    detailTransition.to
                } else {
                    detailTransition.from
                }
            }

            else -> {
                layout.detailEntry
            }
        }

    val showEmptyUnder =
        overDetailEntry == null ||
            ((predictiveActive || detailTransition != null) && underDetailEntry == null)

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(surfaceColor)
                .onSizeChanged { detailWidthPx = it.width.toFloat() },
    ) {
        if (showEmptyUnder) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .zIndex(0f),
            ) {
                emptyDetailContent()
            }
        }

        val visibleDetailEntries =
            buildList {
                if (underDetailEntry != null && underDetailEntry.id != overDetailEntry?.id) {
                    add(underDetailEntry)
                }
                if (overDetailEntry != null) {
                    add(overDetailEntry)
                }
            }

        visibleDetailEntries.forEach { detailEntry ->
            val isUnder = underDetailEntry != null && detailEntry.id == underDetailEntry.id
            val isDirectDetail = isDirectMailboxDetailEntry(detailEntry, layout, detailTransition)
            key(detailEntry.id) {
                TransitionEntryLayer(
                    entry = detailEntry,
                    controller = controller,
                    saveableStateHolder = saveableStateHolder,
                    surfaceColor = surfaceColor,
                    containerWidthPx = detailWidthPx,
                    isUnder = isUnder,
                    reduceMotion = reduceMotion,
                    predictiveActive = predictiveActive,
                    isPredictiveCommitting = isPredictiveCommitting,
                    backProgress = backProgress,
                    commitProgress = commitProgress,
                    direction = direction,
                    startTouchY = startTouchY,
                    currentTouchY = currentTouchY,
                    hasActiveTransition = detailTransition != null,
                    isPushTransition = isDetailPush,
                    transitionProgress = detailTransitionProgress,
                    motionMetrics = motionMetrics,
                    isInTwoPaneDetail = isDirectDetail,
                    twoPaneDetailPane = null,
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun TransitionEntryLayer(
    entry: BackStackEntry,
    controller: PureMailBackStackController,
    saveableStateHolder: androidx.compose.runtime.saveable.SaveableStateHolder,
    surfaceColor: Color,
    containerWidthPx: Float,
    isUnder: Boolean,
    reduceMotion: Boolean,
    predictiveActive: Boolean,
    isPredictiveCommitting: Boolean,
    backProgress: () -> Float,
    commitProgress: () -> Float,
    direction: Float,
    startTouchY: Float,
    currentTouchY: Float,
    hasActiveTransition: Boolean,
    isPushTransition: Boolean,
    transitionProgress: () -> Float,
    motionMetrics: TransitionMotionMetrics,
    isInTwoPaneDetail: Boolean,
    twoPaneDetailPane: (@Composable () -> Unit)?,
    content: @Composable (route: Route, isInTwoPaneDetail: Boolean, twoPaneDetailPane: (@Composable () -> Unit)?) -> Unit,
) {
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .zIndex(if (isUnder) 0f else 1f)
                .graphicsLayer {
                    val transform =
                        when {
                            predictiveActive -> {
                                computeTransitionLayerTransform(
                                    isUnder = isUnder,
                                    predictiveActive = true,
                                    isPredictiveCommitting = isPredictiveCommitting,
                                    hasActiveTransition = false,
                                    isPushTransition = false,
                                    backProgress = backProgress(),
                                    commitProgress = commitProgress(),
                                    transitionProgress = 0f,
                                    direction = direction,
                                    containerWidthPx = containerWidthPx,
                                    startTouchY = startTouchY,
                                    currentTouchY = currentTouchY,
                                    metrics = motionMetrics,
                                    reduceMotion = reduceMotion,
                                )
                            }

                            hasActiveTransition -> {
                                computeStackTransitionTransform(
                                    progress = transitionProgress(),
                                    isPush = isPushTransition,
                                    isUnder = isUnder,
                                    containerWidthPx = containerWidthPx,
                                    parallaxMaxPx = motionMetrics.parallaxMaxPx,
                                    reduceMotion = reduceMotion,
                                )
                            }

                            else -> {
                                TransitionLayerTransform.Identity
                            }
                        }
                    scaleX = transform.scaleX
                    scaleY = transform.scaleY
                    translationX = transform.translationX
                    translationY = transform.translationY
                    alpha = transform.alpha
                    shadowElevation = transform.shadowElevation
                    shape =
                        if (transform.cornerRadiusPx > 0f) {
                            RoundedCornerShape(transform.cornerRadiusPx)
                        } else {
                            RectangleShape
                        }
                    clip = transform.clip
                }.background(surfaceColor),
    ) {
        EntrySlot(
            entry = entry,
            controller = controller,
            saveableStateHolder = saveableStateHolder,
            isInTwoPaneDetail = isInTwoPaneDetail,
            twoPaneDetailPane = twoPaneDetailPane,
            content = content,
        )
        if (isUnder) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha =
                                when {
                                    predictiveActive -> {
                                        computePredictiveBackUnderScrimAlpha(
                                            backProgress = backProgress(),
                                            commitProgress = commitProgress(),
                                            reduceMotion = reduceMotion,
                                        )
                                    }

                                    hasActiveTransition -> {
                                        computeStackTransitionUnderScrimAlpha(
                                            progress = transitionProgress(),
                                            isPush = isPushTransition,
                                            reduceMotion = reduceMotion,
                                        )
                                    }

                                    else -> {
                                        0f
                                    }
                                }
                        }.background(Color.Black),
            )
        }
    }
}

@Composable
private fun EntrySlot(
    entry: BackStackEntry,
    controller: PureMailBackStackController,
    saveableStateHolder: androidx.compose.runtime.saveable.SaveableStateHolder,
    isInTwoPaneDetail: Boolean,
    twoPaneDetailPane: (@Composable () -> Unit)?,
    content: @Composable (route: Route, isInTwoPaneDetail: Boolean, twoPaneDetailPane: (@Composable () -> Unit)?) -> Unit,
) {
    key(entry.id) {
        val owner =
            remember(entry.id) {
                controller.ownerFor(entry.id).apply {
                    ensureSavedStateInitialized()
                }
            }
        saveableStateHolder.SaveableStateProvider(key = entry.id) {
            CompositionLocalProvider(
                LocalViewModelStoreOwner provides owner,
                LocalSavedStateRegistryOwner provides owner,
            ) {
                content(entry.route, isInTwoPaneDetail, twoPaneDetailPane)
            }
        }
    }
}

@Immutable
internal data class TransitionMotionMetrics(
    val cornerMaxPx: Float,
    val shadowMaxPx: Float,
    val edgeGapPx: Float,
    val maxYShiftPx: Float,
    val parallaxMaxPx: Float,
)

@Immutable
internal data class TransitionLayerTransform(
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val translationX: Float = 0f,
    val translationY: Float = 0f,
    val alpha: Float = 1f,
    val shadowElevation: Float = 0f,
    val cornerRadiusPx: Float = 0f,
    val clip: Boolean = false,
) {
    companion object {
        val Identity = TransitionLayerTransform()
    }
}

internal fun computePredictiveBackOverTransform(
    backProgress: Float,
    commitProgress: Float,
    isPredictiveCommitting: Boolean,
    direction: Float,
    containerWidthPx: Float,
    startTouchY: Float,
    currentTouchY: Float,
    metrics: TransitionMotionMetrics,
    reduceMotion: Boolean,
): TransitionLayerTransform {
    val dragScale = 1f - 0.10f * backProgress
    val commitScale = 1f - 0.06f * commitProgress
    val maxHorizontalShift = ((containerWidthPx / 20f) - metrics.edgeGapPx).coerceAtLeast(0f)
    val dragX = direction * maxHorizontalShift * backProgress
    val commitX = direction * (containerWidthPx * 0.18f) * commitProgress
    val rawY = (currentTouchY - startTouchY) / 20f
    val cornerPx = if (reduceMotion) 0f else metrics.cornerMaxPx * backProgress
    val scale = if (reduceMotion) 1f else dragScale * commitScale

    return TransitionLayerTransform(
        scaleX = scale,
        scaleY = scale,
        translationX = if (reduceMotion) 0f else dragX + commitX,
        translationY = if (reduceMotion) 0f else rawY.coerceIn(-metrics.maxYShiftPx, metrics.maxYShiftPx) * backProgress,
        alpha = if (isPredictiveCommitting) (1f - commitProgress).coerceIn(0f, 1f) else 1f,
        shadowElevation = if (reduceMotion) 0f else metrics.shadowMaxPx * backProgress,
        cornerRadiusPx = cornerPx,
        clip = cornerPx > 0.5f,
    )
}

internal fun computeStackTransitionTransform(
    progress: Float,
    isPush: Boolean,
    isUnder: Boolean,
    containerWidthPx: Float,
    parallaxMaxPx: Float,
    reduceMotion: Boolean,
): TransitionLayerTransform {
    val slideFraction = if (isPush) 1f - progress else progress
    return if (isUnder) {
        TransitionLayerTransform(
            translationX = if (reduceMotion) 0f else -parallaxMaxPx * 1.4f * (1f - slideFraction),
        )
    } else if (reduceMotion) {
        TransitionLayerTransform(
            alpha = if (isPush) progress else 1f - progress,
        )
    } else {
        TransitionLayerTransform(
            translationX = containerWidthPx * slideFraction,
        )
    }
}

internal fun computeTransitionLayerTransform(
    isUnder: Boolean,
    predictiveActive: Boolean,
    isPredictiveCommitting: Boolean,
    hasActiveTransition: Boolean,
    isPushTransition: Boolean,
    backProgress: Float,
    commitProgress: Float,
    transitionProgress: Float,
    direction: Float,
    containerWidthPx: Float,
    startTouchY: Float,
    currentTouchY: Float,
    metrics: TransitionMotionMetrics,
    reduceMotion: Boolean,
): TransitionLayerTransform =
    when {
        predictiveActive -> {
            if (isUnder) {
                TransitionLayerTransform(
                    translationX =
                        computePredictiveBackUnderTranslationX(
                            backProgress = backProgress,
                            commitProgress = commitProgress,
                            direction = direction,
                            parallaxMaxPx = metrics.parallaxMaxPx,
                            reduceMotion = reduceMotion,
                        ),
                )
            } else {
                computePredictiveBackOverTransform(
                    backProgress = backProgress,
                    commitProgress = commitProgress,
                    isPredictiveCommitting = isPredictiveCommitting,
                    direction = direction,
                    containerWidthPx = containerWidthPx,
                    startTouchY = startTouchY,
                    currentTouchY = currentTouchY,
                    metrics = metrics,
                    reduceMotion = reduceMotion,
                )
            }
        }

        hasActiveTransition -> {
            computeStackTransitionTransform(
                progress = transitionProgress,
                isPush = isPushTransition,
                isUnder = isUnder,
                containerWidthPx = containerWidthPx,
                parallaxMaxPx = metrics.parallaxMaxPx,
                reduceMotion = reduceMotion,
            )
        }

        else -> {
            TransitionLayerTransform.Identity
        }
    }

internal fun computeStackTransitionUnderScrimAlpha(
    progress: Float,
    isPush: Boolean,
    reduceMotion: Boolean,
): Float {
    if (reduceMotion) return 0f
    val slideFraction = if (isPush) 1f - progress else progress
    return 0.16f * (1f - slideFraction).coerceIn(0f, 1f)
}

internal fun computeUnderEntryScrimAlpha(
    predictiveActive: Boolean,
    hasActiveTransition: Boolean,
    isPushTransition: Boolean,
    backProgress: Float,
    commitProgress: Float,
    transitionProgress: Float,
    reduceMotion: Boolean,
): Float =
    when {
        predictiveActive -> {
            computePredictiveBackUnderScrimAlpha(
                backProgress = backProgress,
                commitProgress = commitProgress,
                reduceMotion = reduceMotion,
            )
        }

        hasActiveTransition -> {
            computeStackTransitionUnderScrimAlpha(
                progress = transitionProgress,
                isPush = isPushTransition,
                reduceMotion = reduceMotion,
            )
        }

        else -> {
            0f
        }
    }

internal fun computePredictiveBackUnderTranslationX(
    backProgress: Float,
    commitProgress: Float,
    direction: Float,
    parallaxMaxPx: Float,
    reduceMotion: Boolean,
): Float {
    if (reduceMotion) return 0f
    val revealAlpha = ((1f - backProgress) * (1f - commitProgress)).coerceIn(0f, 1f)
    return -direction * parallaxMaxPx * revealAlpha
}

internal fun computePredictiveBackUnderScrimAlpha(
    backProgress: Float,
    commitProgress: Float,
    reduceMotion: Boolean,
): Float {
    if (reduceMotion) return 0f
    val revealAlpha = ((1f - backProgress) * (1f - commitProgress)).coerceIn(0f, 1f)
    return 0.24f * revealAlpha
}
