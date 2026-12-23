package io.github.norbertque.pixeltone.ui

import androidx.compose.material3.Text
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The pages and tabs as `PixeltoneRoot` lays them out, with plain texts for screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageNavigationTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var nav: NavHostController

    @Before
    fun setUp() = compose.setContent {
        nav = rememberNavController()
        NavHost(nav, startDestination = HOME) {
            page(nav, HOME) { page ->
                Column {
                    Text("Home page")
                    Text("Open settings", Modifier.clickable { page.open("settings") })
                    Text("Open album", Modifier.clickable { page.openAlbum("a/b") })
                }
            }
            page(nav, SEARCH) { page -> Text("Search page", Modifier.clickable { page.openAlbum("found") }) }
            page(nav, LIBRARY) { page ->
                var taps by rememberSaveable { mutableIntStateOf(0) }
                Column {
                    Text("Library page $taps", Modifier.clickable { taps++ })
                    Text("Library's album", Modifier.clickable { page.openAlbum("own") })
                }
            }
            page(nav, "settings") { page -> Text("Settings page", Modifier.clickable { page.back() }) }
            page(nav, "album/{key}") { page -> Text("Album ${page.argument("key")}", Modifier.clickable { page.back() }) }
        }
    }

    private fun tap(text: String) = compose.onNodeWithText(text).performClick()

    private fun tab(target: String) = compose.runOnUiThread { nav.openTab(target) }

    private fun shows(text: String) = compose.onNodeWithText(text).assertIsDisplayed()

    @Test
    fun aSecondTapOnBackWhileThePageFadesDoesNotCloseHomeToo() {
        tap("Open settings")
        shows("Settings page")
        compose.mainClock.autoAdvance = false
        tap("Settings page")
        compose.mainClock.advanceTimeBy(100)
        // Still there, fading out.
        tap("Settings page")
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        shows("Home page")
        assertThat(nav.currentDestination?.route).isEqualTo(HOME)
    }

    @Test
    fun aDoubleTapOpensAPageOnce() {
        compose.mainClock.autoAdvance = false
        tap("Open album")
        compose.mainClock.advanceTimeBy(50)
        tap("Open album")
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        shows("Album a/b")
        tap("Album a/b")
        compose.waitForIdle()
        shows("Home page")
    }

    @Test
    fun theHomeTabLeavesAPageOpenedFromHome() {
        tap("Open settings")
        shows("Settings page")
        assertThat(nav.tab()).isEqualTo(HOME)
        tab(HOME)
        shows("Home page")
        // On Home it does nothing.
        tab(HOME)
        shows("Home page")
    }

    @Test
    fun aTabGoesBackToItsFirstPageFromOneOfItsOwn() {
        tab(SEARCH)
        tap("Search page")
        shows("Album found")
        assertThat(nav.tab()).isEqualTo(SEARCH)
        tab(SEARCH)
        shows("Search page")
    }

    @Test
    fun anotherTabIsWhereItWasLeft() {
        tab(LIBRARY)
        tap("Library page 0")
        tap("Library's album")
        shows("Album own")
        tab(SEARCH)
        shows("Search page")
        tab(LIBRARY)
        shows("Album own")
        tab(LIBRARY)
        shows("Library page 1")
    }

    @Test
    fun homeAlwaysOpensOnHomeAndTheLibraryIsKept() {
        tab(LIBRARY)
        tap("Library page 0")
        tab(HOME)
        shows("Home page")
        tab(LIBRARY)
        shows("Library page 1")
        tab(SEARCH)
        tab(HOME)
        shows("Home page")
        tab(HOME)
        shows("Home page")
        tab(LIBRARY)
        shows("Library page 1")
    }

    @Test
    fun aPageOfHomesIsNotKeptForLater() {
        tap("Open album")
        tab(LIBRARY)
        shows("Library page 0")
        tab(HOME)
        shows("Home page")
    }
}
