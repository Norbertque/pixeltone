package io.github.norbertque.pixeltone.usbaudio

import android.hardware.usb.UsbDeviceConnection
import io.github.norbertque.pixeltone.usbaudio.descriptor.UacCapabilities
import io.github.norbertque.pixeltone.usbaudio.descriptor.UacCapabilityProber
import io.github.norbertque.pixeltone.usbaudio.descriptor.UacVersion
import io.github.norbertque.pixeltone.usbaudio.negotiation.NegotiatedFormat
import java.nio.ByteBuffer
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * One exclusive streaming session with a USB DAC.
 *
 * Owns the native driver handle and the [UsbDeviceConnection] whose file descriptor the
 * driver wraps — the connection must stay open for the session's whole life, so the session
 * takes ownership and closes it in [close].
 *
 * Single-owner: created by the exclusive-mode controller, handed to the audio sink, closed
 * exactly once. All methods are safe to call after [close] (they become no-ops / failures)
 * and while it runs, so a racing detach can't crash the playback thread.
 */
class UsbAudioSession private constructor(
    private val connection: UsbDeviceConnection,
    private val handle: Long,
    capabilities: UacCapabilities
) : AutoCloseable {

    /**
     * Starts as the topology-derived preliminary capabilities (correct version/volume,
     * empty formats) and is replaced via [installCapabilities] once post-claim rate
     * probing completes. Never mutated after the session reaches the Ready state.
     */
    @Volatile
    var capabilities: UacCapabilities = capabilities
        private set

    /** Installs the fully-probed capabilities; exclusive-mode controller only. */
    fun installCapabilities(capabilities: UacCapabilities) {
        this.capabilities = capabilities
    }

    /**
     * Software-volume gain in Q16 fixed point (65536 = unity/bit-perfect). Set by the
     * exclusive-mode controller for DACs without a hardware volume feature unit; the
     * audio sink reads it on every buffer. Unity means the gain stage is skipped entirely.
     */
    @Volatile
    var softwareGainQ16: Int = UNITY_GAIN_Q16

    /** One change at a time: configuring, transport, volume. */
    private val lock = Any()

    /**
     * Keeps the native side alive under calls that don't take [lock] (the playback thread's,
     * every few milliseconds): they hold it for reading, [close] for writing.
     */
    private val alive = ReentrantReadWriteLock()
    private var closed = false

    /** The streaming interface that's ours; null before [claim]. */
    private var claimed: Int? = null

    /** The stream configuration currently programmed into the DAC, if any. */
    @Volatile
    var currentFormat: NegotiatedFormat? = null
        private set

    private val uacVersionCode: Int
        get() = if (capabilities.version == UacVersion.UAC2) 2 else 1

    /**
     * Detaches the kernel audio driver and claims the AudioControl + AudioStreaming
     * interfaces. Idempotent. Must happen before [controlTransferIn] probing — usbfs
     * rejects interface-recipient control transfers while another driver owns the
     * interface, which is exactly the state a freshly-attached DAC is in on Android.
     */
    fun claim(acInterface: Int, asInterface: Int): Boolean {
        synchronized(lock) {
            if (closed) return false
            if (claimed == asInterface) return true
            if (UsbAudioNative.nativeClaim(handle, acInterface, asInterface) != 0) return false
            claimed = asInterface
            return true
        }
    }

    /** Class IN control transfer via libusb (post-claim); see [UsbAudioNative]. */
    fun controlTransferIn(requestType: Int, request: Int, value: Int, index: Int, buffer: ByteArray): Int {
        return whileOpen(-1) { UsbAudioNative.nativeControlTransferIn(handle, requestType, request, value, index, buffer) }
    }

    /** What [call] gives, or [otherwise] when the session is closed; it can't be closed meanwhile. */
    private inline fun <T> whileOpen(otherwise: T, call: () -> T): T = alive.read { if (closed) otherwise else call() }

    /**
     * Programs [format]: claims interfaces on first use, selects the alt setting, routes
     * the clock selector (dual-clock XMOS designs), sets the sample rate and starts the
     * iso pipeline. Returns false (with [lastError] populated) on any failure; the
     * session stays usable for a retry with another format.
     */
    fun configure(format: NegotiatedFormat, ringBufferMs: Int = DEFAULT_RING_BUFFER_MS): Boolean {
        synchronized(lock) {
            if (closed) return false
            val candidate = format.candidate

            if (claimed != candidate.interfaceNumber) {
                // A device can have several outputs; the one before has to stop first.
                stopStream()
                if (!claim(capabilities.controlInterfaceNumber, candidate.interfaceNumber)) return false
            }

            if (UsbAudioNative.nativeConfigureStream(
                    handle = handle,
                    asInterface = candidate.interfaceNumber,
                    altSetting = candidate.altSetting,
                    endpointAddress = candidate.endpointAddress,
                    feedbackEndpointAddress = candidate.feedbackEndpointAddress ?: 0,
                    rateHz = format.sampleRateHz,
                    channels = candidate.channels,
                    subslotBytes = candidate.subslotBytes,
                    intervalCode = candidate.intervalCode,
                    maxPacketSize = candidate.maxPacketSize,
                    ringBufferMs = ringBufferMs
                ) != 0
            ) {
                return false
            }

            // Dual-clock (44.1k/48k family) devices need the selector routed to the clock
            // source that carries the target rate before that source is programmed.
            val clock = candidate.clockForRate(format.sampleRateHz)
            val selectorId = candidate.clockSelectorId
            if (selectorId != null && clock?.selectorPin != null) {
                if (UsbAudioNative.nativeSetClockSelector(
                        handle, selectorId, capabilities.controlInterfaceNumber, clock.selectorPin
                    ) != 0
                ) {
                    // Some firmwares auto-route on SET CUR frequency; log-and-continue.
                    // (Native layer already logged the failure.)
                }
            }

            val clockId = clock?.clockSourceId ?: candidate.clockSourceId ?: 0
            if (UsbAudioNative.nativeSetSampleRate(
                    handle = handle,
                    uacVersion = uacVersionCode,
                    clockId = clockId,
                    acInterface = capabilities.controlInterfaceNumber,
                    endpointAddress = candidate.endpointAddress,
                    rateHz = format.sampleRateHz
                ) != 0
            ) {
                // UAC1 devices without the sampling-frequency control run at a fixed or
                // auto-detected rate; treat the failure as non-fatal for them. A UAC2 clock
                // that can't be set is fine as long as it runs at the rate already.
                if (uacVersionCode == 2 && clockRateHz(clockId) != format.sampleRateHz) return false
                if (uacVersionCode != 2 && candidate.uac1SampleRateControl) return false
            }

            if (UsbAudioNative.nativeStart(handle) != 0) return false
            currentFormat = format
            return true
        }
    }

    /** The rate a UAC2 clock runs at; null when it doesn't say. */
    private fun clockRateHz(clockId: Int): Int? =
        UacCapabilityProber.currentRateHz(capabilities.controlInterfaceNumber, clockId) { requestType, request, value, index, buffer ->
            UsbAudioNative.nativeControlTransferIn(handle, requestType, request, value, index, buffer)
        }

    /** Queues PCM. Returns bytes accepted (0 = backpressure), negative when the stream died. */
    fun write(buffer: ByteBuffer, offset: Int, size: Int): Int =
        whileOpen(-1) { UsbAudioNative.nativeWrite(handle, buffer, offset, size) }

    fun pause() {
        synchronized(lock) { if (!closed) UsbAudioNative.nativePause(handle) }
    }

    fun resume() {
        synchronized(lock) { if (!closed) UsbAudioNative.nativeResume(handle) }
    }

    fun flush() {
        synchronized(lock) { if (!closed) UsbAudioNative.nativeFlush(handle) }
    }

    /** Stops streaming and releases iso bandwidth (alt setting 0); format must be re-configured. */
    fun stopStream() {
        synchronized(lock) {
            if (closed) return
            currentFormat?.let {
                UsbAudioNative.nativeStop(handle, it.candidate.interfaceNumber)
            }
            currentFormat = null
        }
    }

    val playedFrames: Long
        get() = whileOpen(0L) { UsbAudioNative.nativeGetPlayedFrames(handle) }

    val consumedFrames: Long
        get() = whileOpen(0L) { UsbAudioNative.nativeGetConsumedFrames(handle) }

    val bufferedFrames: Long
        get() = whileOpen(0L) { UsbAudioNative.nativeGetBufferedFrames(handle) }

    val xrunCount: Int
        get() = whileOpen(0) { UsbAudioNative.nativeGetXrunCount(handle) }

    val isAlive: Boolean
        get() = whileOpen(false) { UsbAudioNative.nativeIsAlive(handle) }

    val lastError: String?
        get() = whileOpen(null) { UsbAudioNative.nativeGetLastError(handle) }

    /** [min, max, res] in 1/256 dB, or null when the DAC has no usable feature unit. */
    fun volumeRangeDb256(): IntArray? {
        synchronized(lock) {
            if (closed) return null
            val unit = capabilities.volume ?: return null
            return UsbAudioNative.nativeGetVolumeRangeDb256(
                handle, uacVersionCode, unit.featureUnitId, capabilities.controlInterfaceNumber
            )
        }
    }

    /** The DAC's current master volume in 1/256 dB, or null when unreadable. */
    fun currentVolumeDb256(): Int? {
        synchronized(lock) {
            if (closed) return null
            val unit = capabilities.volume ?: return null
            val value = UsbAudioNative.nativeGetVolumeDb256(
                handle, uacVersionCode, unit.featureUnitId, capabilities.controlInterfaceNumber
            )
            return if (value == Int.MIN_VALUE) null else value
        }
    }

    fun setVolumeDb256(valueDb256: Int): Boolean {
        synchronized(lock) {
            if (closed) return false
            val unit = capabilities.volume ?: return false
            return UsbAudioNative.nativeSetVolumeDb256(
                handle, uacVersionCode, unit.featureUnitId,
                capabilities.controlInterfaceNumber, valueDb256
            ) == 0
        }
    }

    fun setMute(mute: Boolean): Boolean {
        synchronized(lock) {
            if (closed) return false
            val unit = capabilities.volume ?: return false
            if (!unit.hasMasterMute) return false
            return UsbAudioNative.nativeSetMute(
                handle, uacVersionCode, unit.featureUnitId,
                capabilities.controlInterfaceNumber, mute
            ) == 0
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            stopStream()
            alive.write {
                closed = true
                UsbAudioNative.nativeDestroy(handle)
            }
            runCatching { connection.close() }
        }
    }

    companion object {
        const val DEFAULT_RING_BUFFER_MS = 250
        const val UNITY_GAIN_Q16 = 1 shl 16

        /**
         * Wraps an open, permission-granted connection. [capabilities] must come from
         * [io.github.norbertque.pixeltone.usbaudio.descriptor.UacCapabilityProber] on the same device.
         * On failure the connection is left untouched (caller keeps ownership).
         */
        fun open(connection: UsbDeviceConnection, capabilities: UacCapabilities): UsbAudioSession? {
            UsbAudioNative.ensureLoaded()
            val handle = UsbAudioNative.nativeCreate(connection.fileDescriptor)
            if (handle == 0L) return null
            return UsbAudioSession(connection, handle, capabilities)
        }
    }
}
