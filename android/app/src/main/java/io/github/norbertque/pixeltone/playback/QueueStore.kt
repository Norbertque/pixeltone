package io.github.norbertque.pixeltone.playback

import io.github.norbertque.pixeltone.library.replaceFile
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** The queue when playback last changed, so the next start picks it up. */
data class SavedQueue(
    val trackIds: List<Long>,
    val index: Int,
    val positionMs: Long,
    val repeatMode: Int,
    val shuffle: Boolean,
    /** While shuffled: the tracks in their original order ([trackIds] are in the order they play). */
    val original: List<Long>? = null,
)

class QueueStore(private val file: File) {
    fun load(): SavedQueue? =
        try {
            val json = JSONObject(file.readText())
            val ids = json.getJSONArray("trackIds")
            SavedQueue(
                trackIds = List(ids.length()) { ids.getLong(it) },
                index = json.optInt("index"),
                positionMs = json.optLong("positionMs"),
                repeatMode = json.optInt("repeatMode"),
                shuffle = json.optBoolean("shuffle"),
                original = json.optJSONArray("original")?.let { list -> List(list.length()) { list.getLong(it) } },
            )
        } catch (_: Exception) {
            null
        }

    /** Keeps the queue; on a full disk the one saved before stays, and the next change tries again. */
    fun save(queue: SavedQueue) {
        val json = JSONObject()
            .put("trackIds", JSONArray(queue.trackIds))
            .put("index", queue.index)
            .put("positionMs", queue.positionMs)
            .put("repeatMode", queue.repeatMode)
            .put("shuffle", queue.shuffle)
        queue.original?.let { json.put("original", JSONArray(it)) }
        replaceFile(file, json.toString())
    }
}
