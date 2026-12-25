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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import kotlinx.coroutines.launch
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

    internal fun ownerFor(entryId: String): RouteViewModelStoreOwner = viewModelStores.getOrPut(entryId) { RouteViewModelStoreOwner() }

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
    }

    fun clearAll() {
        viewModelStores.values.forEach(RouteViewModelStoreOwner::clear)
        viewModelStores.clear()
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
 */
@Composable
internal fun PredictiveBackNavContainer(
    controller: PureMailBackStackController,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (Route) -> Unit,
) {
    val scope = rememberCoroutineScope()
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
            saveableStateHolder.removeState(transition.from.id)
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
        val poppedId = controller.current.id
        controller.commitPredictivePop()
        saveableStateHolder.removeState(poppedId)
        backProgress.snapTo(0f)
        commitProgress.snapTo(0f)
        startTouchY = 0f
        currentTouchY = 0f
        isPredictiveCommitting = false
    }

    val cornerMaxPx = with(density) { 28.dp.toPx() }
    val shadowMaxPx = with(density) { 18.dp.toPx() }
    val edgeGapPx = with(density) { 8.dp.toPx() }
    val maxYShiftPx = with(density) { 24.dp.toPx() }
    val parallaxMaxPx = with(density) { 18.dp.toPx() }

    val predictiveActive = (isPredictiveDragging || isPredictiveCommitting) && previousEntry != null
    val direction = if (swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f

    val isPushTransition = activeTransition is StackTransition.Push
    val underEntry: BackStackEntry? =
        when {
            predictiveActive -> previousEntry
            activeTransition != null -> if (isPushTransition) activeTransition.from else activeTransition.to
            else -> null
        }
    val overEntry: BackStackEntry =
        when {
            predictiveActive -> currentEntry
            activeTransition != null -> if (isPushTransition) activeTransition.to else activeTransition.from
            else -> currentEntry
        }

    val visibleEntries =
        if (underEntry != null && underEntry.id != overEntry.id) {
            listOf(underEntry, overEntry)
        } else {
            listOf(overEntry)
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
            key(entry.id) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .zIndex(if (isUnder) 0f else 1f)
                            .graphicsLayer {
                                if (predictiveActive) {
                                    val p = backProgress.value
                                    val c = commitProgress.value
                                    if (isUnder) {
                                        translationX =
                                            computePredictiveBackUnderTranslationX(
                                                backProgress = p,
                                                commitProgress = c,
                                                direction = direction,
                                                parallaxMaxPx = parallaxMaxPx,
                                                reduceMotion = reduceMotion,
                                            )
                                        scaleX = 1f
                                        scaleY = 1f
                                        translationY = 0f
                                        alpha = 1f
                                        shadowElevation = 0f
                                        clip = false
                                    } else {
                                        val dragScale = 1f - 0.10f * p
                                        val commitScale = 1f - 0.06f * c
                                        val maxHorizontalShift = ((containerWidthPx / 20f) - edgeGapPx).coerceAtLeast(0f)
                                        val dragX = direction * maxHorizontalShift * p
                                        val commitX = direction * (containerWidthPx * 0.18f) * c
                                        val rawY = (currentTouchY - startTouchY) / 20f
                                        val cornerPx = if (reduceMotion) 0f else cornerMaxPx * p

                                        scaleX = if (reduceMotion) 1f else dragScale * commitScale
                                        scaleY = if (reduceMotion) 1f else dragScale * commitScale
                                        translationX = if (reduceMotion) 0f else dragX + commitX
                                        translationY = if (reduceMotion) 0f else rawY.coerceIn(-maxYShiftPx, maxYShiftPx) * p
                                        alpha = if (isPredictiveCommitting) (1f - c).coerceIn(0f, 1f) else 1f
                                        shadowElevation = if (reduceMotion) 0f else shadowMaxPx * p
                                        shape = RoundedCornerShape(cornerPx)
                                        clip = cornerPx > 0.5f
                                    }
                                } else if (activeTransition != null) {
                                    val t = transitionProgress.value
                                    val slideFraction = if (isPushTransition) 1f - t else t
                                    scaleX = 1f
                                    scaleY = 1f
                                    translationY = 0f
                                    shadowElevation = 0f
                                    clip = false
                                    if (isUnder) {
                                        alpha = 1f
                                        translationX = if (reduceMotion) 0f else -parallaxMaxPx * 1.4f * (1f - slideFraction)
                                    } else {
                                        if (reduceMotion) {
                                            translationX = 0f
                                            alpha = if (isPushTransition) t else 1f - t
                                        } else {
                                            translationX = containerWidthPx * slideFraction
                                            alpha = 1f
                                        }
                                    }
                                } else {
                                    scaleX = 1f
                                    scaleY = 1f
                                    translationX = 0f
                                    translationY = 0f
                                    alpha = 1f
                                    shadowElevation = 0f
                                    clip = false
                                }
                            }.background(surfaceColor),
                ) {
                    EntrySlot(entry, controller, saveableStateHolder, content)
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
                                                        backProgress = backProgress.value,
                                                        commitProgress = commitProgress.value,
                                                        reduceMotion = reduceMotion,
                                                    )
                                                }

                                                activeTransition != null && !reduceMotion -> {
                                                    val t = transitionProgress.value
                                                    val slideFraction = if (isPushTransition) 1f - t else t
                                                    0.16f * (1f - slideFraction).coerceIn(0f, 1f)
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
        }
    }
}

@Composable
private fun EntrySlot(
    entry: BackStackEntry,
    controller: PureMailBackStackController,
    saveableStateHolder: androidx.compose.runtime.saveable.SaveableStateHolder,
    content: @Composable (Route) -> Unit,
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
                content(entry.route)
            }
        }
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
