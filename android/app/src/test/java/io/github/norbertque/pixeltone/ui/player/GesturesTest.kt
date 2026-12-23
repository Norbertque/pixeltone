package io.github.norbertque.pixeltone.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.google.common.truth.Truth.assertThat
import io.github.norbertque.pixeltone.playback.PlaybackState
import io.github.norbertque.pixeltone.playback.PlayerControls
import io.github.norbertque.pixeltone.playback.QueueEntry
import io.github.norbertque.pixeltone.ui.theme.PixeltoneTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7, sdk = [35])
class GesturesTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()

    private val controls = object : PlayerControls {
        override fun toggle() {
            calls += "toggle"
        }

        override fun next() {
            calls += "next"
        }

        override fun previous() {
            calls += "previous"
        }

        override fun seekTo(positionMs: Long) {
            calls += "seek ${(positionMs + 500) / 1000} s"
        }

        override fun jumpTo(index: Int) {}
        override fun move(from: Int, to: Int) {}
        override fun remove(index: Int) {}
        override fun cycleRepeat() {}
        override fun toggleShuffle() {}
    }

    // Paused: the seek bar's wave stands still, so the test's clock runs by itself.
    private val state = PlaybackState(
        queue = listOf(QueueEntry(1, "First", "Somebody", "An album", null), QueueEntry(2, "Second", "Somebody", "An album", null)),
        index = 0,
        durationMs = 200_000,
    )

    private fun nowPlaying(onBack: () -> Unit = {}) = compose.setContent {
        PixeltoneTheme { NowPlayingContent(state, 0, controls, onBack, lyrics = { Text("The lyrics") }) }
    }

    /** Sideways across the cover, which fills the top of the screen under the header. */
    private fun swipeOnCover(fromX: Float, toX: Float) = compose.onRoot().performTouchInput {
        swipe(Offset(width * fromX, height * 0.3f), Offset(width * toX, height * 0.3f), durationMillis = 200)
    }

    @Test
    fun aSwipeLeftOnTheCoverPlaysTheNextTrack() {
        nowPlaying()
        swipeOnCover(0.8f, 0.1f)
        compose.waitForIdle()
        assertThat(calls).containsExactly("next")
    }

    @Test
    fun aSwipeRightPlaysThePreviousOne() {
        nowPlaying()
        swipeOnCover(0.2f, 0.9f)
        compose.waitForIdle()
        assertThat(calls).containsExactly("previous")
    }

    @Test
    fun aShortSwipeSkipsNothing() {
        nowPlaying()
        swipeOnCover(0.5f, 0.4f)
        compose.waitForIdle()
        assertThat(calls).isEmpty()
    }

    @Test
    fun aSwipeDownCloses() {
        var closed = false
        nowPlaying(onBack = { closed = true })
        compose.onRoot().performTouchInput { swipeDown(startY = height * 0.3f, endY = height * 0.8f) }
        compose.waitForIdle()
        assertThat(closed).isTrue()
    }

    @Test
    fun aSwipeUpPullsUpTheLyrics() {
        nowPlaying()
        compose.onNodeWithText("The lyrics").assertDoesNotExist()
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.6f, endY = height * 0.2f) }
        compose.waitForIdle()
        compose.onNodeWithText("The lyrics").assertIsDisplayed()
    }

    @Test
    fun theQueueTabPullsUpTheQueue() {
        nowPlaying()
        compose.onNodeWithText("Queue").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("2 tracks").assertIsDisplayed()
    }

    @Test
    fun thePanelComesUpWhereItWasLeft() {
        val picked = mutableListOf<NowPlayingPanel>()
        compose.setContent {
            PixeltoneTheme {
                NowPlayingContent(state, 0, controls, {}, lyrics = { Text("The lyrics") }, firstPanel = NowPlayingPanel.Queue, onPanel = { picked += it })
            }
        }
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.6f, endY = height * 0.2f) }
        compose.waitForIdle()
        compose.onNodeWithText("2 tracks").assertIsDisplayed()
        compose.onNodeWithText("Lyrics").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("The lyrics").assertIsDisplayed()
        assertThat(picked.last()).isEqualTo(NowPlayingPanel.Lyrics)
    }

    @Test
    fun seekingGoesByTheTrackThatPlaysNow() {
        var shown by mutableStateOf(state.copy(durationMs = 180_000))
        compose.setContent { PixeltoneTheme { NowPlayingContent(shown, 0, controls, {}) } }
        val bar = compose.onNodeWithContentDescription("Seek")
        bar.performTouchInput { click(center) }
        bar.performTouchInput { swipe(center, Offset(width * 0.75f, centerY), durationMillis = 200) }
        compose.waitForIdle()
        shown = shown.copy(index = 1, durationMs = 360_000)
        compose.waitForIdle()
        bar.performTouchInput { click(center) }
        bar.performTouchInput { swipe(Offset(width * 0.75f, centerY), center, durationMillis = 200) }
        compose.waitForIdle()
        assertThat(calls[0]).isEqualTo("seek 90 s")
        assertThat(calls[2]).isEqualTo("seek 180 s")
        assertThat(calls[3]).isEqualTo("seek 180 s")
    }

    @Test
    fun theSeekBarStaysWhereItWasLetGoUntilThePlayerIsThere() {
        compose.setContent { PixeltoneTheme { NowPlayingContent(state, 0, controls, {}) } }
        val bar = compose.onNodeWithContentDescription("Seek")
        fun shown() = bar.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        compose.mainClock.autoAdvance = false
        bar.performTouchInput { swipe(Offset(width * 0.1f, centerY), center, durationMillis = 200) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(100)
        assertThat(shown()).isWithin(0.01f).of(0.5f)
        // The player never got there.
        compose.mainClock.advanceTimeBy(1_500)
        assertThat(shown()).isEqualTo(0f)
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun theControlsFitANarrowPhone() {
        nowPlaying()
        for (button in listOf("Shuffle", "Repeat: off")) {
            compose.onNodeWithContentDescription(button).assertWidthIsAtLeast(40.dp).assertIsDisplayed()
        }
        val play = compose.onNodeWithContentDescription("Play").fetchSemanticsNode().size
        assertThat(play.width).isEqualTo(play.height)
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land-xhdpi")
    fun everythingCanBeReachedInLandscape() {
        nowPlaying()
        compose.onNodeWithContentDescription("Sleep timer").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Play").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theMiniPlayerSkipsSidewaysAndOpensUpwards() {
        var opened = false
        compose.setContent {
            PixeltoneTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    MiniPlayer(state.queue[0], isPlaying = false, onToggle = {}, onOpen = { opened = true }, onNext = controls::next, onPrevious = controls::previous)
                }
            }
        }
        compose.onRoot().performTouchInput { swipeLeft(startX = width * 0.9f, endX = width * 0.1f) }
        compose.waitForIdle()
        assertThat(calls).containsExactly("next")
        compose.onRoot().performTouchInput { swipeUp(startY = centerY, endY = centerY - 300f) }
        compose.waitForIdle()
        assertThat(opened).isTrue()
    }
}
