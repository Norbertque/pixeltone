package io.github.norbertque.pixeltone.playback

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import io.github.norbertque.pixeltone.PixeltoneApp
import io.github.norbertque.pixeltone.library.trackUri
import io.mockk.mockk
import java.io.File
import java.io.FileNotFoundException
import java.time.Duration
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

/** The playback service with its real players: the queue's order, broken tracks, what's saved. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackServiceTest {
    private val app = RuntimeEnvironment.getApplication() as PixeltoneApp
    private val queueFile = File(app.filesDir, "queue.json")
    private var service: ServiceController<PlaybackService>? = null

    /** MediaStore with ten seconds of silence for every track but [MISSING]. */
    class Music : ContentProvider() {
        override fun onCreate() = true

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (uri.lastPathSegment == "$MISSING") throw FileNotFoundException(uri.toString())
            val wav = File(context!!.cacheDir, "silence.wav")
            if (!wav.exists()) wav.writeBytes(silence(seconds = 10))
            return ParcelFileDescriptor.open(wav, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun getType(uri: Uri) = "audio/wav"
        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    @Before
    fun music() {
        Robolectric.buildContentProvider(Music::class.java).create(ProviderInfo().apply { authority = "media" })
    }

    @After
    fun stop() {
        service?.destroy()
    }

    private fun start(): Player {
        val started = Robolectric.buildService(PlaybackService::class.java).create()
        service = started
        idle()
        return checkNotNull(started.get().onGetSession(mockk<MediaSession.ControllerInfo>())).player
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitFor(done: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (!done()) {
            check(System.currentTimeMillis() < until) { "Timed out" }
            // Robolectric's clock stands still by itself, and the player's thread waits for it.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(5)
        }
    }

    private fun items(vararg ids: Long) = ids.map {
        MediaItem.Builder().setMediaId("$it").setUri(trackUri(it))
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Track $it").build()).build()
    }

    private fun queueOf(player: Player) = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId.toLong() }

    /** The tracks in the order they'd play from here on. */
    private fun comingUp(player: Player): List<Long> {
        val timeline = player.currentTimeline
        return generateSequence(player.currentMediaItemIndex) { i ->
            timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled).takeIf { it >= 0 }
        }.map { player.getMediaItemAt(it).mediaId.toLong() }.toList()
    }

    @Test
    fun `shuffled, every track plays, and turning it off brings the order back`() {
        val player = start()
        val all = (1L..30L).toList()
        player.setMediaItems(items(*all.toLongArray()), 12, 0)
        player.shuffleModeEnabled = true
        idle()
        assertEquals(13L, comingUp(player).first())
        assertEquals(all, comingUp(player).sorted())
        // The queue shows what comes: it is in the order it plays.
        assertEquals(comingUp(player), queueOf(player))

        player.shuffleModeEnabled = false
        idle()
        assertEquals(all, queueOf(player))
        assertEquals(12, player.currentMediaItemIndex)
    }

    @Test
    fun `Play next plays next in a shuffled queue`() {
        val player = start()
        player.setMediaItems(items(1, 2, 3, 4, 5, 6), 5, 0)
        player.shuffleModeEnabled = true
        idle()
        player.addMediaItems(player.currentMediaItemIndex + 1, items(77))
        player.addMediaItems(items(88))
        idle()
        assertEquals(77L, comingUp(player)[1])
        assertEquals(88L, comingUp(player).last())
        player.shuffleModeEnabled = false
        idle()
        assertEquals(listOf(1L, 2, 3, 4, 5, 6, 77, 88), queueOf(player))
    }

    @kotlin.OptIn(DelicateCoroutinesApi::class)
    @Test
    fun `a track that can't be played is skipped, and the app says so`() {
        val said = ArrayList<String>()
        val listening = GlobalScope.launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { app.playbackErrors.collect { said += it } }
        val player = start()
        // Written down as it starts: Robolectric swallows sound at once, so a track may be over by the time the wait looks.
        val played = ArrayList<String?>()
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) played += player.currentMediaItem?.mediaId
            }
        })
        player.setMediaItems(items(MISSING, 2, 3))
        player.prepare()
        player.play()
        waitFor { played.isNotEmpty() }
        listening.cancel()
        assertEquals("2", played.first())
        assertEquals(listOf("Can’t play “Track $MISSING”."), said)
    }

    @Test
    fun `a queue of broken tracks comes to an end`() {
        val player = start()
        player.repeatMode = Player.REPEAT_MODE_ALL
        player.setMediaItems(items(MISSING, MISSING, MISSING))
        player.prepare()
        player.play()
        waitFor { player.playbackState == Player.STATE_IDLE && player.currentMediaItemIndex == 2 }
        idle()
        assertFalse(player.isPlaying)
    }

    @Test
    fun `the saved queue outlives a service that never got to it`() {
        // Without the permission to read music there's nothing to put back yet.
        val saved = SavedQueue(listOf(5, 6, 7), index = 1, positionMs = 42_000, repeatMode = Player.REPEAT_MODE_ALL, shuffle = false)
        QueueStore(queueFile).save(saved)
        start()
        service?.destroy()
        service = null
        Thread.sleep(300)
        assertEquals(saved, QueueStore(queueFile).load())
    }

    @Test
    fun `a play button with nothing to play still puts the service in the foreground`() {
        queueFile.delete()
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        service = controller
        val press = Intent(app as Application, PlaybackService::class.java).setAction(Intent.ACTION_MEDIA_BUTTON)
            .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
        controller.get().onStartCommand(press, 0, 1)
        // Else Android ends the app: ForegroundServiceDidNotStartInTimeException.
        assertNotNull(shadowOf(controller.get()).lastForegroundNotification)
        waitFor { shadowOf(controller.get()).isStoppedBySelf }
        assertTrue(shadowOf(controller.get()).isForegroundStopped)
    }

    private companion object {
        const val MISSING = 404L

        /** 16-bit mono at 8 kHz. */
        fun silence(seconds: Int): ByteArray {
            val data = seconds * 8_000 * 2
            val out = java.nio.ByteBuffer.allocate(44 + data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            out.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
            out.putShort(1).putShort(1).putInt(8_000).putInt(16_000).putShort(2).putShort(16)
            out.put("data".toByteArray()).putInt(data)
            return out.array()
        }
    }
}
