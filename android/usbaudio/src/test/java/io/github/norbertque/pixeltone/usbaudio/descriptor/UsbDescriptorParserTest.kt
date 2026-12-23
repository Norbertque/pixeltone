package io.github.norbertque.pixeltone.usbaudio.descriptor

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class UsbDescriptorParserTest {

    private fun parseOk(raw: ByteArray): UacTopology {
        val result = UsbDescriptorParser.parse(raw)
        assertThat(result).isInstanceOf(ParseResult.Success::class.java)
        return (result as ParseResult.Success).topology
    }

    // ─── UAC2 ────────────────────────────────────────────────────────────────

    @Test
    fun `uac2 dac parses version and control interface`() {
        val topology = parseOk(uac2AsyncDacDescriptors())
        assertThat(topology.version).isEqualTo(UacVersion.UAC2)
        assertThat(topology.controlInterfaceNumber).isEqualTo(0)
    }

    @Test
    fun `uac2 dac exposes both playback alt settings`() {
        val topology = parseOk(uac2AsyncDacDescriptors())
        assertThat(topology.playbackAltSettings).hasSize(2)

        val alt1 = topology.playbackAltSettings[0]
        assertThat(alt1.interfaceNumber).isEqualTo(1)
        assertThat(alt1.altSetting).isEqualTo(1)
        assertThat(alt1.channels).isEqualTo(2)
        assertThat(alt1.subslotBytes).isEqualTo(2)
        assertThat(alt1.bitResolution).isEqualTo(16)
        assertThat(alt1.sampleRatesHz).isEmpty() // UAC2: rates live behind the clock RANGE request
        assertThat(alt1.terminalLink).isEqualTo(0x01)

        val alt2 = topology.playbackAltSettings[1]
        assertThat(alt2.altSetting).isEqualTo(2)
        assertThat(alt2.subslotBytes).isEqualTo(4)
        assertThat(alt2.bitResolution).isEqualTo(32)
    }

    @Test
    fun `uac2 endpoints carry sync type and explicit feedback`() {
        val topology = parseOk(uac2AsyncDacDescriptors())
        val alt = topology.playbackAltSettings[0]
        assertThat(alt.dataEndpoint.address).isEqualTo(0x01)
        assertThat(alt.dataEndpoint.syncType).isEqualTo(EndpointSyncType.ASYNCHRONOUS)
        assertThat(alt.dataEndpoint.maxPacketSize).isEqualTo(512)
        assertThat(alt.feedbackEndpoint).isNotNull()
        assertThat(alt.feedbackEndpoint!!.address).isEqualTo(0x81)
        assertThat(alt.feedbackEndpoint!!.isInput).isTrue()
    }

    @Test
    fun `uac2 clock source resolves through the terminal link`() {
        val topology = parseOk(uac2AsyncDacDescriptors())
        assertThat(topology.clockSources).hasSize(1)
        val clock = topology.clockSourceFor(topology.playbackAltSettings[0])
        assertThat(clock).isNotNull()
        assertThat(clock!!.id).isEqualTo(0x29)
        assertThat(clock.frequencyProgrammable).isTrue()
    }

    @Test
    fun `uac2 feature unit exposes programmable master volume and mute`() {
        val topology = parseOk(uac2AsyncDacDescriptors())
        val unit = topology.featureUnitFor(topology.playbackAltSettings[0])
        assertThat(unit).isNotNull()
        assertThat(unit!!.id).isEqualTo(0x0B)
        assertThat(unit.volumeChannels).contains(0)
        assertThat(unit.muteChannels).contains(0)
    }

    // ─── UAC2 with a clock selector (XMOS dual-clock designs) ────────────────

    @Test
    fun `clock selector and both sources are parsed`() {
        val topology = parseOk(uac2SelectorDacDescriptors())
        assertThat(topology.clockSelectors).hasSize(1)
        val selector = topology.clockSelectors.single()
        assertThat(selector.id).isEqualTo(0x28)
        assertThat(selector.pinSourceIds).containsExactly(0x29, 0x2A).inOrder()
        assertThat(topology.clockSources.map { it.id }).containsExactly(0x29, 0x2A)
    }

    @Test
    fun `clock path resolves through the selector with pin mapping`() {
        val topology = parseOk(uac2SelectorDacDescriptors())
        val path = topology.clockPathFor(topology.playbackAltSettings.single())
        assertThat(path).isNotNull()
        assertThat(path!!.selector?.id).isEqualTo(0x28)
        assertThat(path.sources.map { it.id }).containsExactly(0x29, 0x2A).inOrder()
        assertThat(path.pinBySourceId).containsExactly(0x29, 1, 0x2A, 2)
    }

    @Test
    fun `direct terminal-to-source link still resolves without a selector`() {
        val topology = parseOk(uac2AsyncDacDescriptors())
        val path = topology.clockPathFor(topology.playbackAltSettings.first())
        assertThat(path).isNotNull()
        assertThat(path!!.selector).isNull()
        assertThat(path.sources.single().id).isEqualTo(0x29)
        assertThat(path.pinBySourceId).isEmpty()
    }

    // ─── UAC1 ────────────────────────────────────────────────────────────────

    @Test
    fun `uac1 dongle parses version, rates and depths from descriptors`() {
        val topology = parseOk(uac1DongleDescriptors())
        assertThat(topology.version).isEqualTo(UacVersion.UAC1)
        assertThat(topology.playbackAltSettings).hasSize(2)

        val alt16 = topology.playbackAltSettings[0]
        assertThat(alt16.bitResolution).isEqualTo(16)
        assertThat(alt16.subslotBytes).isEqualTo(2)
        assertThat(alt16.channels).isEqualTo(2)
        assertThat(alt16.sampleRatesHz).containsExactly(44_100, 48_000).inOrder()
        assertThat(alt16.uac1SampleRateControl).isTrue()
        assertThat(alt16.dataEndpoint.syncType).isEqualTo(EndpointSyncType.ADAPTIVE)
        assertThat(alt16.feedbackEndpoint).isNull()

        val alt24 = topology.playbackAltSettings[1]
        assertThat(alt24.bitResolution).isEqualTo(24)
        assertThat(alt24.subslotBytes).isEqualTo(3)
    }

    @Test
    fun `uac1 feature unit with single-byte controls parses master volume`() {
        val topology = parseOk(uac1DongleDescriptors())
        val unit = topology.featureUnitFor(topology.playbackAltSettings[0])
        assertThat(unit).isNotNull()
        assertThat(unit!!.id).isEqualTo(0x02)
        assertThat(unit.volumeChannels).containsExactly(0)
        assertThat(unit.muteChannels).containsExactly(0)
    }

    // ─── Composite / negative ────────────────────────────────────────────────

    @Test
    fun `composite device with leading hid interface still finds the audio function`() {
        val topology = parseOk(compositeHidPlusUac1Descriptors())
        assertThat(topology.version).isEqualTo(UacVersion.UAC1)
        assertThat(topology.playbackAltSettings).hasSize(2)
    }

    @Test
    fun `mass storage device fails with a reason`() {
        val result = UsbDescriptorParser.parse(massStorageDescriptors())
        assertThat(result).isInstanceOf(ParseResult.Failure::class.java)
    }

    @Test
    fun `truncated blob fails without throwing`() {
        val full = uac2AsyncDacDescriptors()
        for (cut in intArrayOf(1, 5, 17, 30, full.size / 2)) {
            val result = UsbDescriptorParser.parse(full.copyOfRange(0, cut))
            assertThat(result).isInstanceOf(ParseResult.Failure::class.java)
        }
    }

    @Test
    fun `garbage bytes fail without throwing`() {
        val garbage = ByteArray(64) { (it * 37 + 11).toByte() }
        val result = UsbDescriptorParser.parse(garbage)
        assertThat(result).isInstanceOf(ParseResult.Failure::class.java)
    }

    @Test
    fun `zero-length descriptor cannot cause an infinite loop`() {
        val raw = byteArrayOf(0x00, 0x00, 0x00, 0x00)
        val result = UsbDescriptorParser.parse(raw)
        assertThat(result).isInstanceOf(ParseResult.Failure::class.java)
    }

    @Test
    fun `empty input fails`() {
        assertThat(UsbDescriptorParser.parse(ByteArray(0)))
            .isInstanceOf(ParseResult.Failure::class.java)
    }

    @Test
    fun `descriptors too short for what they are fail or are skipped without throwing`() {
        val full = uac2AsyncDacDescriptors()
        // A class-specific descriptor without even a subtype, right after the AC interface's.
        val at = 18 + 9 + 9
        val short = full.copyOfRange(0, at) + byteArrayOf(2, 0x24) + full.copyOfRange(at, full.size)
        val parsed = UsbDescriptorParser.parse(short)
        assertThat(parsed).isInstanceOf(ParseResult.Success::class.java)
        assertThat((parsed as ParseResult.Success).topology.playbackAltSettings).hasSize(2)

        // Every descriptor cut down to every length: never an exception.
        val starts = generateSequence(0) { it + full[it] }.takeWhile { it < full.size }.toList()
        for (start in starts) {
            for (length in 2 until full[start]) {
                val cut = full.copyOfRange(0, start) + length.toByte() + full.copyOfRange(start + 1, start + length) +
                    full.copyOfRange(start + full[start], full.size)
                UsbDescriptorParser.parse(cut)
            }
        }
    }

    @Test
    fun `an input beside a UAC1 asynchronous output is its feedback without usage bits`() {
        val blob = DescriptorBlob()
        blob.descriptor(0x02, 0, 0, 2, 1, 0, 0xC0, 50)
        blob.descriptor(0x04, 0, 0, 0, 1, 1, 0, 0)
        blob.descriptor(0x24, 0x01, 0x00, 0x01, 40, 0, 1, 1)
        blob.descriptor(0x24, 0x02, 0x01, 0x01, 0x01, 0, 2, 3, 0, 0, 0)
        blob.descriptor(0x24, 0x03, 0x03, 0x02, 0x03, 0, 0x01, 0)
        blob.descriptor(0x04, 1, 1, 2, 1, 2, 0, 0)
        blob.descriptor(0x24, 0x01, 0x01, 1, 0x01, 0x00)
        blob.descriptor(0x24, 0x02, 0x01, 2, 2, 16, 1, *rate3(44_100))
        blob.descriptor(0x05, 0x01, 0x05, 200, 0, 1, 0, 0x81) // iso OUT, asynchronous
        blob.descriptor(0x25, 0x01, 0x01, 0, 0, 0)
        blob.descriptor(0x05, 0x81, 0x01, 3, 0, 1, 2, 0) // iso IN, no usage bits
        val alt = parseOk(blob.build()).playbackAltSettings.single()
        assertThat(alt.dataEndpoint.address).isEqualTo(0x01)
        assertThat(alt.feedbackEndpoint?.address).isEqualTo(0x81)
    }
}
