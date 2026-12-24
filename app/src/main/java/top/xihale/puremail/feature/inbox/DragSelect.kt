package top.xihale.puremail.feature.inbox

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive
import top.xihale.puremail.core.InboxListItem
import top.xihale.puremail.ui.haptics.PureMailHaptics
import kotlin.math.abs

internal fun itemThreadKeys(item: InboxListItem): List<String> =
    when (item) {
        is InboxListItem.SingleThread -> listOf(item.thread.key)
        is InboxListItem.BurstBundle -> item.threads.map { it.key }
    }

internal fun isItemFullySelected(
    item: InboxListItem,
    selectedKeys: Set<String>,
): Boolean =
    when (item) {
        is InboxListItem.SingleThread -> {
            item.thread.key in selectedKeys
        }

        is InboxListItem.BurstBundle -> {
            item.threads.isNotEmpty() && item.threads.all { it.key in selectedKeys }
        }
    }

internal fun computeDragSelectionKeys(
    initialSelected: Set<String>,
    items: List<InboxListItem>,
    startIndex: Int,
    endIndex: Int,
    selectMode: Boolean,
): Set<String> {
    if (items.isEmpty()) return initialSelected
    val clampedStart = startIndex.coerceIn(0, items.lastIndex)
    val clampedEnd = endIndex.coerceIn(0, items.lastIndex)
    val rangeStart = minOf(clampedStart, clampedEnd)
    val rangeEnd = maxOf(clampedStart, clampedEnd)

    val result = initialSelected.toMutableSet()
    for (i in rangeStart..rangeEnd) {
        val keys = itemThreadKeys(items[i])
        if (keys.isEmpty()) continue
        if (selectMode) {
            result.addAll(keys)
        } else {
            result.removeAll(keys.toSet())
        }
    }
    return result
}

internal fun findContentItemIndexAtY(
    visibleItems: List<LazyListItemInfo>,
    itemCount: Int,
    pointerY: Float,
): Int? {
    if (itemCount <= 0 || visibleItems.isEmpty()) return null
    val contentItems = visibleItems.filter { it.index in 0 until itemCount }
    if (contentItems.isEmpty()) return null

    contentItems
        .firstOrNull { info ->
            pointerY >= info.offset && pointerY < info.offset + info.size
        }?.let { return it.index }

    val first = contentItems.first()
    if (pointerY < first.offset) return first.index
    val last = contentItems.last()
    if (pointerY >= last.offset + last.size) return last.index

    return contentItems
        .minByOrNull { info ->
            val center = info.offset + info.size / 2f
            abs(pointerY - center)
        }?.index
}

internal fun computeAutoScrollSpeedPx(
    pointerY: Float,
    viewportHeight: Float,
    edgeThresholdPx: Float,
    maxSpeedPx: Float,
): Float {
    if (viewportHeight <= 0f || edgeThresholdPx <= 0f || maxSpeedPx <= 0f) return 0f
    return when {
        pointerY < edgeThresholdPx -> {
            val fraction = ((edgeThresholdPx - pointerY) / edgeThresholdPx).coerceIn(0f, 1f)
            -maxSpeedPx * fraction
        }

        pointerY > viewportHeight - edgeThresholdPx -> {
            val fraction = ((pointerY - (viewportHeight - edgeThresholdPx)) / edgeThresholdPx).coerceIn(0f, 1f)
            maxSpeedPx * fraction
        }

        else -> {
            0f
        }
    }
}

/**
 * Enables press-hold-drag-release multi-selection on a [LazyColumn] while already in
 * selection mode.
 *
 * - Inactive outside selection mode (returns immediately on down without consuming).
 * - Preserves normal tap-to-toggle and fast scrolling inside selection mode.
 * - Anchor item determines whether the drag selects or deselects the swept range.
 * - Auto-scrolls smoothly when the pointer approaches the top or bottom viewport edge.
 */
