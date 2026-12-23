package io.github.norbertque.pixeltone.ui

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import io.github.norbertque.pixeltone.BuildConfig
import io.github.norbertque.pixeltone.PixeltoneApp
import io.github.norbertque.pixeltone.R
import io.github.norbertque.pixeltone.library.AUDIO_PERMISSION
import io.github.norbertque.pixeltone.library.Track
import io.github.norbertque.pixeltone.library.albumKey
import io.github.norbertque.pixeltone.library.mayReadAudio
import io.github.norbertque.pixeltone.playback.soundEffects
import io.github.norbertque.pixeltone.remote.PcJam
import io.github.norbertque.pixeltone.ui.home.HomeScreen
import io.github.norbertque.pixeltone.ui.jam.GuestJamScreen
import io.github.norbertque.pixeltone.ui.jam.OwnerJamScreen
import io.github.norbertque.pixeltone.ui.library.ALBUMS_TAB
import io.github.norbertque.pixeltone.ui.library.AddToPlaylistDialog
import io.github.norbertque.pixeltone.ui.library.AlbumScreen
import io.github.norbertque.pixeltone.ui.library.ArtistScreen
import io.github.norbertque.pixeltone.ui.library.FolderScreen
import io.github.norbertque.pixeltone.ui.library.GenreScreen
import io.github.norbertque.pixeltone.ui.library.LibraryScreen
import io.github.norbertque.pixeltone.ui.library.ListAction
import io.github.norbertque.pixeltone.ui.library.ListMenu
import io.github.norbertque.pixeltone.ui.library.LocalAddToPlaylist
import io.github.norbertque.pixeltone.ui.library.LocalArtistPictures
import io.github.norbertque.pixeltone.ui.library.LocalListMenu
import io.github.norbertque.pixeltone.ui.library.LocalTrackMenu
import io.github.norbertque.pixeltone.ui.library.MixScreen
import io.github.norbertque.pixeltone.ui.library.NameDialog
import io.github.norbertque.pixeltone.ui.library.PlaylistScreen
import io.github.norbertque.pixeltone.ui.library.TrackAction
import io.github.norbertque.pixeltone.ui.library.TrackList
import io.github.norbertque.pixeltone.ui.library.TrackMenu
import io.github.norbertque.pixeltone.ui.lyrics.LyricsBody
import io.github.norbertque.pixeltone.ui.lyrics.rememberLyricsNow
import io.github.norbertque.pixeltone.ui.player.MiniPlayer
import io.github.norbertque.pixeltone.ui.player.NowPlayingPanel
import io.github.norbertque.pixeltone.ui.player.NowPlayingScreen
import io.github.norbertque.pixeltone.ui.player.SleepSheet
import io.github.norbertque.pixeltone.ui.remote.PlayOnSheet
import io.github.norbertque.pixeltone.ui.search.SearchScreen
import io.github.norbertque.pixeltone.ui.settings.AboutScreen
import io.github.norbertque.pixeltone.ui.settings.AppearanceScreen
import io.github.norbertque.pixeltone.ui.settings.LibrarySettingsScreen
import io.github.norbertque.pixeltone.ui.settings.LyricsSettingsScreen
import io.github.norbertque.pixeltone.ui.settings.PcsScreen
import io.github.norbertque.pixeltone.ui.settings.PlaybackScreen
import io.github.norbertque.pixeltone.ui.settings.SettingsHome
import io.github.norbertque.pixeltone.ui.settings.SettingsPage
import io.github.norbertque.pixeltone.ui.settings.SoundScreen
import io.github.norbertque.pixeltone.ui.settings.UpdatesScreen
import io.github.norbertque.pixeltone.ui.settings.UsbSettingsScreen
import io.github.norbertque.pixeltone.ui.stats.StatsScreen
import io.github.norbertque.pixeltone.ui.theme.ColorSource
import io.github.norbertque.pixeltone.ui.theme.PixeltoneTheme
import io.github.norbertque.pixeltone.ui.theme.ThemeMode
import io.github.norbertque.pixeltone.ui.theme.seedOf
import io.github.norbertque.pixeltone.usb.usbBadge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val NOW_PLAYING = "now-playing"
private const val JAM = "jam"
private const val SETTINGS = "settings"
private const val FAVOURITES = "favourites"
private const val STATS = "stats"

