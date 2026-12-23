package io.github.norbertque.pixeltone.playback

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.scale
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import io.github.norbertque.pixeltone.MainActivity
import io.github.norbertque.pixeltone.PixeltoneApp
import io.github.norbertque.pixeltone.library.ALBUM_COVERS
import io.github.norbertque.pixeltone.library.PlayCounter
import io.github.norbertque.pixeltone.R
import io.github.norbertque.pixeltone.library.Track
import io.github.norbertque.pixeltone.library.mayReadAudio
import io.github.norbertque.pixeltone.library.trackUri
import io.github.norbertque.pixeltone.remote.HandOverItem
import io.github.norbertque.pixeltone.remote.PairedPc
import io.github.norbertque.pixeltone.remote.PcCommand
import io.github.norbertque.pixeltone.remote.PcPlayer
import io.github.norbertque.pixeltone.remote.PhoneFileServer
import io.github.norbertque.pixeltone.remote.RemoteHost
import io.github.norbertque.pixeltone.remote.RemoteProtocol
import io.github.norbertque.pixeltone.remote.RemoteSession
import io.github.norbertque.pixeltone.usb.UsbAudioSink
import io.github.norbertque.pixeltone.usb.UsbDeviceVolumePlayer
import io.github.norbertque.pixeltone.usb.UsbExclusiveState
import io.github.norbertque.pixeltone.usbaudio.UsbAudioSession
import io.github.norbertque.pixeltone.widget.PlayerWidget
import io.github.norbertque.pixeltone.widget.WidgetState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Plays the queue in the background. Media3 shows the media notification and the lock screen
 * controls for it, takes the headset and Bluetooth buttons, and keeps the service in the
 * foreground while it plays.
 *
 * While playback is on a Pixeltone PC, the session runs [PcPlayer] instead of the phone's own
 * player, and the phone serves the handed-over tracks to the PC.
 *
 * With exclusive USB output on and a DAC ready, the phone's player is rebuilt to play into the
 * DAC directly ([UsbAudioSink], bit-perfect) and back to Android's output when the DAC goes;
 * the queue and position move with it.
 *
 * Cars (Android Auto, Android Automotive) look through the library here ([CarLibrary]), search
 * it, and play from it, by touch or by voice.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private val scope = MainScope()
    // Outlives the service, so the last save still reaches the disk; one write at a time.
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val app get() = application as PixeltoneApp
    private lateinit var store: QueueStore
    private lateinit var local: ExoPlayer
    private lateinit var pc: PcPlayer

    /** The DAC the phone's player plays into; null for Android's own output. */
    private var usbInUse: UsbAudioSession? = null

    /** Playback stopped because the DAC went away: it goes on when the DAC is back. */
    private var pausedByUnplug = false
    private val saver = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = saveSoon()
    }

    /** The phone's own listens go into the play history. */
    private val counter by lazy { PlayCounter(SystemClock::elapsedRealtime, record = app.history::record) }
    private val counting = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            counter.onTrack(trackOf(mediaItem), local.isPlaying, again = reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) = counter.onPlaying(isPlaying)

        // A jump back to the start (previous, a seek) is a new listen, as on Windows.
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            val restarted = reason == Player.DISCONTINUITY_REASON_SEEK && old.mediaItemIndex == new.mediaItemIndex &&
                new.positionMs < 1_500 && old.positionMs > 10_000
            if (restarted) counter.onTrack(trackOf(new.mediaItem), local.isPlaying, again = true)
        }
    }

    /** Now Playing's ReplayGain follows the tags of the session's track. */
    private val soundTags = object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) {
            app.sound.playingTags.value = replayGainTagsOf(audioFormatOf(tracks)?.metadata)
        }
    }

    /** The home-screen widget follows what the session plays. */
    private val widget = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (session?.player?.let { it === player || (it as? ForwardingPlayer)?.wrappedPlayer === player } != true) return
            if (events.containsAny(Player.EVENT_MEDIA_METADATA_CHANGED, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                updateWidget()
            }
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) updateHeart()
        }
    }

    /** What the widget shows now. */
    private var widgetState: WidgetState? = null

    private fun updateWidget() {
        val session = session ?: return
        val player = session.player
        val metadata = player.mediaMetadata
        val state = WidgetState(metadata.title?.toString(), metadata.artist?.toString(), player.isPlaying)
        widgetState = state
        PlayerWidget.update(this, state, cover = null)
        val cover = session.bitmapLoader.loadBitmapFromMetadata(metadata) ?: return
        cover.addListener(
            {
                val bitmap = runCatching { cover.get() }.getOrNull() ?: return@addListener
                // Skipped on while it loaded: that track's cover is on its way.
                if (widgetState != state) return@addListener
                // RemoteViews carry their bitmaps whole: a small one is plenty for the widget.
                PlayerWidget.update(this, state, bitmap.fitWithin(WIDGET_COVER_PX))
            },
            ContextCompat.getMainExecutor(this),
        )
    }

    /**
     * The heart in the notification and on the lock screen, for the phone's track that plays
     * (none for a PC's): filled while it's a favourite, and a press turns that over.
     */
    private fun updateHeart() {
        val session = session ?: return
        val track = if (session.player === pc) null else trackOf(local.currentMediaItem)
        val buttons = track?.let {
            val favourite = app.lists.lists.value.isFavourite(it)
            listOf(
                CommandButton.Builder(if (favourite) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
                    .setDisplayName(getString(if (favourite) R.string.unfavourite else R.string.favourite))
                    .setSessionCommand(FAVOURITE)
                    .setSlots(CommandButton.SLOT_FORWARD_SECONDARY)
                    .build(),
            )
        }
        session.setMediaButtonPreferences(buttons.orEmpty())
    }

    private fun trackOf(item: MediaItem?): Track? =
        item?.mediaId?.toLongOrNull()?.let { app.library.index.value?.track(it) }
    private var session: MediaLibrarySession? = null
    private var pendingSave: Job? = null

    /** The phone's queue, waiting for the PC to be connected to go over. */
    private var pendingHandOver: HandOver? = null

    /** Playback moves from the phone to a PC: what the phone plays when the PC answers goes over. */
    private var movingFromPhone = false

    private class HandOver(val items: List<MediaItem>, val start: Int, val positionMs: Long)

    override fun onCreate() {
        super.onCreate()
        store = QueueStore(File(filesDir, "queue.json"))
        local = buildPlayer(usb = null).also { attach(it, usb = null) }
        pc = PcPlayer(mainLooper, app.remote, app.library) { items, start, positionMs ->
            val request = HandOver(items, start, positionMs)
            // While it's being reconnected, it goes over once the PC is back.
            app.remote.connection.session.value?.let { if (!handOver(it.pc, request)) pendingHandOver = request }
        }
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, local, SessionCallback())
            .setSessionActivity(openApp)
            .setBitmapLoader(CacheBitmapLoader(AlbumArtBitmapLoader(this, app.remote)))
            .build()
        app.remote.host = object : RemoteHost {
            override fun playOn(pc: PairedPc) = moveTo(pc)

            override fun playHere() = takeBack()
        }
        scope.launch { app.remote.connection.session.collect(::follow) }
        scope.launch { app.usb.sessionLost.collect { lostDac() } }
        scope.launch { app.usb.state.collect(::followUsb) }
        scope.launch { app.sleep.state.collectLatest(::sleep) }
        scope.launch { app.playbackSettings.pauseOnUnplug.collect { local.setHandleAudioBecomingNoisy(usbInUse == null && it) } }
        scope.launch { app.lists.lists.collect { updateHeart() } }
        scope.launch { app.library.index.collect { updateHeart() } }
        scope.launch { app.remote.connection.trackEnds.collect { pcTrackEnded() } }
        pc.addListener(widget)
        scope.launch { restore() }
        scope.launch {
            app.sound.sound.map { it.crossfadeMs > 0 }.distinctUntilChanged().collectLatest { on -> if (on) watchCrossfade() }
        }
        running = this
    }

    /**
     * A play button pressed while Pixeltone wasn't running: Android wants the service in the
     * foreground within seconds, also when there turns out to be nothing to play.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Intent.ACTION_MEDIA_BUTTON && session?.player === local && local.mediaItemCount == 0) {
            val notifications = getSystemService(NotificationManager::class.java)
            notifications.createNotificationChannel(
                NotificationChannel(STARTING_CHANNEL, getString(R.string.starting_channel), NotificationManager.IMPORTANCE_LOW),
            )
            val starting = NotificationCompat.Builder(this, STARTING_CHANNEL)
                .setSmallIcon(R.drawable.ic_widget_play)
                .setContentTitle(getString(R.string.starting))
                .build()
            try {
                // Media3's own notification takes its place (they share the id) once something plays.
                ServiceCompat.startForeground(
                    this,
                    DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
                    starting,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
                holdsForeground = true
            } catch (_: IllegalStateException) {
                // Android doesn't allow it now, so it doesn't ask for it either.
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    /** [onStartCommand] put the service in the foreground, and nothing plays yet. */
    private var holdsForeground = false

    /** There's nothing to play after all. */
    private fun letForegroundGo() {
        if (!holdsForeground) return
        holdsForeground = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** A button of the widget's other than play (which may have to start the service first). */
    fun press(keyCode: Int) {
        val player = session?.player ?: return
        when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> player.seekToPrevious()
            KeyEvent.KEYCODE_MEDIA_NEXT -> player.seekToNext()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> player.pause()
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        save()
        if (app.playbackSettings.stopWhenSwipedAway.value) {
            pauseAllPlayersAndStopSelf()
        } else {
            super.onTaskRemoved(rootIntent)
        }
    }

    override fun onDestroy() {
        running = null
        endFade()
        spare?.release()
        spare = null
        save()
        counter.flush()
        app.remote.host = null
        app.remote.connection.end()
        app.remote.files.stop()
        session?.release()
        session = null
        pc.release()
        local.release()
        scope.cancel()
        super.onDestroy()
    }

    /* ------------------------------- Sleep timer ------------------------------- */

    private suspend fun sleep(sleep: Sleep) {
        local.pauseAtEndOfMediaItems = sleep is Sleep.EndOfTrack
        if (sleep is Sleep.At) {
            delay((sleep.endsAt - System.currentTimeMillis()).coerceAtLeast(0))
            // A PC out of reach right now is paused as soon as it's back.
            if (session?.player === pc) app.remote.connection.session.first { it == null || it.connected }
            session?.player?.pause()
            app.sleep.cancel()
        }
    }

    /** At the end of the track, the phone's player stops by itself ([ExoPlayer.setPauseAtEndOfMediaItems]). */
    private val stopAfterLocalTrack = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Playing again, on whatever output: the DAC coming back is nothing to wait for now.
            if (playWhenReady) pausedByUnplug = false
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && app.sleep.state.value == Sleep.EndOfTrack) {
                app.sleep.cancel()
            }
        }
    }

    /** A PC goes on to its next track: pause it there. */
    private fun pcTrackEnded() {
        if (app.sleep.state.value != Sleep.EndOfTrack || session?.player !== pc) return
        pc.pause()
        app.sleep.cancel()
    }

    /* ------------------------------ Broken tracks ------------------------------ */

    /** A track that can't be played (gone, damaged, of an unknown kind) is skipped, and the app says so, as on Windows. */
    private val skipBroken = object : Player.Listener {
        /** In a row, so a queue of nothing but broken tracks comes to an end. */
        private var skipped = 0

        override fun onPlayerError(error: PlaybackException) {
            val player = local
            player.currentMediaItem?.mediaMetadata?.title?.let { app.playbackErrors.tryEmit(getString(R.string.cant_play, it)) }
            // Only what's wrong with the track: with an output that fails, the next one would fail too.
            val ofTheTrack = error.errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED until PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
            if (ofTheTrack && player.hasNextMediaItem() && ++skipped < player.mediaItemCount) {
                player.seekToNextMediaItem()
                player.prepare()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                skipped = 0
                holdsForeground = false
            }
        }
    }

    /* --------------------------------- Shuffle --------------------------------- */

    /** While shuffled: the queue's tracks (their media ids) in their original order, else null. */
    private var original: List<String>? = null

    /** The phone's queue is in the order it plays: shuffling it moves its tracks (see Shuffle.kt). */
    private val shuffling = object : Player.Listener {
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            // After the event: the session's own listener can't take a queue that changes inside it.
            scope.launch { matchShuffle() }
        }
    }

    /** Shuffles the phone's queue, or puts it back in order, if it isn't as the shuffle mode says. */
    private fun matchShuffle() {
        val player = local
        val ids = idsOf(player)
        val before = original
        if (player.shuffleModeEnabled && before == null) {
            original = ids
            reorder(player, shuffledOrder(ids.size, player.currentMediaItemIndex))
        } else if (!player.shuffleModeEnabled && before != null) {
            original = null
            reorder(player, unshuffledOrder(ids, before))
        }
    }

    private fun idsOf(player: Player): List<String> = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }

    /** Puts [player]'s items in [order] (their indices now); the one that plays plays on. */
    private fun reorder(player: Player, order: List<Int>) {
        if (order.size < 2 || order == order.indices.toList()) return
        val items = List(player.mediaItemCount) { player.getMediaItemAt(it) }
        val current = player.currentMediaItemIndex
        val place = order.indexOf(current)
        player.removeMediaItems(current + 1, items.size)
        player.removeMediaItems(0, current)
        player.addMediaItems(0, order.take(place).map(items::get))
        player.addMediaItems(order.drop(place + 1).map(items::get))
    }

    /** A new queue as it goes to the session's player: already shuffled when [shuffle] is on. */
    private fun newQueue(
        items: List<MediaItem>,
        start: Int,
        positionMs: Long,
        shuffle: Boolean = local.shuffleModeEnabled,
    ): MediaSession.MediaItemsWithStartPosition {
        // A PC shuffles by itself; what it can't know is what a car asked for.
        val here = session?.player !== pc
        if (here) original = if (shuffle) items.map { it.mediaId } else null
        if (!shuffle || items.size < 2) return MediaSession.MediaItemsWithStartPosition(items, start, positionMs)
        val order = shuffledOrder(items.size, if (start in items.indices) start else items.indices.random())
        return MediaSession.MediaItemsWithStartPosition(order.map(items::get), 0, positionMs)
    }

    /* ------------------------------ Phone output ------------------------------ */

    /**
     * A phone player, into Android's output or straight into a USB DAC. It plays for the session
     * once [attach]ed; until then it's on its own (a crossfade's other player).
     */
    private fun buildPlayer(usb: UsbAudioSession?): ExoPlayer {
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean,
            ): AudioSink? =
                if (usb != null) {
                    // It takes float directly, so decoders hand over 24-bit sources whole. Bit-perfect:
                    // no sound processing on this path.
                    UsbAudioSink(usb, app.usb::onSinkFormatChanged, app.usb::onSessionDead)
                } else {
                    val processor = SoundProcessor { app.sound.sound.value }
                    val sink = DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                        .setAudioProcessorChain(DefaultAudioSink.DefaultAudioProcessorChain(processor))
                        .build()
                    SoundSink(sink, processor)
                }
        }
        return ExoPlayer.Builder(this, renderers)
            .setAudioAttributes(MUSIC, false)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
            // Shuffled or not, the queue plays in its own order ([shuffling] puts it in one).
            .apply { setShuffleOrder(ShuffleOrder.UnshuffledShuffleOrder(0)) }
    }

    /** [player] plays for the session: it's the one saved, counted, shown, and it handles audio focus. */
    private fun attach(player: ExoPlayer, usb: UsbAudioSession?) {
        // Audio focus: pause for calls and other players (never ducks on a DAC).
        player.setAudioAttributes(MUSIC, true)
        // Pause when headphones come out; a DAC played into directly isn't one of Android's
        // outputs (its unplugging pauses through the USB controller instead).
        player.setHandleAudioBecomingNoisy(usb == null && app.playbackSettings.pauseOnUnplug.value)
        player.pauseAtEndOfMediaItems = app.sleep.state.value == Sleep.EndOfTrack
        player.addListener(saver)
        player.addListener(counting)
        player.addListener(stopAfterLocalTrack)
        player.addListener(widget)
        player.addListener(soundTags)
        player.addListener(skipBroken)
        player.addListener(shuffling)
        soundTags.onTracksChanged(player.currentTracks)
    }

    /** [player] no longer plays for the session (it's being replaced, or fades out on its own). */
    private fun detach(player: ExoPlayer) {
        player.removeListener(saver)
        player.removeListener(counting)
        player.removeListener(stopAfterLocalTrack)
        player.removeListener(widget)
        player.removeListener(soundTags)
        player.removeListener(skipBroken)
        player.removeListener(shuffling)
        player.setAudioAttributes(MUSIC, false)
        player.setHandleAudioBecomingNoisy(false)
    }

    /** The phone's player as the session shows it: on a DAC, the volume keys turn the DAC's volume. */
    private fun localForSession(): Player = if (usbInUse != null) UsbDeviceVolumePlayer(local, app.usb) else local

    private fun followUsb(state: UsbExclusiveState) {
        val ready = state is UsbExclusiveState.Ready || state is UsbExclusiveState.Active
        val wanted = app.usb.activeSession.takeIf { ready }
        if (wanted === usbInUse) return
        // Switched off in Settings, the DAC is still there: the music goes on through Android.
        if (state !is UsbExclusiveState.Disabled && usbInUse?.isAlive == false) lostDac()
        switchOutput(wanted)
        if (wanted != null && pausedByUnplug) {
            pausedByUnplug = false
            val device = (state as? UsbExclusiveState.Ready)?.device ?: (state as? UsbExclusiveState.Active)?.device
            if (device != null && app.usbSettings.rememberedDevices.value[device.key]?.autoResume != false) local.play()
        }
    }

    /** The DAC was unplugged (or stopped answering) while the phone played into it. */
    private fun lostDac() {
        if (usbInUse == null) return
        if (local.playWhenReady) {
            pausedByUnplug = true
            local.pause()
        }
    }

    /** A new phone player for the output, taking over the queue, position and modes. */
    private fun switchOutput(usb: UsbAudioSession?) {
        endFade()
        spare?.release()
        spare = null
        val old = local
        val next = buildPlayer(usb).also { attach(it, usb) }
        if (old.mediaItemCount > 0) {
            next.setMediaItems(List(old.mediaItemCount) { old.getMediaItemAt(it) }, old.currentMediaItemIndex, old.currentPosition)
        }
        next.repeatMode = old.repeatMode
        next.shuffleModeEnabled = old.shuffleModeEnabled
        next.prepare()
        next.playWhenReady = old.playWhenReady
        local = next
        usbInUse = usb
        session?.let { if (it.player !== pc) it.player = localForSession() }
        updateWidget()
        updateHeart()
        detach(old)
        old.release()
    }

    /* -------------------------------- Crossfade -------------------------------- */

    /** The phone's other player: the next track waits on it, paused, before a crossfade. */
    private var spare: ExoPlayer? = null

    /** The player of the track fading out during a crossfade, and the fade. */
    private var fading: ExoPlayer? = null
    private var fade: Job? = null

    /** A few times a second: should the track that plays fade into the next one ([crossfadeStep])? */
    private suspend fun watchCrossfade() {
        while (true) {
            delay(if (local.isPlaying) 100 else 500)
            // On a DAC tracks stay gapless and bit-perfect; a PC crossfades by itself.
            if (fade?.isActive == true || usbInUse != null || session?.player === pc) continue
            val player = local
            val next = player.nextMediaItemIndex
            val step = crossfadeStep(
                sound = app.sound.sound.value,
                playing = player.isPlaying,
                positionMs = player.currentPosition,
                durationMs = player.duration.takeIf { it != C.TIME_UNSET } ?: 0,
                hasNext = next != C.INDEX_UNSET,
                repeatsOne = player.repeatMode == Player.REPEAT_MODE_ONE,
                stopsAtEnd = app.sleep.state.value == Sleep.EndOfTrack,
                currentAlbum = player.currentMediaItem?.mediaMetadata?.albumTitle?.toString(),
                nextAlbum = if (next == C.INDEX_UNSET) null else player.getMediaItemAt(next).mediaMetadata.albumTitle?.toString(),
            )
            when (step) {
                CrossfadeStep.None -> Unit
                CrossfadeStep.Prepare -> readySpare(player, next)
                // A next track that can't be played isn't faded into: it's skipped when its turn comes.
                is CrossfadeStep.Start -> if (readySpare(player, next).playerError == null) crossfade(player, next, step.fadeMs)
            }
        }
    }

    /** The other player with [from]'s queue and modes, paused at the start of track [next]. */
    private fun readySpare(from: ExoPlayer, next: Int): ExoPlayer {
        val spare = spare ?: buildPlayer(usb = null).also { spare = it }
        val same = spare.mediaItemCount == from.mediaItemCount && spare.currentMediaItemIndex == next &&
            (0 until from.mediaItemCount).all { spare.getMediaItemAt(it).mediaId == from.getMediaItemAt(it).mediaId }
        if (!same) {
            spare.setMediaItems(List(from.mediaItemCount) { from.getMediaItemAt(it) }, next, 0)
            spare.volume = 0f
            spare.playWhenReady = false
            spare.prepare()
        }
        // They may have been changed since it was made ready.
        spare.repeatMode = from.repeatMode
        spare.shuffleModeEnabled = from.shuffleModeEnabled
        return spare
    }

    /**
     * Track [next] starts on the other player and the two blend over [fadeMs], at equal power.
     * The session goes on with the next track at once (notification, history, saved queue); the
     * track that ends fades out on its own player and stops at its end.
     */
    private fun crossfade(outgoing: ExoPlayer, next: Int, fadeMs: Long) {
        val incoming = readySpare(outgoing, next)
        spare = null
        detach(outgoing)
        outgoing.pauseAtEndOfMediaItems = true
        attach(incoming, usb = null)
        counter.onTrack(trackOf(incoming.currentMediaItem), playing = true)
        incoming.volume = 0f
        incoming.play()
        local = incoming
        session?.player = localForSession()
        updateWidget()
        updateHeart()
        saveSoon()
        fading = outgoing
        fade = scope.launch {
            val start = SystemClock.elapsedRealtime()
            while (true) {
                val fraction = (SystemClock.elapsedRealtime() - start).toFloat() / fadeMs
                // A pause, a skip, a call that takes the audio, or the outgoing track's end finishes the blend at once.
                val silenced = incoming.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
                if (fraction >= 1f || silenced || !incoming.playWhenReady || incoming.currentMediaItemIndex != next || !outgoing.playWhenReady) break
                val (out, inc) = crossfadeVolumes(fraction)
                outgoing.volume = out
                incoming.volume = inc
                delay(FADE_STEP_MS)
            }
            fade = null
            endFade()
        }
    }

    /** The track that faded out stops; its player waits for the next crossfade. */
    private fun endFade() {
        fade?.cancel()
        fade = null
        val outgoing = fading ?: return
        fading = null
        outgoing.stop()
        outgoing.clearMediaItems()
        outgoing.volume = 1f
        outgoing.pauseAtEndOfMediaItems = false
        local.volume = 1f
        if (spare == null) spare = outgoing else outgoing.release()
    }

    /* ----------------------------- Phone and PC ----------------------------- */

    /**
     * The session runs whichever player has the playback: the PC's once it has answered. Until
     * then (and when it never does) the phone goes on as it was.
     */
    private fun follow(remote: RemoteSession?) {
        val session = session ?: return
        val onPc = remote?.reached == true
        if (onPc && session.player !== pc) {
            if (movingFromPhone) {
                movingFromPhone = false
                pendingHandOver = phoneQueue()
            }
            local.pause()
            pausedByUnplug = false
            session.player = pc
            updateWidget()
            updateHeart()
        } else if (!onPc && session.player === pc) {
            session.player = localForSession()
            updateWidget()
            updateHeart()
        }
        if (remote == null) {
            app.remote.files.stop()
            pendingHandOver = null
            movingFromPhone = false
        }
        if (remote?.connected == true) {
            pendingHandOver?.let { if (handOver(remote.pc, it)) pendingHandOver = null }
        }
    }

    /** The phone's queue and where it is, to go over to a PC; null when it's empty. */
    private fun phoneQueue(): HandOver? =
        if (local.mediaItemCount > 0) {
            HandOver(List(local.mediaItemCount) { local.getMediaItemAt(it) }, local.currentMediaItemIndex, local.currentPosition)
        } else {
            null
        }

    /**
     * Moves playback to [target]: once it answers, the phone's queue and position go over and
     * the phone pauses; until then the phone plays on.
     */
    private fun moveTo(target: PairedPc) {
        val connection = app.remote.connection
        val current = connection.session.value?.takeIf { it.reached }
        if (current?.pc?.id == target.id) {
            // It plays there already: connect again only if it's lost (it may have a new address).
            if (!current.connected) connection.begin(target)
            return
        }
        movingFromPhone = current == null
        pendingHandOver = when {
            // From one PC to another: whatever played goes on there, if it was the phone's.
            current != null -> phoneTracksOn(current)?.also { connection.send(PcCommand.simple("pause")) }
            else -> null
        }
        app.remote.files.start()
        connection.begin(target)
    }

    /** The phone's tracks in the queue of the PC that [remote] follows, and where it is in them; null without any. */
    private fun phoneTracksOn(remote: RemoteSession): HandOver? {
        val index = app.library.index.value ?: return null
        val rows = pc.rows.mapNotNull { row -> app.remote.files.trackIdIn(row.path)?.let(index::track)?.let { row.id to it } }
        if (rows.isEmpty()) return null
        // By the row, not the track: it can be in the queue twice.
        val playing = rows.indexOfFirst { it.first == remote.state?.currentId }
        return HandOver(
            rows.map { it.second.toMediaItem() },
            playing.coerceAtLeast(0),
            if (playing >= 0) app.remote.connection.positionNow() else 0,
        )
    }

    /** Sends a queue of phone tracks to the PC; false when it can't go yet. */
    private fun handOver(target: PairedPc, request: HandOver): Boolean {
        val address = app.remote.connection.phoneAddress ?: PhoneFileServer.addressTowards(target.host, target.port) ?: return false
        app.remote.files.start()
        val index = app.library.index.value
        // The PC takes so many tracks at most: a window around the one to play.
        val from = (request.start - RemoteProtocol.MAX_HAND_OVER / 2).coerceIn(0, maxOf(0, request.items.size - RemoteProtocol.MAX_HAND_OVER))
        val window = request.items.drop(from).take(RemoteProtocol.MAX_HAND_OVER)
        val items = window.mapNotNull { item ->
            val id = item.mediaId.toLongOrNull() ?: return@mapNotNull null
            val track = index?.track(id)
            HandOverItem(
                url = app.remote.files.trackUrl(address, id),
                artUrl = track?.let { app.remote.files.coverUrl(address, it.albumId) },
                title = track?.title ?: item.mediaMetadata.title?.toString(),
                artist = track?.artist ?: item.mediaMetadata.artist?.toString(),
                album = track?.album ?: item.mediaMetadata.albumTitle?.toString(),
                durationMs = track?.durationMs,
            )
        }
        if (items.isEmpty()) return true
        val repeat = when (local.repeatMode) {
            Player.REPEAT_MODE_ALL -> "all"
            Player.REPEAT_MODE_ONE -> "one"
            else -> "off"
        }
        return app.remote.connection.send(
            PcCommand.load(items, (request.start - from).coerceIn(0, items.lastIndex), request.positionMs, play = true, repeat = repeat),
        )
    }

    /**
     * Brings playback back to the phone and pauses the PC. If the PC was playing a phone track,
     * the phone goes on with the PC's queue of phone tracks from there; else the phone's player
     * is as it was left.
     */
    private fun takeBack() {
        val connection = app.remote.connection
        val remote = connection.session.value ?: return
        val phoneTrackPlays = remote.state?.track?.path?.let(app.remote.files::trackIdIn) != null
        val queue = phoneTracksOn(remote).takeIf { phoneTrackPlays }
        val wasPlaying = remote.state?.isPlaying == true
        // A PC that never answered plays its own music on: this phone had nothing to do with it.
        if (remote.reached) connection.send(PcCommand.simple("pause"))
        connection.end()
        if (queue != null) {
            local.setMediaItems(queue.items, queue.start, queue.positionMs)
            if (local.shuffleModeEnabled) original = idsOf(local)
            local.prepare()
            if (wasPlaying) local.play()
        }
    }

    /* ---------------------------------- Cars ---------------------------------- */

    /** The library's top as cars get it: what they show is rows, unless a tab says covers. */
    private val carRoot: LibraryParams =
        LibraryParams.Builder()
            .setExtras(
                Bundle().apply {
                    putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
                    putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
                },
            )
            .build()

    /** The lists cars opened (the latest [MAX_BROWSED]): they hear when those change. */
    private val browsed = LinkedHashSet<String>()
    private var watchingCars = false

    /**
     * Who may look through the library: Pixeltone itself, Android Auto and cars, and what
     * Android trusts with media (the system's media controls, Assistant, Bluetooth). A
     * controller names its package itself, so Pixeltone is known by its uid, and a car counts
     * only when the package it names really is the caller's.
     */
    private fun mayBrowse(session: MediaSession, controller: MediaSession.ControllerInfo): Boolean =
        isOwn(controller) || controller.isTrusted ||
            ((session.isAutoCompanionController(controller) || session.isAutomotiveController(controller)) && isWhoItSays(controller))

    private fun isOwn(controller: MediaSession.ControllerInfo): Boolean = controller.uid == Process.myUid()

    private fun isWhoItSays(controller: MediaSession.ControllerInfo): Boolean =
        packageManager.getPackagesForUid(controller.uid)?.contains(controller.packageName) == true

    /**
     * Someone else looks through the library (a car, the system's media controls): it may open
     * the covers, and what it shows follows the library's changes.
     */
    private fun browserConnected(controller: MediaSession.ControllerInfo) {
        try {
            grantUriPermission(controller.packageName, ALBUM_COVERS, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        } catch (_: RuntimeException) {
            // No package of that name (a controller that didn't say who it is): no covers for it.
        }
        if (watchingCars) return
        watchingCars = true
        scope.launch {
            combine(app.library.index, app.lists.lists, app.mixes, app.history.listens, app.librarySettings.albumSort) { _, _, _, _, _ -> }
                .drop(1)
                .collectLatest {
                    // A burst of changes (MediaStore scanning, a track that ends) tells them once.
                    delay(CAR_CHANGES_MS)
                    notifyCars()
                }
        }
    }

    private suspend fun notifyCars() {
        val session = session ?: return
        val car = carLibraryNow() ?: return
        val opened = browsed.toList()
        // Off the main thread: a list is built whole to know how long it is.
        val counts = withContext(Dispatchers.Default) { opened.map { car.children(it)?.size ?: 0 } }
        opened.forEachIndexed { i, id -> session.notifyChildrenChanged(id, counts[i], null) }
    }

    /** The library as cars see it now; null until it has been read. */
    private fun carLibraryNow(): CarLibrary? {
        val index = app.library.index.value ?: return null
        return CarLibrary(this, index, app.lists.lists.value, app.mixes.value, app.history.listens.value.orEmpty(), app.librarySettings.albumSort.value)
    }

    /** The library as cars see it, once it has been read (and today's mixes made); null when the app may not read music. */
    private fun carLibrary(): ListenableFuture<CarLibrary?> {
        if (!mayReadAudio()) return Futures.immediateFuture(null)
        app.library.start()
        carLibraryNow()?.let { if (app.mixes.value != null) return Futures.immediateFuture(it) }
        val result = SettableFuture.create<CarLibrary?>()
        scope.launch {
            withTimeoutOrNull(LIBRARY_WAIT_MS) { app.library.index.filterNotNull().first() }
            withTimeoutOrNull(MIXES_WAIT_MS) { app.mixes.filterNotNull().first() }
            result.set(carLibraryNow())
        }
        return result
    }

    /** [use] on the library as cars see it; an error a car can show when the app may not read music. */
    private fun <T : Any> withCarLibrary(use: (CarLibrary) -> LibraryResult<T>): ListenableFuture<LibraryResult<T>> =
        Futures.transform(
            carLibrary(),
            { car: CarLibrary? ->
                if (car != null) {
                    use(car)
                } else {
                    LibraryResult.ofError(SessionError(SessionError.ERROR_PERMISSION_DENIED, getString(R.string.car_no_access)))
                }
            },
            ContextCompat.getMainExecutor(this),
        )

    /* ------------------------------ Saved queue ------------------------------ */

    private fun saveSoon() {
        pendingSave?.cancel()
        pendingSave = scope.launch {
            delay(1_000)
            save()
        }
    }

    private fun save() {
        pendingSave?.cancel()
        if (!::local.isInitialized) return
        // Stopped before the saved queue was back: it's still the one to keep.
        if (!restored && local.mediaItemCount == 0) return
        val queue = SavedQueue(
            trackIds = List(local.mediaItemCount) { local.getMediaItemAt(it).mediaId.toLongOrNull() ?: -1L },
            index = local.currentMediaItemIndex,
            positionMs = local.currentPosition,
            repeatMode = local.repeatMode,
            shuffle = local.shuffleModeEnabled,
            original = original?.map { it.toLongOrNull() ?: -1L },
        )
        writes.launch { store.save(queue) }
    }

    /** Puts the saved queue back, paused, unless something is playing already. */
    private suspend fun restore() {
        if (local.mediaItemCount > 0) return
        val saved = withContext(Dispatchers.IO) { store.load() }
        if (saved == null) {
            restored = true
            return
        }
        val resumed = resume(saved) ?: return
        restored = true
        // The player may have been rebuilt meanwhile (a DAC came up): the one in use now.
        val player = local
        if (player.mediaItemCount > 0) return
        player.setMediaItems(resumed.mediaItems, resumed.startIndex, resumed.startPositionMs)
        restoreModes(saved)
        player.prepare()
    }

    /** The saved queue is back, or there was none: from now on an empty queue is one to save. */
    private var restored = false

    private fun restoreModes(saved: SavedQueue) {
        local.repeatMode = saved.repeatMode
        // With its original order known the queue is shuffled already, and stays as it was.
        original = saved.original?.takeIf { saved.shuffle }?.map(Long::toString)
        local.shuffleModeEnabled = saved.shuffle
    }

    /** The saved queue as playable items, without the tracks that left the phone since. */
    private suspend fun resume(saved: SavedQueue): MediaSession.MediaItemsWithStartPosition? {
        if (!mayReadAudio()) return null
        val library = app.library
        library.start()
        val index = library.index.filterNotNull().first()
        val kept = saved.trackIds.withIndex().mapNotNull { (i, id) -> index.track(id)?.let { i to it } }
        if (kept.isEmpty()) return null
        val start = kept.indexOfFirst { it.first == saved.index }
        return MediaSession.MediaItemsWithStartPosition(
            kept.map { it.second.toMediaItem() },
            start.coerceAtLeast(0),
            if (start >= 0) saved.positionMs else 0,
        )
    }

    private inner class SessionCallback : MediaLibrarySession.Callback {
        // Controllers (the notification, the lock screen, a car) may press the heart; only some see the library.
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val browses = mayBrowse(session, controller)
            if (browses && !isOwn(controller)) browserConnected(controller)
            val commands = if (browses) {
                MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
            } else {
                MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
            }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands.buildUpon().add(FAVOURITE).build())
                .build()
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(CarLibrary.root(this@PlaybackService), carRoot))

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            withCarLibrary { car ->
                car.item(mediaId)?.let { LibraryResult.ofItem(it, null) } ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            browsed.remove(parentId)
            browsed.add(parentId)
            if (browsed.size > MAX_BROWSED) browsed.remove(browsed.first())
            return withCarLibrary { car ->
                car.children(parentId)?.let { LibraryResult.ofItemList(it.page(page, pageSize), params) }
                    ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            }
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> =
            withCarLibrary { car ->
                session.notifySearchResultChanged(browser, query, car.search(query).size, params)
                LibraryResult.ofVoid()
            }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            withCarLibrary { car -> LibraryResult.ofItemList(car.search(query).page(page, pageSize), params) }

        // A car plays a track of a list (the whole list, from it), a Shuffle, or what was asked for aloud.
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val item = mediaItems.singleOrNull()
            val spoken = item?.let(::spokenRequestOf)
            val carId = item?.mediaId?.takeIf(::isCarId)
            if (spoken == null && carId == null) {
                return Futures.transform(
                    super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs),
                    { queue -> newQueue(queue.mediaItems, queue.startIndex, queue.startPositionMs, shuffle = mediaSession.player !== pc && local.shuffleModeEnabled) },
                    // At once: what the controller asks for next comes after the new queue.
                    MoreExecutors.directExecutor(),
                )
            }
            return Futures.transform(
                carLibrary(),
                { car ->
                    val pick = car?.let { if (carId != null) it.pick(carId) else it.spoken(checkNotNull(spoken)) }
                    if (pick == null) {
                        val message = if (car == null) getString(R.string.car_no_access) else getString(R.string.car_nothing_found, spoken?.query ?: carId)
                        mediaSession.sendError(controller, SessionError(SessionError.ERROR_BAD_VALUE, message))
                        throw IllegalArgumentException(message)
                    }
                    mediaSession.player.shuffleModeEnabled = pick.shuffle
                    newQueue(pick.tracks.map { it.toMediaItem() }, pick.start, 0, pick.shuffle)
                },
                ContextCompat.getMainExecutor(this@PlaybackService),
            )
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction != FAVOURITE.customAction) return super.onCustomCommand(session, controller, customCommand, args)
            val track = if (session.player === pc) null else trackOf(local.currentMediaItem)
            track?.let { app.lists.setFavourite(it, !app.lists.lists.value.isFavourite(it)) }
            return Futures.immediateFuture(SessionResult(if (track != null) SessionResult.RESULT_SUCCESS else SessionError.ERROR_BAD_VALUE))
        }

        // Items from a controller arrive without their file address: it follows from the track id
        // (or, for a car's, from where the item is in the library).
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> {
            fun added(car: CarLibrary?): List<MediaItem> =
                mediaItems.flatMap { item ->
                    when {
                        item.localConfiguration != null -> listOf(item)
                        isCarId(item.mediaId) -> car?.tracks(item.mediaId).orEmpty().map { it.toMediaItem() }
                        else -> listOfNotNull(item.mediaId.toLongOrNull()?.let { item.buildUpon().setUri(trackUri(it)).build() })
                    }
                }
            if (mediaItems.none { it.localConfiguration == null && isCarId(it.mediaId) }) return Futures.immediateFuture(added(null))
            return Futures.transform(carLibrary(), ::added, ContextCompat.getMainExecutor(this@PlaybackService))
        }

        // Play pressed on headphones or in the system's media controls after the app was closed.
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            scope.launch {
                val saved = withContext(Dispatchers.IO) { store.load() }
                val resumed = saved?.let { resume(it) }
                if (resumed != null) {
                    if (isForPlayback) restoreModes(saved)
                    result.set(resumed)
                } else {
                    result.setException(IllegalStateException("No saved queue"))
                    letForegroundGo()
                }
            }
            return result
        }
    }

    companion object {
        /** The service while it runs, for the widget's buttons. */
        var running: PlaybackService? = null
            private set
    }
}

