package io.github.norbertque.pixeltone.library

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserListsTest {
    private var nextId = 1L

    private fun track(title: String, file: String = "$title.flac", folder: String = "Music/Album/") =
        Track(nextId++, title, "Artist", null, "Album", 7, 1_000, null, null, null, folder, file)

    private fun file() = File.createTempFile("lists", ".json").apply { delete() }

    @Test
    fun `favourites and playlists survive a restart, newest favourite first`() {
        val where = file()
        val a = track("A")
        val b = track("B")
        val lists = UserLists(where)
        lists.setFavourite(a, true)
        lists.setFavourite(b, true)
        val id = lists.create("  Road trip ", listOf(a, b, a))
        lists.move(id, 0, 2)
        lists.removeAt(id, 0)
        lists.setFavourite(a, false)

        // The writes go one after another in the background.
        val deadline = System.currentTimeMillis() + 5_000
        var reread = UserLists(where).lists.value
        while (reread != lists.lists.value && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            reread = UserLists(where).lists.value
        }
        assertEquals(lists.lists.value, reread)
        assertEquals(listOf("B"), reread.favourites.map { it.title })
        assertTrue(reread.isFavourite(b))
        assertFalse(reread.isFavourite(a))
        val playlist = reread.playlist(id)!!
        assertEquals("Road trip", playlist.name)
        assertEquals(listOf("A", "A"), playlist.tracks.map { it.title })
    }

    @Test
    fun `lists remember files, which outlive MediaStore's ids`() {
        val lists = UserLists(file())
        val before = track("A", folder = "Music/Album/")
        lists.setFavourite(before, true)
        // After a rescan the same file comes back under another id.
        val after = before.copy(id = 999)
        assertTrue(lists.lists.value.isFavourite(after))
        val index = LibraryIndex(listOf(after))
        assertEquals(999L, index.trackByFile(lists.lists.value.favourites.single().file)?.id)
        assertNull(index.trackByFile("Music/Other/A.flac"))
    }

    @Test
    fun `lists that can't be read are kept beside the new ones`() {
        val where = file().apply { writeText("""{"favourites":[{"fi""") }
        val lists = UserLists(where)
        assertEquals(Lists(), lists.lists.value)
        lists.setFavourite(track("A"), true)
        val deadline = System.currentTimeMillis() + 5_000
        while (!where.exists() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals("""{"favourites":[{"fi""", File(where.path + ".bad").readText())
        assertEquals(listOf("A"), UserLists(where).lists.value.favourites.map { it.title })
    }

    @Test
    fun `lists that can't be written stay in memory`() {
        val crashes = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e }
        try {
            val lists = UserLists(File(File.createTempFile("lists", ""), "lists.json"))
            lists.setFavourite(track("A"), true)
            Thread.sleep(200)
            assertEquals(1, lists.lists.value.favourites.size)
            assertEquals(emptyList<Throwable>(), crashes.toList())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(handler)
        }
    }

    @Test
    fun `a favourite whose file is gone can be removed`() {
        val lists = UserLists(file())
        lists.setFavourite(track("A"), true)
        lists.setFavourite(track("B"), true)
        lists.removeFavourite("Music/Album/A.flac")
        assertEquals(listOf("B"), lists.lists.value.favourites.map { it.title })
    }

    @Test
    fun `lists from before Android 10 find their files again`() {
        assertEquals("Music/Album/", folderOnVolume("/storage/emulated/0/Music/Album"))
        assertEquals("Music/", folderOnVolume("/storage/1A2B-3C4D/Music"))
        assertEquals("/", folderOnVolume("/storage/emulated/0"))
        assertEquals("Music/Album/", folderOnVolume("Music/Album/"))
        assertEquals("/", folderOnVolume("/"))
        val where = file().apply {
            writeText("""{"favourites":[{"file":"/storage/emulated/0/Music/Album/A.flac","title":"A"},{"file":"/storage/emulated/0/B.mp3","title":"B"}]}""")
        }
        val index = LibraryIndex(listOf(track("A"), track("B", "B.mp3", folder = "/")))
        assertEquals(listOf("A", "B"), UserLists(where).lists.value.favourites.map { index.trackByFile(it.file)?.title })
    }

    @Test
    fun `renamed and deleted playlists`() {
        val lists = UserLists(file())
        val first = lists.create("One")
        val second = lists.create("Two", listOf(track("X")))
        lists.rename(first, "Uno")
        lists.delete(second)
        assertEquals(listOf("Uno"), lists.lists.value.playlists.map { it.name })
        assertTrue(first != second)
        // Out-of-range edits do nothing.
        lists.move(first, 0, 3)
        lists.removeAt(first, 5)
        assertEquals(emptyList<ListedTrack>(), lists.lists.value.playlist(first)!!.tracks)
    }
}
