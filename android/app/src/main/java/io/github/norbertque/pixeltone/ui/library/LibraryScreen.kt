package io.github.norbertque.pixeltone.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.norbertque.pixeltone.R
import io.github.norbertque.pixeltone.library.Album
import io.github.norbertque.pixeltone.library.AlbumSort
import io.github.norbertque.pixeltone.library.Artist
import io.github.norbertque.pixeltone.library.FolderEntry
import io.github.norbertque.pixeltone.library.FolderListing
import io.github.norbertque.pixeltone.library.Lists
import io.github.norbertque.pixeltone.library.Mixes
import io.github.norbertque.pixeltone.library.SearchResult
import io.github.norbertque.pixeltone.library.Track
import io.github.norbertque.pixeltone.library.TrackSort
import io.github.norbertque.pixeltone.ui.Loading
import io.github.norbertque.pixeltone.ui.Message
import io.github.norbertque.pixeltone.ui.theme.Emphasized

/** The library's tabs, in Windows' order. */
private val TABS = listOf(
    R.string.tab_tracks,
    R.string.tab_albums,
    R.string.tab_artists,
    R.string.tab_genres,
    R.string.tab_folders,
    R.string.tab_playlists,
)
private val TAB_ICONS = listOf(
    Icons.Default.MusicNote,
    Icons.Default.Album,
    Icons.Default.Person,
    Icons.Default.Category,
    Icons.Default.Folder,
    Icons.AutoMirrored.Filled.QueueMusic,
)
internal const val ALBUMS_TAB = 1
private const val GENRES_TAB = 3
private const val FOLDERS_TAB = 4
private const val PLAYLISTS_TAB = 5

@Composable
fun LibraryScreen(
    tab: Int,
    onTab: (Int) -> Unit,
    onAlbum: (String) -> Unit,
    onArtist: (String) -> Unit,
    onPlay: (List<Track>, Int) -> Unit,
    onPlayOn: () -> Unit,
    onSettings: () -> Unit = {},
    lists: Lists = Lists(),
    onFavourites: () -> Unit = {},
    onPlaylist: (Long) -> Unit = {},
    onNewPlaylist: () -> Unit = {},
    onStats: () -> Unit = {},
    onGenre: (String) -> Unit = {},
    mixes: Mixes? = null,
    onMix: (String) -> Unit = {},
    onFolder: (String) -> Unit = {},
    vm: LibraryViewModel = viewModel(),
) {
    val results by vm.results.collectAsStateWithLifecycle()
    val index by vm.index.collectAsStateWithLifecycle()
    val trackSort by vm.trackSort.collectAsStateWithLifecycle()
    val albumSort by vm.albumSort.collectAsStateWithLifecycle()
    val top = remember(index) { index?.let { it.folder(it.rootFolder) } }
    val query by vm.query.collectAsStateWithLifecycle()
    var searching by rememberSaveable { mutableStateOf(false) }
    LibraryContent(
        results = results,
        query = query,
        tab = tab,
        searching = searching,
        onTab = onTab,
        onSearching = {
            searching = it
            if (!it) vm.search("")
        },
        onQuery = vm::search,
        onAlbum = onAlbum,
        onArtist = onArtist,
        onPlay = onPlay,
        onPlayOn = onPlayOn,
        onSettings = onSettings,
        lists = lists,
        onFavourites = onFavourites,
        onPlaylist = onPlaylist,
        onNewPlaylist = onNewPlaylist,
        onStats = onStats,
        onGenre = onGenre,
        mixes = mixes,
        onMix = onMix,
        folders = top,
        everyFolder = { index?.everyFolder.orEmpty() },
        onFolder = onFolder,
        trackSort = trackSort,
        onTrackSort = vm::setTrackSort,
        albumSort = albumSort,
        onAlbumSort = vm::setAlbumSort,
    )
}

