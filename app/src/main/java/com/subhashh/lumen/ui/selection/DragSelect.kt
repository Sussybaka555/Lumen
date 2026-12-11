package com.subhashh.lumen.ui.selection

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import com.subhashh.lumen.ui.components.onSecondaryClick
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/**
 * Long-press a cell to select it, then keep the finger down and drag to select the whole range
 * from there, Google Photos-style. Long-pressing an already selected cell drags to deselect
 * instead. Near the top or bottom edge the grid scrolls on its own so a range can span screens.
 *
 * @param ids item ids in grid order; null for cells that can't be selected (headers, tiles)
 * @param edgeTop / [edgeBottom] distance from the grid's edges, px, where auto-scroll kicks in
 *   (covers the header and the bottom bar, which sit over the grid)
 */
@Composable
fun <T : Any> Modifier.dragToSelect(
    gridState: LazyGridState,
    ids: () -> List<T?>,
    selection: () -> Set<T>,
    onSelectionChange: (Set<T>) -> Unit,
    onStart: () -> Unit,
    /** Gesture over (lift or cancel). Children see the lift first, so they can tell a long-press's release from a tap. */
    onEnd: () -> Unit,
    edgeTop: Float,
    edgeBottom: Float,
): Modifier {
    // The gesture outlives recompositions: read the latest list and callbacks, or a library that
    // changed since (a new photo) maps the finger to a stale list and long-press does nothing.
    val ids by rememberUpdatedState(ids)
    val selection by rememberUpdatedState(selection)
    val onSelectionChange by rememberUpdatedState(onSelectionChange)
    val onStart by rememberUpdatedState(onStart)
    val onEnd by rememberUpdatedState(onEnd)
    val edgeTop by rememberUpdatedState(edgeTop)
    val edgeBottom by rememberUpdatedState(edgeBottom)
    val menuAt by rememberUpdatedState(com.subhashh.lumen.ui.components.LocalSelectionMenuAt.current)
    // A mouse drag draws a box; what it touches is selected (Shift: added to what was).
    val band = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    val bandColor = com.subhashh.lumen.ui.theme.Lumen.colors.accent
    val coordinates = androidx.compose.runtime.remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    // A right-click selects the cell under it (only it, unless it's already part of the
    // selection) and opens the selection's menu there, as a desktop file manager does.
    return onGloballyPositioned { coordinates[0] = it }.onSecondaryClick({ coordinates[0] }) { local, root ->
        val index = gridState.itemIndexAt(local) ?: return@onSecondaryClick
        val id = ids().getOrNull(index) ?: return@onSecondaryClick
        val now = selection()
        onSelectionChange(if (id in now) now else setOf(id))
        menuAt?.invoke(root)
    }.drawWithContent {
        drawContent()
        val box = band.value ?: return@drawWithContent
        drawRect(bandColor.copy(alpha = 0.16f), box.topLeft, box.size)
        drawRect(bandColor.copy(alpha = 0.8f), box.topLeft, box.size, style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
    }.pointerInput(gridState) {
        val outer = this
        coroutineScope {
            val scope = this
            outer.awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (down.type != PointerType.Mouse || !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                val adding = currentEvent.keyboardModifiers.isShiftPressed || com.subhashh.lumen.ui.components.LumenKeys.shift
                // Positions are kept in the grid's content as it was at the press, [scrolled]
                // being how far it has scrolled since, so the box keeps its start while the grid
                // scrolls under it.
                var scrolled = 0f
                var pointer = down.position
                var started = false
                var going = true
                val seen = HashMap<Int, androidx.compose.ui.geometry.Rect>()
                val base = if (adding) selection() else emptySet()
                fun update() {
                    val info = gridState.layoutInfo
                    for (item in info.visibleItemsInfo) {
                        val top = item.offset.y - info.viewportStartOffset + scrolled
                        seen[item.index] = androidx.compose.ui.geometry.Rect(
                            item.offset.x.toFloat(), top, (item.offset.x + item.size.width).toFloat(), top + item.size.height,
                        )
                    }
                    val box = androidx.compose.ui.geometry.Rect(
                        min(down.position.x, pointer.x), min(down.position.y, pointer.y + scrolled),
                        max(down.position.x, pointer.x), max(down.position.y, pointer.y + scrolled),
                    )
                    band.value = box.translate(0f, -scrolled)
                    val list = ids()
                    val hit = seen.filter { it.value.overlaps(box) }.keys.mapNotNullTo(HashSet()) { list.getOrNull(it) }
                    onSelectionChange(base + hit)
                }
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            if (started) change.consume()
                            break
                        }
                        pointer = change.position
                        if (!started) {
                            if ((pointer - down.position).getDistance() < viewConfiguration.touchSlop) continue
                            started = true
                            onStart()
                            // Near the top or bottom the grid scrolls on, as with a finger.
                            scope.launch {
                                var last = 0L
                                while (going) {
                                    val frame = withFrameNanos { it }
                                    val step = edgeScrollStep(pointer.y, size.height.toFloat(), edgeTop, edgeBottom, 28.dp.toPx()) * framesSince(frame, last)
                                    last = frame
                                    if (step != 0f) {
                                        scrolled += gridState.scrollBy(step)
                                        if (going) update()
                                    }
                                }
                            }
                        }
                        change.consume()
                        update()
                    }
                } finally {
                    going = false
                    band.value = null
                    if (started) onEnd()
                }
            }
        }
    }.pointerInput(gridState) {
        coroutineScope {
            var anchor = -1
            var current = -1
            var base = emptySet<T>()
            var removing = false
            var pointer = Offset.Zero
            var dragging = false

            fun apply() {
                val list = ids()
                if (anchor < 0 || current < 0) return
                val range = (min(anchor, current)..max(anchor, current)).mapNotNull { list.getOrNull(it) }
                onSelectionChange(if (removing) base - range.toSet() else base + range)
            }

            fun track(position: Offset) {
                pointer = position
                // Between two cells the exact hit is nothing; the nearest one keeps the range
                // growing instead of stalling at every gutter.
                val index = gridState.itemIndexAt(position) ?: gridState.nearestItemIndex(position) ?: return
                if (index != current) {
                    current = index
                    apply()
                }
            }

            // A finger's long press (a mouse draws a box instead, above).
            awaitDragAfterTouchLongPress(
                onDragStart = { offset ->
                    val index = gridState.itemIndexAt(offset) ?: return@awaitDragAfterTouchLongPress
                    val id = ids().getOrNull(index) ?: return@awaitDragAfterTouchLongPress
                    base = selection()
                    removing = id in base
                    anchor = index
                    current = index
                    pointer = offset
                    dragging = true
                    onStart()
                    apply()
                    launch {
                        var last = 0L
                        while (dragging) {
                            val frame = withFrameNanos { it }
                            val step = edgeScrollStep(pointer.y, size.height.toFloat(), edgeTop, edgeBottom, 28.dp.toPx()) * framesSince(frame, last)
                            last = frame
                            if (step != 0f) {
                                gridState.scrollBy(step)
                                track(pointer)
                            }
                        }
                    }
                },
                onDrag = { change, _ ->
                    change.consume()
                    track(change.position)
                },
                onDragEnd = { dragging = false; onEnd() },
                onDragCancel = { dragging = false; onEnd() },
            )
        }
    }
}

