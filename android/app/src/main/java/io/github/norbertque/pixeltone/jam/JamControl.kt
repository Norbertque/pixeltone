package io.github.norbertque.pixeltone.jam

import android.content.Context
import android.provider.OpenableColumns
import androidx.core.content.edit
import io.github.norbertque.pixeltone.library.Track
import io.github.norbertque.pixeltone.library.trackUri
import io.github.norbertque.pixeltone.remote.JamInvite
import io.github.norbertque.pixeltone.remote.JoinOutcome
import io.github.norbertque.pixeltone.remote.PairedPc
import io.github.norbertque.pixeltone.remote.PcCommand
import io.github.norbertque.pixeltone.remote.PcConnection
import io.github.norbertque.pixeltone.remote.RemoteControl
import io.github.norbertque.pixeltone.remote.UploadSource
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where this phone stands in someone else's jam. */
sealed interface GuestStep {
    val invite: JamInvite

    /** A jam's QR code was opened: join with a name? [error] when the last try failed. */
    data class Invited(override val invite: JamInvite, val busy: Boolean = false, val error: String? = null) : GuestStep

    /** Removed earlier: the owner has to let this phone back in. */
    data class Waiting(override val invite: JamInvite) : GuestStep

    /** In the jam: [RemoteControl.guestConnection] follows it. */
    data class In(override val invite: JamInvite) : GuestStep

    /** Over for this phone: [message] says why. */
    data class Over(override val invite: JamInvite, val message: String) : GuestStep
}

/** Phone tracks on their way to a jam. */
data class Uploads(
    val total: Int = 0,
    val done: Int = 0,
    val current: String? = null,
    /** Of the current track. */
    val fraction: Float = 0f,
) {
    val active: Boolean get() = done < total
}

/**
 * Jams on this phone: joining someone's as a guest, and sending phone tracks to a jam, as a
 * guest or as its owner (the PC keeps copies until the jam ends; a hand-over isn't possible
 * then).
 */