private const val WIDGET_COVER_PX = 256

/** The notification while a play button starts Pixeltone; Media3's takes its place. */
private const val STARTING_CHANNEL = "starting"

/** How long a car waits for the library to be read, and then for today's mixes. */
private const val LIBRARY_WAIT_MS = 20_000L
private const val MIXES_WAIT_MS = 5_000L

/** Changes to the library reach cars this long after the last of a burst. */
private const val CAR_CHANGES_MS = 1_000L

/** Cars hear about changes to the lists they opened last, so many of them. */
private const val MAX_BROWSED = 64

/** Page [page] of [pageSize] items (cars without pages ask for one of every item). */
private fun <T> List<T>.page(page: Int, pageSize: Int): List<T> {
    val from = page.toLong() * pageSize
    return if (page < 0 || pageSize <= 0 || from >= size) emptyList() else subList(from.toInt(), minOf(size.toLong(), from + pageSize).toInt())
}

/** How often a crossfade's volumes move. */
private const val FADE_STEP_MS = 30L

private val MUSIC = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()

/** The heart's command: the track that plays goes in or out of favourites. */
private val FAVOURITE = SessionCommand("io.github.norbertque.pixeltone.FAVOURITE", Bundle.EMPTY)

/** At most [px] on its longer side. */
private fun Bitmap.fitWithin(px: Int): Bitmap {
    val factor = px.toFloat() / maxOf(width, height)
    return if (factor >= 1f) this else scale((width * factor).toInt().coerceAtLeast(1), (height * factor).toInt().coerceAtLeast(1))
}