/**
 * The visible cell closest to [position], for a pointer that sits in a gutter, a margin or past
 * the grid's edge: a drag keeps selecting instead of stalling between two cells.
 */
internal fun LazyGridState.nearestItemIndex(position: Offset): Int? {
    val info = layoutInfo
    val y = position.y + info.viewportStartOffset
    var best: Int? = null
    var bestD = Float.MAX_VALUE
    for (item in info.visibleItemsInfo) {
        val dx = when {
            position.x < item.offset.x -> item.offset.x - position.x
            position.x > item.offset.x + item.size.width -> position.x - (item.offset.x + item.size.width)
            else -> 0f
        }
        val dy = when {
            y < item.offset.y -> item.offset.y - y
            y > item.offset.y + item.size.height -> y - (item.offset.y + item.size.height)
            else -> 0f
        }
        val d = dx * dx + dy * dy
        if (d < bestD) {
            bestD = d
            best = item.index
        }
    }
    return best
}

/**
 * How far the grid scrolls one frame, px: nothing away from the edges, and faster the deeper the
 * pointer sits in the edge zone, easing in so a finger parked just inside it creeps rather than
 * jumps.
 */
private fun edgeScrollStep(pointerY: Float, height: Float, edgeTop: Float, edgeBottom: Float, maxStep: Float): Float {
    val bottomEdge = height - edgeBottom
    val depth = when {
        pointerY < edgeTop -> -((edgeTop - pointerY) / edgeTop)
        pointerY > bottomEdge -> (pointerY - bottomEdge) / edgeBottom
        else -> 0f
    }
    val f = depth.coerceIn(-1f, 1f)
    return maxStep * f * (0.12f + 0.88f * kotlin.math.abs(f))
}

/** Frames elapsed since [last] (a 60 Hz frame when unknown), so the scroll speed doesn't ride the display's frame rate. */
private fun framesSince(frame: Long, last: Long): Float {
    if (last == 0L) return 1f
    return (((frame - last) / 1_000_000f) / 16.666f).coerceIn(0.25f, 4f)
}

/**
 * Grid index under [position] (in the grid's own coordinates). Item offsets are relative to the
 * content start, which sits [androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo.viewportStartOffset]
 * (negative by the top content padding) from the grid's top edge.
 */
internal fun LazyGridState.itemIndexAt(position: Offset): Int? {
    val info = layoutInfo
    val y = position.y + info.viewportStartOffset
    return info.visibleItemsInfo.firstOrNull { item ->
        position.x >= item.offset.x && position.x < item.offset.x + item.size.width &&
            y >= item.offset.y && y < item.offset.y + item.size.height
    }?.index
}

/**
 * detectDragGesturesAfterLongPress for fingers and pens only: holding a mouse button still is a
 * click held a little long, not a request to select.
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.awaitDragAfterTouchLongPress(
    onDragStart: (Offset) -> Unit,
    onDrag: (androidx.compose.ui.input.pointer.PointerInputChange, Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
) {
    awaitEachGesture {
        try {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.type == PointerType.Mouse) return@awaitEachGesture
            val drag = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            onDragStart(drag.position)
            if (drag(drag.id) { onDrag(it, it.positionChange()); it.consume() }) {
                currentEvent.changes.forEach { if (it.changedToUp()) it.consume() }
                onDragEnd()
            } else {
                onDragCancel()
            }
        } catch (c: kotlinx.coroutines.CancellationException) {
            onDragCancel()
            throw c
        }
    }
}
