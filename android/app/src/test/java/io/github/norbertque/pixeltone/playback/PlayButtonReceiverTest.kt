package io.github.norbertque.pixeltone.playback

import android.app.Application
import android.content.Intent
import android.view.KeyEvent
import com.google.common.truth.Truth.assertThat
import io.github.norbertque.pixeltone.library.AUDIO_PERMISSION
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlayButtonReceiverTest {
    private val context = RuntimeEnvironment.getApplication()
    private val button = Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(context.packageName)
        .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))

    /** Whether a press of the button starts the playback service. */
    private fun starts(): Boolean {
        PlayButtonReceiver().onReceive(context, button)
        return shadowOf(context).nextStartedService?.component?.className == PlaybackService::class.java.name
    }

    @Test
    fun androidFindsOneReceiverForThePlayButton() {
        val found = context.packageManager.queryBroadcastReceivers(button, 0).map { it.activityInfo.name }
        // Media3 looks for exactly one: with two it takes none.
        assertThat(found).containsExactly(PlayButtonReceiver::class.java.name)
    }

    @Test
    fun theServiceStartsOnlyWithAQueueToPickUp() {
        shadowOf(context).grantPermissions(AUDIO_PERMISSION)
        assertThat(starts()).isFalse()
        val store = QueueStore(File(context.filesDir, "queue.json"))
        store.save(SavedQueue(emptyList(), 0, 0, 0, shuffle = false))
        assertThat(starts()).isFalse()
        store.save(SavedQueue(listOf(1, 2), 1, 5_000, 0, shuffle = false))
        assertThat(starts()).isTrue()
        // Nothing can be played without access to the files.
        shadowOf(context).denyPermissions(AUDIO_PERMISSION)
        assertThat(starts()).isFalse()
    }
}
