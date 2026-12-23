package io.github.norbertque.pixeltone.ui

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import io.github.norbertque.pixeltone.MainActivity
import io.github.norbertque.pixeltone.PixeltoneApp
import io.github.norbertque.pixeltone.library.AUDIO_PERMISSION
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The whole app, with nothing in its library: what the pages are made of fits together. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp")
class RootTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private lateinit var activity: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).apply {
            grantPermissions(AUDIO_PERMISSION)
            // Robolectric can't connect to the playback service.
            declareActionUnbindable(MediaSessionService.SERVICE_INTERFACE)
            declareActionUnbindable(MediaLibraryService.SERVICE_INTERFACE)
        }
        activity = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() = activity.close()

    private fun tab(name: String) = compose.onNode(hasText(name) and hasClickAction() and isSelectable())

    @Test
    fun theTabsAndTheirPages() {
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithText("Appearance").performClick()
        compose.onNodeWithText("Palette style").assertIsDisplayed()
        tab("Home").assertIsSelected().performClick()
        compose.onNodeWithContentDescription("Settings").assertIsDisplayed()

        tab("Search").performClick()
        compose.onNodeWithText("Tracks, albums, artists").performTextInput("beat")
        compose.onNodeWithText("Nothing matches “beat”.").assertIsDisplayed()

        tab("Library").performClick()
        tab("Playlists").performClick()
        // Made here: a dialog with a text field never settles under Robolectric.
        activity.onActivity { (it.application as PixeltoneApp).lists.create("Road trip", emptyList()) }
        compose.onNodeWithText("Road trip").performClick()
        tab("Library").assertIsSelected()
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Delete playlist").performClick()
        // The question outlives a rotation.
        activity.recreate()
        compose.onNodeWithText("Delete “Road trip”? The tracks stay in your library.").assertIsDisplayed()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("New playlist").assertIsDisplayed()
        compose.onNodeWithText("Road trip").assertDoesNotExist()

        tab("Search").performClick()
        compose.onNodeWithText("beat").assertIsDisplayed()
    }
}