@Composable
fun PixeltoneRoot() {
    val context = LocalContext.current
    val app = remember { context.applicationContext as PixeltoneApp }
    val look by app.appearance.appearance.collectAsStateWithLifecycle()
    val dark = when (look.mode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    SystemBars(dark)
    val cover = rememberCoverSeed(app, enabled = look.source == ColorSource.AlbumArt)
    PixeltoneTheme(dark, seed = cover ?: look.seed, style = look.style, contrast = look.contrast) { Root() }
}

/** The status and navigation bars' icons, light or dark with the app rather than the phone. */
@Composable
private fun SystemBars(dark: Boolean) {
    val activity = LocalActivity.current as? ComponentActivity ?: return
    DisposableEffect(activity, dark) {
        activity.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
            navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { dark },
        )
        onDispose {}
    }
}

/** What Android puts behind three-button navigation, as `enableEdgeToEdge` does by itself. */
private const val LIGHT_SCRIM = 0xE6FFFFFF.toInt()
private const val DARK_SCRIM = 0x801B1B1B.toInt()

/** The seed colour of the cover that plays, as on Windows: the whole app takes its colours from it. */
@Composable
private fun rememberCoverSeed(app: PixeltoneApp, enabled: Boolean): Int? {
    val context = LocalContext.current
    val playback by app.player.state.collectAsStateWithLifecycle()
    val cover = playback.current?.cover?.takeIf { enabled }
    // Kept over a rotation, or the app would flash its own lilac until the cover is measured again.
    var seed by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(cover) {
        if (cover == null) {
            seed = null
            return@LaunchedEffect
        }
        val request = ImageRequest.Builder(context).data(cover).size(112).allowHardware(false).build()
        val picture = (context.imageLoader.execute(request) as? SuccessResult)?.drawable
        seed = picture?.let { withContext(Dispatchers.Default) { seedOf(it.toBitmap()) } }
    }
    return seed
}

@Composable
private fun Root() {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(context.mayReadAudio()) }
    // Access can be given in the system settings while the app waits in the background.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = context.mayReadAudio() }
    val app = remember { context.applicationContext as PixeltoneApp }
    val guest by app.jam.guest.collectAsStateWithLifecycle()
    Box {
        if (allowed) {
            LaunchedEffect(Unit) {
                app.library.start()
                app.player.connect()
                app.artistPictures.start()
            }
            Navigation()
        } else {
            AccessScreen(onAllowed = { allowed = true })
        }
        // Someone else's jam, over everything: joining needs no access to this phone's music.
        if (guest != null) GuestJamScreen(app)
    }
    val updater = remember { (context.applicationContext as PixeltoneApp).updater }
    val update by updater.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { updater.checkOnce() }
    UpdateDialog(update, BuildConfig.VERSION_NAME, onUpdate = updater::update, onDismiss = updater::dismiss, onConfirmShown = updater::confirmShown)
}