@Composable
internal fun Modifier.dragToSelect(
    listState: LazyListState,
    items: List<InboxListItem>,
    selectedKeys: Set<String>,
    isSelectionMode: Boolean,
    haptics: PureMailHaptics,
    onSelectionChange: (Set<String>) -> Unit,
): Modifier {
    val currentItems by rememberUpdatedState(items)
    val currentSelectedKeys by rememberUpdatedState(selectedKeys)
    val currentIsSelectionMode by rememberUpdatedState(isSelectionMode)
    val currentHaptics by rememberUpdatedState(haptics)
    val currentOnSelectionChange by rememberUpdatedState(onSelectionChange)

    val density = LocalDensity.current
    val edgeThresholdPx = with(density) { 64.dp.toPx() }
    val maxScrollSpeedPx = with(density) { 18.dp.toPx() }

    var isDragging by remember { mutableStateOf(false) }
    var dragStartIndex by remember { mutableStateOf<Int?>(null) }
    var lastTargetIndex by remember { mutableStateOf<Int?>(null) }
    var dragSelectMode by remember { mutableStateOf(true) }
    var initialSelectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var currentPointerY by remember { mutableFloatStateOf(0f) }

    fun applyDragRange(targetIndex: Int) {
        val startIndex = dragStartIndex ?: return
        if (targetIndex == lastTargetIndex) return
        lastTargetIndex = targetIndex
        val updated =
            computeDragSelectionKeys(
                initialSelected = initialSelectedKeys,
                items = currentItems,
                startIndex = startIndex,
                endIndex = targetIndex,
                selectMode = dragSelectMode,
            )
        currentOnSelectionChange(updated)
        currentHaptics.segmentTick()
    }

    LaunchedEffect(isDragging) {
        if (!isDragging) return@LaunchedEffect
        while (isActive && isDragging) {
            withFrameNanos { }
            val viewportHeight =
                listState.layoutInfo.viewportSize.height
                    .toFloat()
            val speed =
                computeAutoScrollSpeedPx(
                    pointerY = currentPointerY,
                    viewportHeight = viewportHeight,
                    edgeThresholdPx = edgeThresholdPx,
                    maxSpeedPx = maxScrollSpeedPx,
                )
            if (speed != 0f) {
                val scrolled = listState.scrollBy(speed)
                if (scrolled != 0f) {
                    val targetIndex =
                        findContentItemIndexAtY(
                            visibleItems = listState.layoutInfo.visibleItemsInfo,
                            itemCount = currentItems.size,
                            pointerY = currentPointerY,
                        )
                    if (targetIndex != null) {
                        applyDragRange(targetIndex)
                    }
                }
            }
        }
    }

    return this.pointerInput(listState) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!currentIsSelectionMode) return@awaitEachGesture

            val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            val itemsSnapshot = currentItems
            val startIndex =
                findContentItemIndexAtY(
                    visibleItems = listState.layoutInfo.visibleItemsInfo,
                    itemCount = itemsSnapshot.size,
                    pointerY = longPress.position.y,
                ) ?: return@awaitEachGesture

            val anchorItem = itemsSnapshot.getOrNull(startIndex) ?: return@awaitEachGesture
            val snapshotSelected = currentSelectedKeys
            val selectMode = !isItemFullySelected(anchorItem, snapshotSelected)

            initialSelectedKeys = snapshotSelected
            dragStartIndex = startIndex
            lastTargetIndex = startIndex
            dragSelectMode = selectMode
            currentPointerY = longPress.position.y
            isDragging = true

            currentHaptics.longPress()
            currentOnSelectionChange(
                computeDragSelectionKeys(
                    initialSelected = snapshotSelected,
                    items = itemsSnapshot,
                    startIndex = startIndex,
                    endIndex = startIndex,
                    selectMode = selectMode,
                ),
            )

            longPress.consume()

            var completedNormally = false
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == longPress.id }
                    if (change == null || !change.pressed) {
                        completedNormally = true
                        break
                    }
                    if (change.positionChanged()) {
                        change.consume()
                        currentPointerY = change.position.y
                        val targetIndex =
                            findContentItemIndexAtY(
                                visibleItems = listState.layoutInfo.visibleItemsInfo,
                                itemCount = currentItems.size,
                                pointerY = currentPointerY,
                            )
                        if (targetIndex != null) {
                            applyDragRange(targetIndex)
                        }
                    }
                }
            } finally {
                if (!completedNormally) {
                    currentOnSelectionChange(initialSelectedKeys)
                }
                isDragging = false
                dragStartIndex = null
                lastTargetIndex = null
                initialSelectedKeys = emptySet()
            }
        }
    }
}
