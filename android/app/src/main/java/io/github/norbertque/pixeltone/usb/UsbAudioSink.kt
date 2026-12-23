package io.github.norbertque.pixeltone.usb

import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import io.github.norbertque.pixeltone.usbaudio.UsbAudioSession
import io.github.norbertque.pixeltone.usbaudio.negotiation.FormatNegotiator
import io.github.norbertque.pixeltone.usbaudio.negotiation.NegotiatedFormat
import io.github.norbertque.pixeltone.usbaudio.negotiation.SourceFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Media3 [AudioSink] that feeds decoded PCM straight to a USB DAC through [UsbAudioSession],
 * bypassing AudioTrack/AudioFlinger entirely.
 *
 * Bit-perfect policy: on the negotiated bit-perfect path samples are only re-justified into
 * the DAC's subslot ([PcmRepacker]) — no resampling, no dithering, no volume scaling
 * ([setVolume] is a no-op). Conversion (downmix via [surroundToStereo], resampling
 * via [SonicAudioProcessor] in 16-bit) happens only when the DAC cannot take the source
 * format, and is reported through [onFormatChanged].
 *
 * A dead session (device unplugged) never throws into the player: buffers are swallowed and
 * [onSessionDead] fires so the exclusive-mode controller can pause and fall back gracefully.
 *
 * Media3 configures the sink for the next track while the end of the one before is still queued.
 * The new format then waits ([pending]) until the first of its buffers comes: the same stream just
 * goes on (gapless), another one starts once the queued audio has played.
 */