@Composable
private fun Navigation() {
    val context = LocalContext.current
    val app = remember { context.applicationContext as PixeltoneApp }
    val player = app.player
    val remote = app.remote
    val playback by player.state.collectAsStateWithLifecycle()
    val pcSession by remote.connection.session.collectAsStateWithLifecycle()
    // A PC has the playback once it has answered; until then the phone plays on.
    val onPc = pcSession?.takeIf { it.reached }
    val connectingTo = pcSession?.takeIf { !it.reached }?.pc?.name
    val usb by app.usb.state.collectAsStateWithLifecycle()
    val lists by app.lists.lists.collectAsStateWithLifecycle()
    val index by app.library.index.collectAsStateWithLifecycle()
    val mixes by app.mixes.collectAsStateWithLifecycle()
    val artistPictures by app.artistPictures.pictures.collectAsStateWithLifecycle()
    val queueInPanel by app.playbackSettings.queueInPanel.collectAsStateWithLifecycle()
    val sound by app.sound.sound.collectAsStateWithLifecycle()
    val playingTags by app.sound.playingTags.collectAsStateWithLifecycle()
    var choosing by rememberSaveable { mutableStateOf(false) }
    val open = viewModel<OpenMenus>()
    var sleeping by rememberSaveable { mutableStateOf(false) }
    // The Library's tab, here because Home opens it on Albums.
    var libraryTab by rememberSaveable { mutableIntStateOf(0) }
    val sleep by app.sleep.state.collectAsStateWithLifecycle()
    val messages = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    // The newest message takes the last one's place, unless that one asks something.
    fun say(text: String) {
        messages.currentSnackbarData?.takeIf { it.visuals.actionLabel == null }?.dismiss()
        scope.launch { messages.showSnackbar(text) }
    }
    LaunchedEffect(Unit) { merge(remote.connection.errors, app.playbackErrors).collect(::say) }
    val nav = rememberNavController()
    JamNews(onPc?.jam, messages, onOpen = { nav.navigate(JAM) { launchSingleTop = true } })
    val top by nav.currentBackStackEntryAsState()
    val tab = remember(top) { nav.tab() }
    // Until Now Playing has slid away, the bars stay hidden under it.
    val shown by nav.visibleEntries.collectAsStateWithLifecycle()
    val bars = shown.none { it.destination.route in FULL_SCREEN }
    // The phone's own track that plays (a PC's tracks aren't the phone's to list).
    val playingTrack = playback.current?.trackId?.takeIf { onPc == null && it >= 0 }?.let { index?.track(it) }
    // Play next and Add to queue say so, as nothing on screen changes.
    fun queued(next: Boolean, what: String) {
        say(resources.getString(if (next) R.string.queued_next else R.string.queued, what))
    }
    CompositionLocalProvider(
        LocalTrackMenu provides { open.trackMenu = it },
        LocalAddToPlaylist provides { open.adding = it },
        LocalListMenu provides { open.listMenu = it },
        LocalArtistPictures provides artistPictures,
    ) {
        Scaffold(
            // Without the bars under it, a message has to keep clear of the navigation bar itself.
            snackbarHost = { SnackbarHost(messages, if (bars) Modifier else Modifier.navigationBarsPadding()) },
            bottomBar = {
                AnimatedVisibility(bars, enter = slideInVertically { it } + fadeIn(), exit = ExitTransition.None) {
                    Column {
                        playback.current?.let { entry ->
                            MiniPlayer(
                                entry,
                                playback.isPlaying,
                                onToggle = player::toggle,
                                onOpen = { nav.navigate(NOW_PLAYING) { launchSingleTop = true } },
                                playingOn = onPc?.pc?.name ?: connectingTo?.let { stringResource(R.string.connecting_to, it) },
                                onNext = player::next,
                                onPrevious = player::previous,
                            )
                        }
                        BottomNavigation(tab, onGo = nav::openTab)
                    }
                }
            },
            // The screens inside handle the system bars themselves; this one only adds the mini player.
            contentWindowInsets = WindowInsets(0),
        ) { padding ->
            NavHost(
                nav,
                startDestination = HOME,
                // The window is edge to edge: a keyboard covers what doesn't make room for it.
                modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding(),
                enterTransition = { fadeIn(tween(FADE_MS)) },
                // Now Playing slides up over the screen it was opened from, and back down to it.
                exitTransition = {
                    if (targetState.destination.route == NOW_PLAYING) ExitTransition.KeepUntilTransitionsFinished else fadeOut(tween(FADE_MS))
                },
                popEnterTransition = { if (initialState.destination.route == NOW_PLAYING) EnterTransition.None else fadeIn(tween(FADE_MS)) },
                popExitTransition = { fadeOut(tween(FADE_MS)) },
            ) {
                page(nav, HOME) { page ->
                    HomeScreen(
                        app,
                        onAlbum = page::openAlbum,
                        onArtist = page::openArtist,
                        onAlbums = {
                            libraryTab = ALBUMS_TAB
                            nav.openTab(LIBRARY)
                            // Not to a page that was left open there.
                            nav.popBackStack(LIBRARY, inclusive = false)
                        },
                        onStats = { page.open(STATS) },
                        onSettings = { page.open(SETTINGS) },
                        onMix = page::openMix,
                    )
                }
                page(nav, SEARCH) { page ->
                    SearchScreen(onAlbum = page::openAlbum, onArtist = page::openArtist, onPlay = player::play)
                }
                page(nav, LIBRARY) { page ->
                    LibraryScreen(
                        tab = libraryTab,
                        onTab = { libraryTab = it },
                        onAlbum = page::openAlbum,
                        onArtist = page::openArtist,
                        onPlay = player::play,
                        onPlayOn = { choosing = true },
                        onSettings = { page.open(SETTINGS) },
                        lists = lists,
                        onFavourites = { page.open(FAVOURITES) },
                        onPlaylist = { page.open("playlist/$it") },
                        onNewPlaylist = { open.naming = emptyList() },
                        onStats = { page.open(STATS) },
                        onGenre = { page.open("genre/${Uri.encode(it)}") },
                        mixes = mixes,
                        onMix = page::openMix,
                        onFolder = page::openFolder,
                    )
                }
                page(nav, "folder/{path}") { page ->
                    FolderScreen(path = page.argument("path"), onBack = page::back, onFolder = page::openFolder, onPlay = player::play)
                }
                page(nav, "genre/{key}") { page ->
                    GenreScreen(
                        key = page.argument("key"),
                        onBack = page::back,
                        onAlbum = page::openAlbum,
                        onPlay = player::play,
                        onShuffle = player::shuffle,
                    )
                }
                page(nav, "mix/{key}") { page -> MixScreen(app, key = page.argument("key"), onBack = page::back) }
                page(nav, STATS) { page -> StatsScreen(app, onBack = page::back) }
                page(nav, FAVOURITES) { page -> PlaylistScreen(app, id = null, onBack = page::back) }
                page(nav, "playlist/{id}") { page -> PlaylistScreen(app, id = page.argument("id").toLongOrNull() ?: -1L, onBack = page::back) }
                page(nav, SETTINGS) { page -> SettingsHome(onPage = { page.open("settings/${it.name}") }, onBack = page::back) }
                page(nav, "settings/{page}") { page ->
                    when (SettingsPage.entries.firstOrNull { it.name == page.argument("page") }) {
                        SettingsPage.Appearance -> AppearanceScreen(app, page::back)
                        SettingsPage.Playback -> PlaybackScreen(app, page::back)
                        SettingsPage.Sound -> SoundScreen(app, page::back)
                        SettingsPage.Library -> LibrarySettingsScreen(app, page::back)
                        SettingsPage.Lyrics -> LyricsSettingsScreen(app, page::back)
                        SettingsPage.Usb -> UsbSettingsScreen(app, page::back)
                        SettingsPage.Pcs -> PcsScreen(app, page::back)
                        SettingsPage.Updates -> UpdatesScreen(app, page::back)
                        SettingsPage.About, null -> AboutScreen(page::back)
                    }
                }
                page(nav, "album/{key}") { page ->
                    AlbumScreen(
                        key = page.argument("key"),
                        onBack = page::back,
                        onArtist = page::openArtist,
                        onPlay = player::play,
                        onShuffle = player::shuffle,
                    )
                }
                page(nav, "artist/{key}") { page ->
                    ArtistScreen(key = page.argument("key"), onBack = page::back, onAlbum = page::openAlbum, onPlay = player::play)
                }
                composable(
                    NOW_PLAYING,
                    enterTransition = { slideInVertically(tween(SLIDE_MS, easing = Decelerate)) { it } },
                    popExitTransition = { slideOutVertically(tween(SLIDE_MS, easing = Accelerate)) { it } },
                ) { entry ->
                    val page = Page(nav, entry)
                    NowPlayingScreen(
                        player,
                        onBack = page::back,
                        playingOn = onPc?.pc?.name,
                        outputBadge = if (onPc != null) onPc.state?.output?.badge?.label else usbBadge(usb),
                        onPlayOn = { choosing = true },
                        onJam = if (onPc != null) ({ page.open(JAM) }) else null,
                        favourite = playingTrack?.let { lists.isFavourite(it) },
                        onFavourite = { playingTrack?.let { app.lists.setFavourite(it, !lists.isFavourite(it)) } },
                        onAddToPlaylist = playingTrack?.let { { open.adding = listOf(it) } },
                        sleep = sleep,
                        onSleep = { sleeping = true },
                        queueEditable = onPc == null,
                        firstPanel = if (queueInPanel) NowPlayingPanel.Queue else NowPlayingPanel.Lyrics,
                        // The sound processing works on Android's output only: never on a DAC or a PC.
                        effects = if (onPc == null && usbBadge(usb) == null) soundEffects(sound, playingTags) else null,
                        onPanel = { app.playbackSettings.setQueueInPanel(it == NowPlayingPanel.Queue) },
                        lyrics = {
                            val now = rememberLyricsNow(app)
                            LyricsBody(now.state, now.online, now.positionMs, player::seekTo)
                        },
                    )
                }
                page(nav, JAM) { page -> OwnerJamScreen(app, onBack = page::back) }
            }
        }
    }
    // What's in a PC's queue is the PC's: there's no adding to it from here.
    val queueable = onPc == null
    if (choosing) PlayOnSheet(remote, onDismiss = { choosing = false })
    if (sleeping) {
        SleepSheet(
            sleep = sleep,
            onMinutes = app.sleep::inMinutes,
            onEndOfTrack = app.sleep::atEndOfTrack,
            onCancel = app.sleep::cancel,
            onDismiss = { sleeping = false },
        )
    }
    open.trackMenu?.let { track ->
        val album = albumKey(track)?.let { index?.album(it) }
        val artist = track.artist?.let { index?.artistNamed(it) }
        TrackMenu(
            track = track,
            favourite = lists.isFavourite(track),
            hasAlbum = album != null,
            hasArtist = artist != null,
            queueable = queueable,
            onAction = { action ->
                when (action) {
                    TrackAction.PlayNext -> {
                        player.playNext(listOf(track))
                        queued(next = true, track.title)
                    }
                    TrackAction.AddToQueue -> {
                        player.addToQueue(listOf(track))
                        queued(next = false, track.title)
                    }
                    TrackAction.AddToPlaylist -> open.adding = listOf(track)
                    TrackAction.Favourite -> app.lists.setFavourite(track, !lists.isFavourite(track))
                    TrackAction.Album -> album?.let { nav.navigate(albumRoute(it.key)) }
                    TrackAction.Artist -> artist?.let { nav.navigate(artistRoute(it.key)) }
                    TrackAction.Folder -> nav.navigate(folderRoute(track.folder.trim('/')))
                }
            },
            onDismiss = { open.trackMenu = null },
        )
    }
    open.listMenu?.let { list ->
        ListMenu(
            list = list,
            queueable = queueable,
            onAction = { action ->
                when (action) {
                    ListAction.Play -> player.play(list.tracks, 0)
                    ListAction.Shuffle -> player.shuffle(list.tracks)
                    ListAction.PlayNext -> {
                        player.playNext(list.tracks)
                        queued(next = true, list.title)
                    }
                    ListAction.AddToQueue -> {
                        player.addToQueue(list.tracks)
                        queued(next = false, list.title)
                    }
                    ListAction.AddToPlaylist -> open.adding = list.tracks
                    ListAction.Album -> list.albumKey?.let { nav.navigate(albumRoute(it)) }
                }
            },
            onDismiss = { open.listMenu = null },
        )
    }
    open.adding?.let { tracks ->
        AddToPlaylistDialog(
            playlists = lists.playlists,
            count = tracks.size,
            onPick = { id ->
                open.adding = null
                app.lists.add(id, tracks)
                say(resources.getString(R.string.added_to, lists.playlist(id)?.name.orEmpty()))
            },
            onNew = {
                open.adding = null
                open.naming = tracks
            },
            onDismiss = { open.adding = null },
        )
    }
    open.naming?.let { tracks ->
        NameDialog(
            title = stringResource(R.string.new_playlist),
            initial = "",
            confirm = stringResource(R.string.create),
            onConfirm = { name ->
                open.naming = null
                val id = app.lists.create(name, tracks)
                if (tracks.isEmpty()) {
                    nav.navigate("playlist/$id")
                } else {
                    say(resources.getString(R.string.added_to, name))
                }
            },
            onDismiss = { open.naming = null },
        )
    }
}

