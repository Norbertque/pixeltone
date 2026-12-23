package io.github.norbertque.pixeltone.playback

import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver
import io.github.norbertque.pixeltone.library.mayReadAudio
import java.io.File

/**
 * Play pressed on headphones, or on the card Android keeps for the last player, after Pixeltone was
 * closed: starts the playback service, which picks the saved queue up
 * (`onPlaybackResumption`). With nothing to pick up it isn't started at all.
 */
@OptIn(UnstableApi::class)
class PlayButtonReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean =
        context.mayReadAudio() && QueueStore(File(context.filesDir, "queue.json")).load()?.trackIds?.isNotEmpty() == true
}
