package io.github.norbertque.pixeltone.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import io.github.norbertque.pixeltone.R

/**
 * The order of a list whose rows are dragged by a handle (the queue, a playlist). A row is known
 * by its place in the list, which is also its key in the [LazyListState]'s list; while one is
 * dragged only [order] changes, and dropping it is one move.
 */
class Reorder internal constructor(
    private val list: LazyListState,
    private val rows: List<*>,
    /** How many of the list's items come before the rows (a header). */
    private val before: Int,
    private val onMove: State<(Int, Int) -> Unit>,
) {
    /** The rows' places, in the order shown. */
    var order by mutableStateOf(rows.indices.toList())
        private set
    internal var dragged by mutableStateOf<Int?>(null)
        private set

    /** How far the dragged row is from its place in the layout. */
    internal var offset by mutableFloatStateOf(0f)
        private set

    /** Where [order] puts the dragged row, and how high it is. */
    private var top = 0
    private var height = 0

    /** The layout in which the row last changed its place: until there's a newer one, [top] knows better. */
    private var outdated: LazyListLayoutInfo? = null

    internal fun start(row: Int) {
        dragged = row
        offset = 0f
        outdated = null
        readPlace()
    }

    private fun readPlace() {
        val layout = list.layoutInfo
        if (layout === outdated) return
        val me = layout.visibleItemsInfo.firstOrNull { it.key == dragged } ?: return
        top = me.offset
        height = me.size
    }

    internal fun drag(dy: Float) {
        offset += dy
        makeWay()
    }

    internal fun drop() {
        val row = dragged ?: return
        val to = order.indexOf(row)
        dragged = null
        offset = 0f
        if (to == row) return
        onMove.value(row, to)
        // Two of the same track changed places: no new list comes to start over from.
        if (rows.toMutableList().apply { add(to, removeAt(row)) } == rows) startOver()
    }

    internal fun cancel() {
        dragged = null
        offset = 0f
        startOver()
    }

    private fun startOver() {
        stayInPlace()
        order = rows.indices.toList()
    }

    /**
     * Before the rows change places: the list would keep its first row on top, wherever that goes.
     * Its place is to stay where it is instead.
     */
    internal fun stayInPlace() {
        if (order != rows.indices.toList() || dragged != null) list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
    }

    fun move(row: Int, to: Int) = onMove.value(row, to)

    /** The dragged row takes the place its middle is over; the others make way. */
    private fun makeWay() {
        readPlace()
        val from = order.indexOf(dragged)
        if (from < 0) return
        val layout = list.layoutInfo
        val middle = (top + height / 2 + offset).toInt().coerceIn(layout.top, layout.bottom - 1)
        val place = layout.visibleItemsInfo.firstOrNull { middle in it.offset until it.offset + it.size } ?: return
        val to = place.index - before
        if (to == from || to !in order.indices) return
        stayInPlace()
        order = order.toMutableList().apply { add(to, removeAt(from)) }
        // The row stays under the finger while its place moves.
        val now = if (to > from) place.offset + place.size - height else place.offset
        offset += top - now
        top = now
        outdated = layout
    }

    /** While a row is held at the list's edge, the list goes on scrolling under it. */
    internal suspend fun scrollAtEdges() {
        while (dragged != null) {
            withFrameNanos {}
            val layout = list.layoutInfo
            if (layout === outdated) continue
            readPlace()
            val at = top + offset
            val past = when {
                at < layout.top -> at - layout.top
                at + height > layout.bottom -> at + height - layout.bottom
                else -> continue
            }
            val step = height / 5f
            offset += list.scrollBy((past / 6).coerceIn(-step, step))
            makeWay()
        }
    }
}

private val LazyListLayoutInfo.top get() = viewportStartOffset + beforeContentPadding
private val LazyListLayoutInfo.bottom get() = viewportEndOffset - afterContentPadding

/** The order of [rows], shown by [list] after [before] items of its own; it starts over whenever they change. */
@Composable
fun rememberReorder(list: LazyListState, rows: List<*>, before: Int = 0, onMove: (Int, Int) -> Unit): Reorder {
    val move = rememberUpdatedState(onMove)
    val reorder = remember(list, rows, before) { Reorder(list, rows, before, move) }
    // The new rows after a move are where the old ones were shown.
    DisposableEffect(reorder) { onDispose { reorder.stayInPlace() } }
    LaunchedEffect(reorder, reorder.dragged) { reorder.scrollAtEdges() }
    return reorder
}

/** [row] of a list that can be reordered: over the others and under the finger while it's dragged. */
fun Modifier.reorderRow(reorder: Reorder, row: Int): Modifier =
    zIndex(if (reorder.dragged == row) 1f else 0f)
        .graphicsLayer { translationY = if (reorder.dragged == row) reorder.offset else 0f }

/** Moves [row] without dragging it, as a screen reader's actions "Move up" and "Move down". */
@Composable
fun Modifier.reorderActions(reorder: Reorder, row: Int): Modifier {
    val up = stringResource(R.string.move_up)
    val down = stringResource(R.string.move_down)
    return semantics {
        customActions = listOfNotNull(
            CustomAccessibilityAction(up) { reorder.move(row, row - 1).let { true } }.takeIf { row > 0 },
            CustomAccessibilityAction(down) { reorder.move(row, row + 1).let { true } }.takeIf { row < reorder.order.lastIndex },
        )
    }
}

/** What [row] is dragged by. */
fun Modifier.reorderHandle(reorder: Reorder, row: Int): Modifier = pointerInput(reorder, row) {
    detectDragGestures(
        onDragStart = { reorder.start(row) },
        onDrag = { change, amount ->
            change.consume()
            reorder.drag(amount.y)
        },
        onDragEnd = reorder::drop,
        onDragCancel = reorder::cancel,
    )
}
