package io.github.norbertque.pixeltone.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A list of 50 dp rows in 500 dp, dragged as in the queue and in a playlist (1 dp = 1 px). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "mdpi")
class ReorderTest {
    @get:Rule
    val compose = createComposeRule()

    private var rows by mutableStateOf(List(10) { "row $it" })
    private val moves = mutableListOf<Pair<Int, Int>>()
    private lateinit var list: LazyListState

    private fun show(first: Int = 0, scrolled: Int = 0) = compose.setContent {
        list = rememberLazyListState(first, scrolled)
        val reorder = rememberReorder(list, rows) { from, to ->
            moves += from to to
            rows = rows.toMutableList().apply { add(to, removeAt(from)) }
        }
        LazyColumn(Modifier.fillMaxWidth().height(500.dp), state = list) {
            items(reorder.order, key = { it }) { row ->
                Row(Modifier.fillMaxWidth().height(50.dp).reorderRow(reorder, row).reorderActions(reorder, row)) {
                    Box(Modifier.size(48.dp).testTag("handle $row").reorderHandle(reorder, row))
                    Text(rows[row])
                }
            }
        }
    }

    /** Drags the handle at [row] by [dy] as a finger would, with a frame after every step (or all of it within one). */
    private fun drag(row: Int, dy: Float, steps: Int = 20, held: Int = 0, frames: Boolean = true) {
        val finger = compose.onNodeWithTag("handle $row")
        compose.mainClock.autoAdvance = !frames
        // A bit more than Compose's touch slop, which moves nothing.
        val moved = List(steps) { dy / steps } + List(held) { 0f }
        if (frames) {
            val root = compose.onRoot()
            val start = finger.fetchSemanticsNode().boundsInRoot.center
            root.performTouchInput { down(start) }
            root.performTouchInput { moveBy(Offset(0f, if (dy > 0) viewConfiguration.touchSlop else -viewConfiguration.touchSlop)) }
            for (step in moved) {
                root.performTouchInput { moveBy(Offset(0f, step)) }
                compose.mainClock.advanceTimeByFrame()
            }
            root.performTouchInput { up() }
        } else {
            finger.performTouchInput {
                down(center)
                moveBy(Offset(0f, if (dy > 0) viewConfiguration.touchSlop else -viewConfiguration.touchSlop))
                moved.forEach { moveBy(Offset(0f, it)) }
                up()
            }
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test
    fun aRowIsDroppedWhereItWasDragged() {
        show()
        drag(2, 150f)
        assertThat(moves).containsExactly(2 to 5)
        assertThat(rows[5]).isEqualTo("row 2")
    }

    @Test
    fun aQuickDragWithinOneFrameCountsTheSame() {
        show()
        drag(2, 150f, frames = false)
        drag(8, -150f, frames = false)
        assertThat(moves).containsExactly(2 to 5, 8 to 5).inOrder()
    }

    @Test
    fun theSamePlaceIsDraggedAgainAfterAMove() {
        show()
        drag(9, -450f)
        assertThat(rows.first()).isEqualTo("row 9")
        // The row that's last now, up by two places.
        drag(9, -100f)
        assertThat(moves).containsExactly(9 to 0, 9 to 7).inOrder()
        assertThat(rows[7]).isEqualTo("row 8")
    }

    @Test
    fun theFirstRowOnScreenMovesWithoutTheListJumping() {
        rows = List(40) { "row $it" }
        show(first = 5)
        drag(5, 100f)
        assertThat(moves).containsExactly(5 to 7)
        assertThat(list.firstVisibleItemIndex).isEqualTo(5)
        assertThat(list.firstVisibleItemScrollOffset).isEqualTo(0)
        // And another one up to the top of the screen.
        drag(8, -150f)
        assertThat(moves.last()).isEqualTo(8 to 5)
        assertThat(list.firstVisibleItemIndex).isEqualTo(5)
    }

    @Test
    fun aRowHeldAtTheEdgeScrollsTheList() {
        rows = List(40) { "row $it" }
        show()
        drag(3, 340f, held = 120)
        val (from, to) = moves.single()
        assertThat(from).isEqualTo(3)
        // Further than one screen of rows.
        assertThat(to).isGreaterThan(12)
        assertThat(rows[to]).isEqualTo("row 3")
    }

    @Test
    fun twoOfTheSameTrackCanChangePlaces() {
        rows = listOf("same", "same", "other")
        show()
        drag(0, 50f)
        // The list is what it was; the next drag still starts from the places shown.
        drag(2, -100f)
        assertThat(moves).containsExactly(0 to 1, 2 to 0).inOrder()
        assertThat(rows).containsExactly("other", "same", "same").inOrder()
    }

    @Test
    fun aListThatChangesMeanwhileStartsOver() {
        show()
        compose.onNodeWithTag("handle 4").performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, 12f)) }
        }
        rows = rows.drop(1)
        compose.waitForIdle()
        compose.onNodeWithTag("handle 4").performTouchInput { up() }
        compose.waitForIdle()
        assertThat(moves).isEmpty()
        assertThat(rows).hasSize(9)
    }

    @Test
    fun aScreenReaderMovesARowByOnePlace() {
        show()
        fun actions(row: String) = compose.onNode(
            SemanticsMatcher("a row with actions") { node ->
                node.config.getOrNullActions()?.isNotEmpty() == true && node.children.any { child -> child.text() == row }
            },
        ).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertThat(actions("row 0").map { it.label }).containsExactly("Move down")
        val middle = actions("row 4")
        assertThat(middle.map { it.label }).containsExactly("Move up", "Move down").inOrder()
        compose.runOnUiThread { middle.first().action() }
        assertThat(moves).containsExactly(4 to 3)
    }
}

private fun androidx.compose.ui.semantics.SemanticsConfiguration.getOrNullActions() =
    if (contains(SemanticsActions.CustomActions)) get(SemanticsActions.CustomActions) else null

private fun androidx.compose.ui.semantics.SemanticsNode.text() =
    if (config.contains(androidx.compose.ui.semantics.SemanticsProperties.Text)) {
        config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("")
    } else {
        null
    }