class JamControl(private val context: Context, private val remote: RemoteControl) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences("jam", Context.MODE_PRIVATE)

    private val step = MutableStateFlow<GuestStep?>(null)
    val guest: StateFlow<GuestStep?> = step.asStateFlow()

    private val sending = MutableStateFlow(Uploads())
    val uploads: StateFlow<Uploads> = sending.asStateFlow()

    private val reports = MutableSharedFlow<String>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Uploads that failed, in words for the user. */
    val errors: SharedFlow<String> = reports.asSharedFlow()

    /** Phone tracks still to be sent, and what sends them; changed only in synchronized functions. */
    private val queue = ArrayDeque<Pending>()
    private var now: Pending? = null
    private var sender: Job? = null

    private val unsent = MutableStateFlow<Set<Long>>(emptySet())

    /** The ids of phone tracks that didn't make it to the jam: they can be sent again. */
    val notSent: StateFlow<Set<Long>> = unsent.asStateFlow()

    /** Asking to join, then waiting for the owner's answer when it takes one. */
    private var joining: Job? = null

    /** The name guests go by, remembered from the last jam. */
    var name: String
        get() = prefs.getString(NAME, "").orEmpty()
        private set(value) = prefs.edit { putString(NAME, value) }

    init {
        scope.launch {
            remote.guestConnection.jamClosed.collect { reason ->
                stopSending(remote.guestConnection)
                val invite = step.value?.invite ?: return@collect
                step.value = GuestStep.Over(invite, closedMessage(reason, invite.pcName))
            }
        }
        // The owner's own tracks: once their jam is over the PC takes no more.
        scope.launch {
            remote.connection.session.map { it == null || it.jam != null }.distinctUntilChanged().collect { on ->
                if (!on) stopSending(remote.connection)
            }
        }
    }

    /** A jam's link was opened. Already in that jam: nothing changes. */
    fun open(invite: JamInvite) {
        val now = step.value
        if (now is GuestStep.In && now.invite == invite) return
        if (now is GuestStep.In) leave()
        joining?.cancel()
        step.value = GuestStep.Invited(invite)
    }

    fun join(name: String) {
        val invited = step.value as? GuestStep.Invited ?: return
        this.name = name.trim()
        step.value = invited.copy(busy = true, error = null)
        joining?.cancel()
        joining = scope.launch { ask(invited.invite, name.trim()) }
    }

    private suspend fun ask(invite: JamInvite, name: String) {
        var outcome = remote.guestConnection.join(invite, name)
        val asked = outcome as? JoinOutcome.Waiting
        if (asked != null) {
            show(GuestStep.Waiting(invite))
            // The Wi-Fi may drop out for a moment: the request still stands (the PC ends it after two minutes).
            var unreachable = 0
            while (outcome is JoinOutcome.Waiting || (outcome is JoinOutcome.Unreachable && ++unreachable < MAX_UNREACHABLE)) {
                delay(POLL_MS)
                outcome = remote.guestConnection.rejoinStatus(invite, asked.requestId)
                if (outcome is JoinOutcome.Waiting) unreachable = 0
            }
        }
        when (outcome) {
            is JoinOutcome.In -> {
                currentCoroutineContext().ensureActive()
                remote.guestConnection.begin(outcome.pc)
                show(GuestStep.In(invite))
            }
            is JoinOutcome.Refused -> refused(invite, outcome.message, asked != null)
            is JoinOutcome.Unreachable -> refused(invite, outcome.message, asked != null)
            is JoinOutcome.Waiting -> Unit // answered above
        }
    }

    /** The owner said no, or the request ran out, is shown on its own; anything else on the join screen, to try again. */
    private suspend fun refused(invite: JamInvite, message: String, asked: Boolean) =
        show(if (asked) GuestStep.Over(invite, message) else GuestStep.Invited(invite, error = message))

    /** Moves the guest screen on, unless the join it belongs to was cancelled. */
    private suspend fun show(next: GuestStep) {
        currentCoroutineContext().ensureActive()
        step.value = next
    }

    /** Out of the jam; the tracks this phone added stay in it. */
    fun leave() {
        joining?.cancel()
        stopSending(remote.guestConnection)
        remote.guestConnection.send(PcCommand.simple("jamLeave"))
        remote.guestConnection.end()
        step.value = null
    }

    /** Closes whatever the guest screen shows (an invite not taken, a jam that's over). */
    fun dismiss() {
        if (step.value is GuestStep.In) return leave()
        joining?.cancel()
        step.value = null
    }

    /** Sends phone tracks to the jam on [via]'s PC, one after another. */
    @Synchronized
    fun send(tracks: List<Track>, via: PcConnection) {
        val pc = via.session.value?.pc ?: return
        if (tracks.isEmpty()) return
        unsent.update { it - tracks.map(Track::id).toSet() }
        sending.update { if (it.active) it.copy(total = it.total + tracks.size) else Uploads(total = tracks.size) }
        tracks.forEach { queue += Pending(it, via, pc) }
        if (sender == null) startSending()
    }

    private fun startSending() {
        sender = scope.launch {
            while (true) send(next() ?: break)
        }
    }

    /** The next track to send, for the [sender] that asks; null when it's done, or no longer the one. */
    private suspend fun next(): Pending? {
        currentCoroutineContext().ensureActive()
        return synchronized(this) {
            now = queue.removeFirstOrNull()
            if (now == null) sender = null
            now
        }
    }

    /** What's on its way to the jam on [via]'s PC isn't wanted there any more: this phone left it, or it's over. */
    @Synchronized
    private fun stopSending(via: PcConnection) {
        if (now?.via !== via && queue.none { it.via === via }) return
        queue.removeAll { it.via === via }
        if (now?.via === via) {
            sender?.cancel()
            sender = null
            now = null
        }
        sending.value = Uploads(total = queue.size + if (now != null) 1 else 0)
        if (sender == null && queue.isNotEmpty()) startSending()
    }

    private suspend fun send(pending: Pending) {
        val track = pending.track
        sending.update { it.copy(current = track.title, fraction = 0f) }
        try {
            val source = uploadSource(track)
            pending.via.upload(pending.pc, source) { sent ->
                sending.update { it.copy(fraction = (sent.toFloat() / source.size.coerceAtLeast(1)).coerceIn(0f, 1f)) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A cancelled transfer breaks off with an error of its own: nothing to report.
            currentCoroutineContext().ensureActive()
            unsent.update { it + track.id }
            reports.tryEmit("“${track.title}” wasn't sent: ${e.message ?: e.javaClass.simpleName}")
        }
        currentCoroutineContext().ensureActive()
        sending.update { it.copy(done = it.done + 1, current = null, fraction = 0f) }
    }

    private fun uploadSource(track: Track): UploadSource {
        val uri = trackUri(track.id)
        val resolver = context.contentResolver
        var name = "${track.title}.bin"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { name = it }
        }
        // The file's own size: MediaStore's is wrong when the file was edited since the last scan.
        val size = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length.takeIf { l -> l >= 0 } ?: it.parcelFileDescriptor.statSize }
            ?.takeIf { it >= 0 }
            ?: throw FileNotFoundException(track.title)
        return UploadSource(
            name = name,
            size = size,
            mimeType = resolver.getType(uri) ?: "application/octet-stream",
            title = track.title,
            artist = track.artist,
            album = track.album,
            durationMs = track.durationMs.takeIf { it > 0 },
            open = { resolver.openInputStream(uri) ?: throw FileNotFoundException(track.title) },
        )
    }

    private class Pending(val track: Track, val via: PcConnection, val pc: PairedPc)

    private companion object {
        const val NAME = "name"
        const val POLL_MS = 3_000L

        /** This many polls in a row without the PC: it's gone. */
        const val MAX_UNREACHABLE = 10

        fun closedMessage(reason: String, pc: String): String = when (reason) {
            "ended" -> "The owner ended the jam on $pc."
            "removed" -> "The owner removed you from the jam."
            else -> "You're no longer in the jam on $pc."
        }
    }
}
