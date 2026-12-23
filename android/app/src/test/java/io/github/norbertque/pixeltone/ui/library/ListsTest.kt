package io.github.norbertque.pixeltone.ui.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.google.common.truth.Truth.assertThat
import io.github.norbertque.pixeltone.library.LibraryIndex
import io.github.norbertque.pixeltone.library.Track
import io.github.norbertque.pixeltone.ui.theme.PixeltoneTheme
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7, sdk = [35])
class ListsTest {
    @get:Rule
    val compose = createComposeRule()

    private val index = LibraryIndex(
        List(300) { i ->
            Track(i + 1L, "%s %03d".format(if (i % 3 == 0) "Beat" else "Tune", i), "Somebody", null, "Record", 1, 200_000, null, 1, null, "Music/R/", "$i.flac")
        },
        Locale.ENGLISH,
    )

    @Test
    fun aSearchStartsAtItsFirstMatchAndTheLibraryStaysWhereItWas() {
        var query by mutableStateOf("")
        compose.setContent {
            PixeltoneTheme {
                LibraryContent(index.search(query), query, tab = 0, searching = query.isNotEmpty(), onTab = {}, onSearching = {}, onQuery = {}, onAlbum = {}, onArtist = {}, onPlay = { _, _ -> })
            }
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(200)
        val there = index.tracks[199].title
        compose.onNodeWithText(there).assertIsDisplayed()
        query = "beat"
        compose.waitForIdle()
        compose.onNodeWithText("Beat 000").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(60)
        query = "beat 0"
        compose.waitForIdle()
        compose.onNodeWithText("Beat 000").assertIsDisplayed()
        query = ""
        compose.waitForIdle()
        compose.onNodeWithText(there).assertIsDisplayed()
    }

    @Test
    fun thePlaylistsTabSaysWhenNothingMatches() {
        compose.setContent {
            PixeltoneTheme {
                LibraryContent(index.search("xyz"), "xyz", tab = 5, searching = true, onTab = {}, onSearching = {}, onQuery = {}, onAlbum = {}, onArtist = {}, onPlay = { _, _ -> })
            }
        }
        compose.onNodeWithText("Nothing matches “xyz”.").assertIsDisplayed()
    }

    @Test
    fun deletingAPlaylistAsksFirst() {
        var deleted = false
        compose.setContent { PixeltoneTheme { DeletePlaylistDialog("Road trip", onDelete = { deleted = true }, onDismiss = {}) } }
        compose.onNodeWithText("Delete “Road trip”? The tracks stay in your library.").assertIsDisplayed()
        assertThat(deleted).isFalse()
        compose.onNodeWithText("Delete").performClick()
        assertThat(deleted).isTrue()
    }

    @Test
    fun aPcsQueueIsNotOfferedToBeAddedTo() {
        compose.setContent {
            PixeltoneTheme { TrackMenu(index.tracks[0], favourite = false, hasAlbum = true, hasArtist = true, queueable = false, onAction = {}, onDismiss = {}) }
        }
        compose.onNodeWithText("Add to playlist").assertIsDisplayed()
        compose.onNodeWithText("Add to queue").assertDoesNotExist()
        compose.onNodeWithText("Play next").assertDoesNotExist()
    }
}