/** The menus and questions over the pages, kept while the phone is turned. */
internal class OpenMenus : ViewModel() {
    /** The track, or the list, whose menu is open. */
    var trackMenu by mutableStateOf<Track?>(null)
    var listMenu by mutableStateOf<TrackList?>(null)

    /** Tracks waiting for a playlist to go to, and those of a new playlist waiting for its name. */
    var adding by mutableStateOf<List<Track>?>(null)
    var naming by mutableStateOf<List<Track>?>(null)
}

/** Screens that take the whole height: no mini player or navigation under them. */
private val FULL_SCREEN = setOf(NOW_PLAYING, JAM)

private const val FADE_MS = 300
private const val SLIDE_MS = 350

/** Material's emphasized easing: in fast and settle, or set off slowly and leave fast. */
private val Decelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
private val Accelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

/** Home, Search and Library, as on Windows; [tab] is the one the page on screen belongs to. */
@Composable
private fun BottomNavigation(tab: String, onGo: (String) -> Unit) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        listOf(
            Triple(HOME, Icons.Default.Home, R.string.home),
            Triple(SEARCH, Icons.Default.Search, R.string.search),
            Triple(LIBRARY, Icons.Default.LibraryMusic, R.string.library),
        ).forEach { (target, icon, label) ->
            NavigationBarItem(
                selected = tab == target,
                onClick = { onGo(target) },
                icon = { Icon(icon, null) },
                label = { Text(stringResource(label)) },
            )
        }
    }
}

