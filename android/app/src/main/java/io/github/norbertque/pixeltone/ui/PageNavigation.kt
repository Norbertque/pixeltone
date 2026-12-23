package io.github.norbertque.pixeltone.ui

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable

internal const val HOME = "home"
internal const val SEARCH = "search"
internal const val LIBRARY = "library"

/**
 * A page and its way to the others. Only the page on top goes anywhere: one that's fading out
 * still takes touches, and a second tap on its Back arrow would close the page under it too
 * (Home as well, which leaves nothing on screen).
 */
internal class Page(private val nav: NavController, private val entry: NavBackStackEntry) {
    private val onTop get() = nav.currentBackStackEntry?.id == entry.id

    fun argument(name: String): String = entry.arguments?.getString(name).orEmpty()

    fun back() {
        if (onTop) nav.popBackStack()
    }

    fun open(route: String) {
        if (onTop) nav.navigate(route)
    }

    fun openAlbum(key: String) = open(albumRoute(key))

    fun openArtist(key: String) = open(artistRoute(key))

    fun openFolder(path: String) = open(folderRoute(path))

    fun openMix(key: String) = open("mix/${Uri.encode(key)}")
}

internal fun albumRoute(key: String) = "album/${Uri.encode(key)}"

internal fun artistRoute(key: String) = "artist/${Uri.encode(key)}"

internal fun folderRoute(path: String) = "folder/${Uri.encode(path)}"

/** A page at [route], clear of a camera cut-out or a navigation bar at the sides (in landscape). */
internal fun NavGraphBuilder.page(nav: NavController, route: String, content: @Composable (Page) -> Unit) = composable(route) { entry ->
    Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) { content(Page(nav, entry)) }
}

/** The bottom bar's tab this page belongs to: Search or Library when it was opened from there, else Home. */
internal fun NavController.tab(): String =
    listOf(SEARCH, LIBRARY).firstOrNull { tab -> runCatching { getBackStackEntry(tab) }.isSuccess } ?: HOME

/**
 * To one of the bottom bar's tabs: from a page of its own back to its first one, from another tab
 * to where it was left (Home always to its first page).
 */
internal fun NavController.openTab(target: String) {
    val from = tab()
    when (target) {
        from -> popBackStack(target, inclusive = false)
        HOME -> popBackStack(HOME, inclusive = false, saveState = true)
        else -> navigate(target) {
            popUpTo(HOME) { saveState = from != HOME }
            launchSingleTop = true
            restoreState = true
        }
    }
}