/** The library tabs; [results] is null while the library is read. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryContent(
    results: SearchResult?,
    query: String,
    tab: Int,
    searching: Boolean,
    onTab: (Int) -> Unit,
    onSearching: (Boolean) -> Unit,
    onQuery: (String) -> Unit,
    onAlbum: (String) -> Unit,
    onArtist: (String) -> Unit,
    onPlay: (List<Track>, Int) -> Unit,
    onPlayOn: () -> Unit = {},
    onSettings: () -> Unit = {},
    lists: Lists = Lists(),
    onFavourites: () -> Unit = {},
    onPlaylist: (Long) -> Unit = {},
    onNewPlaylist: () -> Unit = {},
    onStats: () -> Unit = {},
    onGenre: (String) -> Unit = {},
    mixes: Mixes? = null,
    onMix: (String) -> Unit = {},
    /** Where the folders start, for the Folders tab. */
    folders: FolderListing? = null,
    everyFolder: () -> List<FolderEntry> = { emptyList() },
    onFolder: (String) -> Unit = {},
    trackSort: TrackSort = TrackSort.Title,
    onTrackSort: (TrackSort) -> Unit = {},
    albumSort: AlbumSort = AlbumSort.Title,
    onAlbumSort: (AlbumSort) -> Unit = {},
) {
    BackHandler(enabled = searching) { onSearching(false) }
    var menu by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            if (searching) {
                TopAppBar(
                    title = { SearchField(query, onQuery) },
                    actions = {
                        IconButton(onClick = { onSearching(false) }) {
                            Icon(Icons.Default.Close, stringResource(R.string.close_search))
                        }
                    },
                )
            } else {
                // A big title as on Windows, with the library's sections as chips under it.
                Column(Modifier.statusBarsPadding().padding(start = 24.dp, end = 4.dp, top = 16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.library),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.displayMedium,
                            fontWeight = Emphasized,
                        )
                        IconButton(onClick = { onSearching(true) }) {
                            Icon(Icons.Default.Search, stringResource(R.string.search))
                        }
                        IconButton(onClick = onPlayOn) {
                            Icon(Icons.Default.Devices, stringResource(R.string.play_on))
                        }
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Default.MoreVert, stringResource(R.string.more))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.listening_stats)) },
                                    leadingIcon = { Icon(Icons.Default.Insights, null) },
                                    onClick = {
                                        menu = false
                                        onStats()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.settings)) },
                                    leadingIcon = { Icon(Icons.Default.Settings, null) },
                                    onClick = {
                                        menu = false
                                        onSettings()
                                    },
                                )
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TABS.forEachIndexed { i, label ->
                    FilterChip(
                        selected = tab == i,
                        onClick = { onTab(i) },
                        label = { Text(stringResource(label)) },
                        leadingIcon = { Icon(TAB_ICONS[i], null, Modifier.size(18.dp)) },
                        shape = MaterialTheme.shapes.large,
                    )
                }
            }
            when {
                // Playlists can be looked at (and made) before the library is read, and without tracks.
                tab == PLAYLISTS_TAB -> PlaylistsTab(lists, query, onFavourites, onPlaylist, onNewPlaylist, mixes, onMix)
                results == null -> Loading()
                // The results' own query: they come a moment after the one in the field.
                results.query.isBlank() && results.tracks.isEmpty() -> Message(stringResource(R.string.empty_library))
                tab == 0 -> Tracks(results.tracks, results.query, onPlay, trackSort, onTrackSort)
                tab == ALBUMS_TAB -> Albums(results.albums, results.query, onAlbum, albumSort, onAlbumSort)
                tab == GENRES_TAB -> GenresTab(results.genres, results.query, onGenre)
                tab == FOLDERS_TAB -> folders?.let { FoldersTab(it, everyFolder, query, onFolder, onPlay) } ?: Loading()
                else -> Artists(results.artists, results.query, onArtist)
            }
        }
    }
}

private val TRACK_SORTS = listOf(
    TrackSort.Title to R.string.sort_title,
    TrackSort.Artist to R.string.sort_artist,
    TrackSort.Album to R.string.sort_album,
    TrackSort.Year to R.string.sort_year,
    TrackSort.Added to R.string.sort_added,
    TrackSort.Duration to R.string.sort_longest,
)
private val ALBUM_SORTS = listOf(
    AlbumSort.Title to R.string.sort_title,
    AlbumSort.Artist to R.string.sort_artist,
    AlbumSort.Year to R.string.sort_year,
    AlbumSort.Added to R.string.sort_added,
)

@Composable
private fun Tracks(tracks: List<Track>, query: String, onPlay: (List<Track>, Int) -> Unit, sort: TrackSort, onSort: (TrackSort) -> Unit) {
    if (tracks.isEmpty()) {
        NoMatch(query)
        return
    }
    LazyColumn(Modifier.fillMaxSize(), state = rememberPlace(query)) {
        item(key = "sort") {
            SortBar(pluralStringResource(R.plurals.tracks_count, tracks.size, tracks.size), TRACK_SORTS, sort, onSort, Modifier.padding(horizontal = 8.dp))
        }
        itemsIndexed(tracks, key = { _, track -> track.id }) { i, track -> TrackRow(track, onClick = { onPlay(tracks, i) }) }
    }
}

@Composable
private fun Albums(albums: List<Album>, query: String, onAlbum: (String) -> Unit, sort: AlbumSort, onSort: (AlbumSort) -> Unit) {
    if (albums.isEmpty()) {
        NoMatch(query)
        return
    }
    val everything = rememberLazyGridState()
    val found = rememberSaveable(query, saver = LazyGridState.Saver) { LazyGridState() }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(152.dp),
        state = if (query.isBlank()) everything else found,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "sort", span = { GridItemSpan(maxLineSpan) }) {
            SortBar(pluralStringResource(R.plurals.albums_count, albums.size, albums.size), ALBUM_SORTS, sort, onSort)
        }
        gridItems(albums, key = Album::key) { album -> AlbumCard(album, onClick = { onAlbum(album.key) }) }
    }
}

/** How many there are, and the order they're in (a menu of the others), as on Windows. */
@Composable
private fun <T> SortBar(count: String, sorts: List<Pair<T, Int>>, sort: T, onSort: (T) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(count, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            TextButton(onClick = { open = true }) {
                Icon(Icons.AutoMirrored.Filled.Sort, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(sorts.first { it.first == sort }.second))
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                sorts.forEach { (option, label) ->
                    DropdownMenuItem(
                        text = { Text(stringResource(label)) },
                        trailingIcon = { if (option == sort) Icon(Icons.Default.Check, null) },
                        onClick = {
                            open = false
                            onSort(option)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun Artists(artists: List<Artist>, query: String, onArtist: (String) -> Unit) {
    if (artists.isEmpty()) {
        NoMatch(query)
        return
    }
    LazyColumn(Modifier.fillMaxSize(), state = rememberPlace(query)) {
        items(artists, key = Artist::key) { artist -> ArtistRow(artist, onClick = { onArtist(artist.key) }) }
    }
}

/**
 * Where a tab's list is scrolled to. Each search has its own place, from its first match on, and
 * the library is where it was once the search is closed.
 */
@Composable
private fun rememberPlace(query: String): LazyListState {
    val everything = rememberLazyListState()
    val found = rememberSaveable(query, saver = LazyListState.Saver) { LazyListState() }
    return if (query.isBlank()) everything else found
}

@Composable
internal fun NoMatch(query: String) {
    if (query.isNotBlank()) Message(stringResource(R.string.no_results, query.trim()))
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    TextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text(stringResource(R.string.search_hint)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
    )
}
