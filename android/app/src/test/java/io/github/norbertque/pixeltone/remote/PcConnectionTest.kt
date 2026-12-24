package io.github.norbertque.pixeltone.remote

import java.io.File
import java.net.ServerSocket
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PcConnectionTest {
    /** A port nothing listens on: connections to it are refused at once. */
    private val closedPort = ServerSocket(0).use { it.localPort }

    private fun newFile() = File.createTempFile("paired-pcs", ".json").apply { delete() }

    @Test
    fun thePhonesIdOutlivesTheApp() {
        // A removed guest is known by it, also one who never paired with a PC.
        val file = newFile()
        assertEquals(PairedPcs(file).deviceId, PairedPcs(file).deviceId)
    }

    @Test
    fun joiningAtAnAddressThatIsNoneIsRefused() = runBlocking {
        val connection = PcConnection(RuntimeEnvironment.getApplication(), PairedPcs(newFile()), guest = true)
        val invite = JamInvite("a b", 1, "ab".repeat(32), "secret", "BERRY-PC")
        assertTrue(connection.join(invite, "Petr") is JoinOutcome.Refused)
    }

    @Test
    fun aPcThatCantBeReachedIsNoAnswerFromTheOwner() = runBlocking {
        val connection = PcConnection(RuntimeEnvironment.getApplication(), PairedPcs(newFile()), guest = true)
        val invite = JamInvite("127.0.0.1", closedPort, "ab".repeat(32), "secret", "BERRY-PC")
        assertTrue(connection.rejoinStatus(invite, "request") is JoinOutcome.Unreachable)
    }

    @Test
    fun aPcThatNeverAnswersEndsTheSessionAndSaysSo() = runBlocking {
        val paired = PairedPcs(newFile())
        val connection = PcConnection(RuntimeEnvironment.getApplication(), paired, firstConnectMs = 1_500)
        val report = async(start = CoroutineStart.UNDISPATCHED) { connection.errors.first() }
        connection.begin(PairedPc("pc", "BERRY-PC", "127.0.0.1", closedPort, "ab".repeat(32), "token"))
        assertFalse(connection.session.value!!.reached)
        assertEquals("BERRY-PC can't be reached. Is it on, with Pixeltone running, on this Wi-Fi?", withTimeout(10_000) { report.await() })
        assertNull(connection.session.value)
    }

    @Test
    fun anotherPcPickedOnThatMessageStays() = runBlocking {
        val connection = PcConnection(RuntimeEnvironment.getApplication(), PairedPcs(newFile()), firstConnectMs = 2_000)
        val picked = async(Dispatchers.Unconfined) {
            connection.errors.first()
            connection.begin(PairedPc("other", "ATTIC-PC", "127.0.0.1", closedPort, "ab".repeat(32), "token"))
        }
        connection.begin(PairedPc("pc", "BERRY-PC", "127.0.0.1", closedPort, "ab".repeat(32), "token"))
        withTimeout(10_000) { picked.await() }
        delay(100)
        assertEquals("other", connection.session.value?.pc?.id)
    }
}