@UnstableApi
class UsbAudioSink(
    private val session: UsbAudioSession,
    private val onFormatChanged: (NegotiatedFormat?, SourceFormat?) -> Unit = { _, _ -> },
    private val onSessionDead: () -> Unit = {}
) : AudioSink {

    private var listener: AudioSink.Listener? = null

    /** What a [configure] asked for, and the DAC format it's played in. */
    private class Setup(
        val inputFormat: Format,
        val source: SourceFormat,
        val encoding: PcmRepacker.Encoding,
        val format: NegotiatedFormat,
    )

    private var pending: Setup? = null
    /** The queued audio was dropped (a seek), so there's nothing to play out before [pending]. */
    private var dropped = false

    private var sourceFormat: SourceFormat? = null
    private var negotiated: NegotiatedFormat? = null
    private var sourceEncoding: PcmRepacker.Encoding? = null

    /** Conversion pipeline, present only on non-bit-perfect paths. */
    private var downmixProcessor: AudioProcessor? = null
    private var resampleProcessor: SonicAudioProcessor? = null

    /** Converted wire-format data waiting for ring space (bounded: one input buffer). */
    private var pendingWire: ByteBuffer = EMPTY_BUFFER
    private var wireScratch: ByteBuffer = EMPTY_BUFFER
    private var pcm16Scratch: ByteBuffer = EMPTY_BUFFER
    private var floatScratch: ByteBuffer = EMPTY_BUFFER

    /** Reused per-processor accumulators so the conversion path stays allocation-free. */
    private var downmixScratch: ByteBuffer = EMPTY_HEAP
    private var resampleScratch: ByteBuffer = EMPTY_HEAP

    /** The time of the frame the DAC plays as its [baseFrames]th. */
    private var startMediaTimeUs = 0L
    private var startMediaTimeSet = false
    private var baseFrames = 0L
    /** The next buffer says what time it is: a new track, or a gap. */
    private var needsSync = false
    /** The DAC's frame count when the queue was last empty or dropped, and the bytes queued since. */
    private var flushBaseFrames = 0L
    private var queuedBytes = 0L
    private var lastPositionUs = Long.MIN_VALUE
    private var draining = false
    private var reportedXruns = 0
    private var sessionDeadReported = false

    private var playbackParameters = PlaybackParameters.DEFAULT
    private var skipSilenceEnabled = false
    private var audioAttributes: AudioAttributes? = null
    private var playing = false

    // ─── Format support ──────────────────────────────────────────────────────

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
    }

    override fun supportsFormat(format: Format): Boolean =
        getFormatSupport(format) == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY

    override fun getFormatSupport(format: Format): Int {
        if (format.sampleMimeType != androidx.media3.common.MimeTypes.AUDIO_RAW) {
            // No encoded passthrough over USB: keep the renderers decoding.
            return AudioSink.SINK_FORMAT_UNSUPPORTED
        }
        val supportedEncoding = format.pcmEncoding == C.ENCODING_PCM_16BIT ||
            format.pcmEncoding == C.ENCODING_PCM_24BIT ||
            format.pcmEncoding == C.ENCODING_PCM_32BIT ||
            format.pcmEncoding == C.ENCODING_PCM_FLOAT
        return if (supportedEncoding && format.channelCount in 1..8 && format.sampleRate > 0) {
            AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        } else {
            AudioSink.SINK_FORMAT_UNSUPPORTED
        }
    }

    // ─── Configuration ───────────────────────────────────────────────────────

    @Throws(AudioSink.ConfigurationException::class)
    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        if (getFormatSupport(inputFormat) != AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY) {
            throw AudioSink.ConfigurationException("Unsupported input format", inputFormat)
        }

        val encoding = when (inputFormat.pcmEncoding) {
            C.ENCODING_PCM_16BIT -> PcmRepacker.Encoding.PCM_16
            C.ENCODING_PCM_24BIT -> PcmRepacker.Encoding.PCM_24
            C.ENCODING_PCM_32BIT -> PcmRepacker.Encoding.PCM_32
            else -> PcmRepacker.Encoding.FLOAT
        }
        val source = SourceFormat(
            sampleRateHz = inputFormat.sampleRate,
            bitDepth = when (encoding) {
                PcmRepacker.Encoding.PCM_16 -> 16
                PcmRepacker.Encoding.PCM_24 -> 24
                else -> 32
            },
            channels = inputFormat.channelCount,
            isFloat = encoding == PcmRepacker.Encoding.FLOAT
        )

        val format = FormatNegotiator.negotiate(
            source,
            session.capabilities,
            // No hardware volume → a software gain stage may attenuate; a deeper subslot
            // keeps the attenuated bits (still bit-perfect while the gain sits at unity).
            preferDeepestDepth = session.capabilities.volume == null
        ) ?: throw AudioSink.ConfigurationException("No negotiable DAC format", inputFormat)

        val setup = Setup(inputFormat, source, encoding, format)
        draining = false
        if (negotiated != null) {
            if (!session.isAlive) {
                // Nothing to configure any more; the buffers to come are swallowed.
                reportSessionDeadOnce()
                return
            }
            if (pendingWire.hasRemaining() || session.bufferedFrames > 0L) {
                pending = setup
                dropped = false
                return
            }
        }
        pending = null
        if (!apply(setup)) throw AudioSink.ConfigurationException(rejected(format), inputFormat)
    }

    private fun rejected(format: NegotiatedFormat) =
        "DAC rejected ${format.sampleRateHz} Hz alt ${format.candidate.altSetting}: ${session.lastError}"

    /** Goes over to [setup], with nothing converted left to write; false when the DAC refuses it. */
    private fun apply(setup: Setup): Boolean {
        val format = setup.format
        val source = setup.source
        if (negotiated == format && session.currentFormat == format) {
            // The same stream goes on; the next buffer says what time it is.
            needsSync = true
            // The same conversion too: a resampler keeps what it holds of the track before.
            if (sourceFormat != source || sourceEncoding != setup.encoding) buildConversionPipeline(source, setup.encoding, format)
        } else {
            if (!session.configure(format)) return false
            // A freshly configured stream starts paused (silent PLL priming). Mid-playback
            // format changes — gapless 44.1→96 transitions — must resume it themselves:
            // ExoPlayer only re-calls play() after user-initiated actions.
            if (playing) session.resume()
            buildConversionPipeline(source, setup.encoding, format)
            startMediaTimeSet = false
            lastPositionUs = Long.MIN_VALUE
            flushBaseFrames = session.consumedFrames
            queuedBytes = 0
            reportedXruns = session.xrunCount
        }
        sourceFormat = source
        sourceEncoding = setup.encoding
        negotiated = format
        sessionDeadReported = false

        UsbLog.i(
            TAG,
            "Configured: %d Hz/%d-bit/%dch → DAC alt %d %d Hz/%d-bit (bitPerfect=%b)",
            source.sampleRateHz, source.bitDepth, source.channels,
            format.candidate.altSetting, format.sampleRateHz, format.candidate.bitResolution,
            format.conversion.isBitPerfect
        )
        onFormatChanged(format, source)
        return true
    }

    /**
     * Goes over to what [configure] asked for, once the audio before it is out of the way; false
     * while it isn't.
     */
    private fun applyPending(): Boolean {
        val setup = pending ?: return true
        val sameStream = negotiated == setup.format && session.currentFormat == setup.format
        if (!sameStream && !dropped && session.bufferedFrames > 0L) return false
        pending = null
        dropped = false
        if (!apply(setup)) {
            throw AudioSink.InitializationException(rejected(setup.format), 0, setup.inputFormat, false, null)
        }
        return true
    }

    private fun buildConversionPipeline(
        source: SourceFormat,
        encoding: PcmRepacker.Encoding,
        format: NegotiatedFormat
    ) {
        downmixProcessor = null
        resampleProcessor = null

        val stageRate = source.sampleRateHz
        var stageChannels = source.channels

        if (format.conversion.downmixed && source.channels in SURROUND) {
            val processor = surroundToStereo()
            processor.configure(
                AudioProcessor.AudioFormat(
                    stageRate, stageChannels,
                    // Mixes 16-bit or float: 24 and 32-bit integers become float first.
                    if (encoding == PcmRepacker.Encoding.PCM_16) C.ENCODING_PCM_16BIT else C.ENCODING_PCM_FLOAT
                )
            )
            processor.flush()
            downmixProcessor = processor
            stageChannels = 2
        }

        if (format.conversion.resampled) {
            // Resampling is inherently lossy; Sonic runs in 16-bit, so this already-converted
            // path drops to 16-bit first. The bit-perfect path never comes through here.
            val processor = SonicAudioProcessor()
            processor.setOutputSampleRateHz(format.sampleRateHz)
            processor.configure(
                AudioProcessor.AudioFormat(stageRate, stageChannels, C.ENCODING_PCM_16BIT)
            )
            processor.flush()
            resampleProcessor = processor
        }
    }

    // ─── Data path ───────────────────────────────────────────────────────────

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): Boolean {
        if (negotiated == null) return true.also { buffer.position(buffer.limit()) }

        if (!session.isAlive) {
            reportSessionDeadOnce()
            buffer.position(buffer.limit()) // swallow; controller is falling back
            return true
        }

        if (!drainPendingWire() || !applyPending()) return false
        val format = negotiated ?: return true

        if (!startMediaTimeSet || needsSync) {
            // This buffer plays after everything queued so far, which may still be the end of the
            // track before.
            startMediaTimeUs = presentationTimeUs
            baseFrames = flushBaseFrames + queuedBytes / (format.candidate.channels * format.candidate.subslotBytes)
            startMediaTimeSet = true
            needsSync = false
            lastPositionUs = Long.MIN_VALUE
        }

        convertToWire(buffer, format)
        drainPendingWire()
        return true
    }

    /** Converts the whole input buffer into [pendingWire] (wire format, direct buffer). */
    private fun convertToWire(buffer: ByteBuffer, format: NegotiatedFormat) {
        val encoding = sourceEncoding ?: return
        val source = sourceFormat ?: return
        var stage: ByteBuffer = buffer
        var stageEncoding = encoding
        var stageChannels = source.channels

        downmixProcessor?.let { processor ->
            if (stageEncoding == PcmRepacker.Encoding.PCM_24 || stageEncoding == PcmRepacker.Encoding.PCM_32) {
                floatScratch = ensureCapacity(floatScratch, (stage.remaining() / stageEncoding.bytesPerSample) * 4)
                floatScratch.clear()
                PcmRepacker.toFloat(stage, stageEncoding, floatScratch)
                floatScratch.flip()
                stage = floatScratch
                stageEncoding = PcmRepacker.Encoding.FLOAT
            }
            stage = pushThrough(processor, stage, downmixScratch).also { downmixScratch = it }
            stageChannels = 2
        }

        resampleProcessor?.let { processor ->
            if (stageEncoding != PcmRepacker.Encoding.PCM_16) {
                val needed = (stage.remaining() / stageEncoding.bytesPerSample) * 2
                pcm16Scratch = ensureCapacity(pcm16Scratch, needed)
                pcm16Scratch.clear()
                PcmRepacker.toPcm16(stage, stageEncoding, pcm16Scratch)
                pcm16Scratch.flip()
                stage = pcm16Scratch
                stageEncoding = PcmRepacker.Encoding.PCM_16
            }
            stage = pushThrough(processor, stage, resampleScratch).also { resampleScratch = it }
        }

        val candidate = format.candidate
        val outBytes = PcmRepacker.outputSize(
            stage.remaining(), stageEncoding, stageChannels, candidate.channels, candidate.subslotBytes
        )
        // Keep whatever wasn't flushed yet and append (bounded: ring backpressure stops the
        // renderer from feeding more than ~2 buffers ahead).
        val keep = pendingWire.remaining()
        wireScratch = ensureCapacity(wireScratch, keep + outBytes)
        wireScratch.clear()
        if (keep > 0) wireScratch.put(pendingWire)
        PcmRepacker.repack(
            stage, stageEncoding, stageChannels, candidate.channels, candidate.subslotBytes,
            wireScratch,
            gainQ16 = session.softwareGainQ16
        )
        wireScratch.flip()
        // Swap scratch and pending so the next round reuses the other buffer.
        val previousPending = pendingWire
        pendingWire = wireScratch
        wireScratch = if (previousPending === EMPTY_BUFFER) EMPTY_BUFFER else previousPending

        buffer.position(buffer.limit())
    }

    /**
     * Runs [input] fully through an [AudioProcessor], accumulating every output chunk into
     * [scratch] (grown as needed — the caller stores the returned buffer back for reuse).
     * Only used on conversion paths (downmix/resample) — never on the bit-perfect path.
     */
    private fun pushThrough(processor: AudioProcessor, input: ByteBuffer, scratch: ByteBuffer): ByteBuffer {
        var accumulator = scratch
        accumulator.clear()
        fun append(chunk: ByteBuffer) {
            if (chunk.remaining() > accumulator.remaining()) {
                val grown = ByteBuffer
                    .allocate(maxOf((accumulator.position() + chunk.remaining()) * 2, 4096))
                    .order(ByteOrder.LITTLE_ENDIAN)
                accumulator.flip()
                grown.put(accumulator)
                accumulator = grown
            }
            accumulator.put(chunk)
        }
        while (input.hasRemaining()) {
            processor.queueInput(input)
            while (true) {
                val out = processor.output
                if (!out.hasRemaining()) break
                append(out)
            }
        }
        while (true) {
            val out = processor.output
            if (!out.hasRemaining()) break
            append(out)
        }
        accumulator.flip()
        return accumulator.order(ByteOrder.LITTLE_ENDIAN)
    }

    /** Returns true when nothing is left pending. */
    private fun drainPendingWire(): Boolean {
        if (!pendingWire.hasRemaining()) return true
        if (!session.isAlive) {
            reportSessionDeadOnce()
            pendingWire.position(pendingWire.limit())
            return true
        }
        val written = session.write(pendingWire, pendingWire.position(), pendingWire.remaining())
        if (written < 0) {
            reportSessionDeadOnce()
            pendingWire.position(pendingWire.limit())
            return true
        }
        if (written > 0) {
            pendingWire.position(pendingWire.position() + written)
            queuedBytes += written
        }
        maybeReportUnderruns()
        return !pendingWire.hasRemaining()
    }

    private fun reportSessionDeadOnce() {
        if (!sessionDeadReported) {
            sessionDeadReported = true
            UsbLog.w(TAG, "USB session dead: %s", session.lastError ?: "device detached")
            onSessionDead()
        }
    }

    private fun maybeReportUnderruns() {
        val xruns = session.xrunCount
        if (xruns > reportedXruns) {
            val bufferSizeMs = UsbAudioSession.DEFAULT_RING_BUFFER_MS.toLong()
            listener?.onUnderrun((xruns - reportedXruns), bufferSizeMs, bufferSizeMs)
            reportedXruns = xruns
        }
    }

    // ─── Position ────────────────────────────────────────────────────────────

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val format = negotiated ?: return AudioSink.CURRENT_POSITION_NOT_SET
        val source = sourceFormat ?: return AudioSink.CURRENT_POSITION_NOT_SET
        if (!startMediaTimeSet) return AudioSink.CURRENT_POSITION_NOT_SET

        // Map DAC frames back to media time; with resampling the output rate differs from
        // the source rate, so scale through the output rate directly. Negative while the end of
        // the track before still plays: its times end where this one's start.
        val playedOutputFrames = session.playedFrames - baseFrames
        val mediaTimeUs = startMediaTimeUs +
            playedOutputFrames * 1_000_000L / format.sampleRateHz.coerceAtLeast(1)

        // Monotonic within one rebase epoch (seek/flush resets).
        val clamped = if (lastPositionUs != Long.MIN_VALUE) maxOf(lastPositionUs, mediaTimeUs) else mediaTimeUs
        lastPositionUs = clamped
        return clamped
    }

    override fun handleDiscontinuity() {
        // Rebase on the next buffer's presentation time (gapless transitions).
        needsSync = true
    }

    // ─── Transport ───────────────────────────────────────────────────────────

    override fun play() {
        playing = true
        session.resume()
    }

    override fun pause() {
        playing = false
        session.pause()
    }

    @Throws(AudioSink.WriteException::class)
    override fun playToEndOfStream() {
        draining = true
        drainPendingWire()
    }

    override fun isEnded(): Boolean {
        if (!draining) return false
        drainPendingWire()
        return !pendingWire.hasRemaining() && session.bufferedFrames == 0L
    }

    override fun hasPendingData(): Boolean {
        if (!session.isAlive) return false
        drainPendingWire()
        return pendingWire.hasRemaining() || session.bufferedFrames > 0L
    }

    override fun flush() {
        session.flush()
        pendingWire = EMPTY_BUFFER
        downmixProcessor?.flush()
        resampleProcessor?.flush()
        dropped = true
        flushBaseFrames = session.consumedFrames
        queuedBytes = 0
        startMediaTimeSet = false
        needsSync = false
        lastPositionUs = Long.MIN_VALUE
        draining = false
    }

    override fun reset() {
        flush()
        playing = false
        pending = null
        sourceFormat = null
        sourceEncoding = null
        negotiated = null
        downmixProcessor = null
        resampleProcessor = null
        onFormatChanged(null, null)
        // The session itself is owned by the exclusive-mode controller, not the sink.
    }

    // ─── Bit-perfect no-ops and bookkeeping ──────────────────────────────────

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        // Speed/pitch processing would break bit-perfect output; exclusive mode plays 1×.
        if (playbackParameters != PlaybackParameters.DEFAULT) {
            UsbLog.i(TAG, "Ignoring playback parameters %s in USB exclusive mode", playbackParameters)
        }
        this.playbackParameters = PlaybackParameters.DEFAULT
    }

    override fun getPlaybackParameters(): PlaybackParameters = playbackParameters

    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
        this.skipSilenceEnabled = false // not supported on the bit-perfect path
    }

    override fun getSkipSilenceEnabled(): Boolean = skipSilenceEnabled

    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        this.audioAttributes = audioAttributes // stored; no AudioTrack to apply them to
    }

    override fun getAudioAttributes(): AudioAttributes? = audioAttributes

    override fun setAudioSessionId(audioSessionId: Int) = Unit // no platform audio session

    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) = Unit // no effects by design

    override fun getAudioTrackBufferSizeUs(): Long =
        if (negotiated != null) UsbAudioSession.DEFAULT_RING_BUFFER_MS * 1000L else C.TIME_UNSET

    override fun enableTunnelingV21() = Unit

    override fun disableTunneling() = Unit

    override fun setVolume(volume: Float) {
        // Safety net: ReplayGain/crossfade are disabled upstream while exclusive.
        if (volume != 1f) {
            UsbLog.w(TAG, "Ignoring setVolume(%f) — no volume scaling in bit-perfect path", volume)
        }
    }

    private companion object {
        const val TAG = "UsbAudioSink"
        val EMPTY_BUFFER: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN)
        val EMPTY_HEAP: ByteBuffer = ByteBuffer.allocate(0).order(ByteOrder.LITTLE_ENDIAN)

        fun ensureCapacity(buffer: ByteBuffer, needed: Int): ByteBuffer =
            if (buffer.capacity() >= needed) buffer
            else ByteBuffer.allocateDirect(Integer.highestOneBit(needed.coerceAtLeast(1)) * 2)
                .order(ByteOrder.LITTLE_ENDIAN)
    }
}