/** The owner hears about the jam wherever they are in the app: who came and went, who asks to come back. */
@Composable
private fun JamNews(jam: PcJam?, messages: SnackbarHostState, onOpen: () -> Unit) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var last by remember { mutableStateOf<PcJam?>(null) }
    LaunchedEffect(jam) {
        val before = last
        last = jam
        if (before == null || jam == null) return@LaunchedEffect
        for (g in jam.guests.filter { g -> before.guests.none { it.id == g.id } }) {
            scope.launch { messages.showSnackbar(resources.getString(R.string.jam_joined, g.name)) }
        }
        for (g in before.guests.filter { g -> jam.guests.none { it.id == g.id } }) {
            scope.launch { messages.showSnackbar(resources.getString(R.string.jam_left, g.name)) }
        }
        for (r in jam.requests.filter { r -> before.requests.none { it.id == r.id } }) {
            scope.launch {
                val answer = messages.showSnackbar(
                    resources.getString(R.string.jam_request, r.name),
                    actionLabel = resources.getString(R.string.jam_open),
                    duration = SnackbarDuration.Long,
                )
                if (answer == SnackbarResult.ActionPerformed) onOpen()
            }
        }
    }
}

@Composable
internal fun AccessScreen(onAllowed: () -> Unit) {
    val context = LocalContext.current
    // Once Android stops asking ("don't ask again"), only the app's settings can change it.
    var askable by rememberSaveable { mutableStateOf(true) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        askable = context.findActivity()?.let { ActivityCompat.shouldShowRequestPermissionRationale(it, AUDIO_PERMISSION) } == true
        if (granted) onAllowed()
    }
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PixeltoneGlyph(Modifier.size(56.dp))
            Spacer(Modifier.height(24.dp))
            Text(stringResource(R.string.access_title), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(if (askable) R.string.access_text else R.string.access_denied),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
            if (askable) {
                Button(onClick = { request.launch(AUDIO_PERMISSION) }) { Text(stringResource(R.string.access_allow)) }
            } else {
                Button(onClick = { context.openAppSettings() }) { Text(stringResource(R.string.access_settings)) }
            }
        }
    }
}


