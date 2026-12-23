package io.github.norbertque.pixeltone.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.view.KeyEvent
import android.widget.RemoteViews
import androidx.core.content.edit
import io.github.norbertque.pixeltone.MainActivity
import io.github.norbertque.pixeltone.R
import io.github.norbertque.pixeltone.playback.PlaybackService

/** What the widget shows; kept so a widget placed while nothing plays shows the last track. */
data class WidgetState(val title: String?, val artist: String?, val playing: Boolean)

/**
 * The home-screen widget: the cover, title and artist, and previous / play-pause / next. Its
 * play button goes to the playback service as a media button, so it works with the app closed; the
 * others only make sense while the service runs (and would crash Pixeltone if they started it:
 * Android wants a service started this way to play). The service sends it what plays (also on a PC).
 */
class PlayerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val (state, cover) = shown ?: (load(context) to null)
        manager.updateAppWidget(ids, views(context, state, cover))
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_PRESS) return super.onReceive(context, intent)
        val service = PlaybackService.running
        if (service != null) {
            service.press(intent.getIntExtra(KEY, 0))
        } else {
            // Android ended Pixeltone since: nothing plays, so the button to press is play.
            update(context, load(context), cover = null)
        }
    }

    companion object {
        /** Shows [state] (and [cover], once loaded) on every Pixeltone widget there is. */
        fun update(context: Context, state: WidgetState, cover: Bitmap?) {
            save(context, state)
            shown = state to cover
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, PlayerWidget::class.java))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, views(context, state, cover))
        }

        internal fun views(context: Context, state: WidgetState, cover: Bitmap?) =
            RemoteViews(context.packageName, R.layout.widget_player).apply {
                setTextViewText(R.id.widget_title, state.title ?: context.getString(R.string.app_name))
                setTextViewText(R.id.widget_artist, state.artist ?: context.getString(R.string.widget_idle))
                if (cover != null) {
                    setImageViewBitmap(R.id.widget_cover, cover)
                } else {
                    setImageViewResource(R.id.widget_cover, R.drawable.widget_cover_placeholder)
                }
                setImageViewResource(R.id.widget_play, if (state.playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play)
                setContentDescription(R.id.widget_play, context.getString(if (state.playing) R.string.pause else R.string.play))
                setOnClickPendingIntent(R.id.widget_open, openApp(context))
                val play = when {
                    // Nothing has played yet: the play button opens the app instead.
                    state.title == null -> openApp(context)
                    state.playing -> press(context, KeyEvent.KEYCODE_MEDIA_PAUSE)
                    else -> play(context)
                }
                setOnClickPendingIntent(R.id.widget_play, play)
                setOnClickPendingIntent(R.id.widget_previous, press(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS))
                setOnClickPendingIntent(R.id.widget_next, press(context, KeyEvent.KEYCODE_MEDIA_NEXT))
            }

        /** What the widgets show, as long as the app runs: a widget added now starts with it. */
        private var shown: Pair<WidgetState, Bitmap?>? = null

        private fun openApp(context: Context): PendingIntent =
            PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        /** A media button for the session, the way Media3's notification sends them; it starts the service if need be. */
        private fun play(context: Context): PendingIntent {
            val keyCode = KeyEvent.KEYCODE_MEDIA_PLAY
            val intent = Intent(context, PlaybackService::class.java)
                .setAction(Intent.ACTION_MEDIA_BUTTON)
                .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            return PendingIntent.getForegroundService(
                context,
                keyCode,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        /** A button for the service that runs ([onReceive]). */
        private fun press(context: Context, keyCode: Int): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                keyCode,
                Intent(context, PlayerWidget::class.java).setAction(ACTION_PRESS).putExtra(KEY, keyCode),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        private fun save(context: Context, state: WidgetState) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
                putString(TITLE, state.title)
                putString(ARTIST, state.artist)
            }
        }

        // Shown paused: the service tells it otherwise as soon as something plays.
        private fun load(context: Context): WidgetState {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return WidgetState(prefs.getString(TITLE, null), prefs.getString(ARTIST, null), playing = false)
        }

        private const val ACTION_PRESS = "io.github.norbertque.pixeltone.WIDGET_PRESS"
        private const val KEY = "key"
        private const val PREFS = "widget"
        private const val TITLE = "title"
        private const val ARTIST = "artist"
    }
}
