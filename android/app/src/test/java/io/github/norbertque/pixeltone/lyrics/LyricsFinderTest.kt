package io.github.norbertque.pixeltone.lyrics

import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Lyrics from a stand-in for LRCLIB, and from tags. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class LyricsFinderTest {
    @Volatile private var status = 200
    private val asked = AtomicInteger()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/api/get") { exchange ->
            asked.incrementAndGet()
            val body = """{"duration":200.0,"plainLyrics":"Hello","syncedLyrics":null}""".toByteArray()
            exchange.sendResponseHeaders(status, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        createContext("/api/search") { exchange ->
            exchange.sendResponseHeaders(if (status == 404) 200 else status, 2)
            exchange.responseBody.use { it.write("[]".toByteArray()) }
        }
        start()
    }
    private val finder = LyricsFinder(ApplicationProvider.getApplicationContext(), "http://127.0.0.1:${server.address.port}")

    private fun request(artist: String? = "Artist") = LyricsRequest("Music/a.flac", null, "A", artist, "Album", 200_000)

    @After
    fun stop() = server.stop(0)

    @Test
    fun `a busy LRCLIB is asked again, a miss is remembered`() = runBlocking {
        status = 503
        assertNull(finder.find(request()))
        status = 200
        assertEquals(listOf("Hello"), finder.find(request())?.lines?.map { it.text })

        finder.forget()
        status = 404
        assertNull(finder.find(request()))
        val before = asked.get()
        status = 200
        assertNull(finder.find(request()))
        assertEquals(before, asked.get())
    }

    @Test
    fun `without an artist nothing is asked or remembered`() = runBlocking {
        assertNull(finder.find(request(artist = null)))
        assertEquals(0, asked.get())
        // Once the tag is there, it's looked for.
        assertEquals(listOf("Hello"), finder.find(request())?.lines?.map { it.text })
    }

    @Test
    fun `lyrics in tags, M4A's too`() {
        assertEquals("La la", lyricsIn(TextInformationFrame("USLT", null, listOf("La la"))))
        assertEquals("La la", lyricsIn(TextInformationFrame("TXXX", "Lyrics", listOf("La la"))))
        assertEquals("La la", lyricsIn(VorbisComment("lyrics", "La la")))
        assertNull(lyricsIn(TextInformationFrame("TIT2", null, listOf("A title"))))
        assertNull(lyricsIn(VorbisComment("TITLE", "A title")))
    }
}
