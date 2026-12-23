package io.github.norbertque.pixeltone.usb

import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.UnstableApi

/**
 * Three to eight channels folded into stereo for a two-channel DAC: centre and surrounds at −3 dB,
 * the LFE left out (ITU-R BS.775), scaled so that full scale on every channel still fits. Only ever
 * on the converted path; the badge says so.
 */
@UnstableApi
internal fun surroundToStereo(): ChannelMixingAudioProcessor =
    ChannelMixingAudioProcessor().apply {
        for (channels in SURROUND) putChannelMixingMatrix(toStereo(channels))
    }

/** The channel counts [surroundToStereo] takes. */
internal val SURROUND = 3..8

private const val MINUS_3_DB = 0.70710677f

private val FRONT_LEFT = listOf(1f, 0f)
private val FRONT_RIGHT = listOf(0f, 1f)
private val CENTRE = listOf(MINUS_3_DB, MINUS_3_DB)
private val LFE = listOf(0f, 0f)
private val LEFT = listOf(MINUS_3_DB, 0f)
private val RIGHT = listOf(0f, MINUS_3_DB)
private val BACK_CENTRE = listOf(0.5f, 0.5f)

/** Rows are the input channels in Android's order for that many; columns L R. */
@UnstableApi
private fun toStereo(channels: Int): ChannelMixingMatrix {
    val rows = when (channels) {
        3 -> listOf(FRONT_LEFT, FRONT_RIGHT, CENTRE)
        4 -> listOf(FRONT_LEFT, FRONT_RIGHT, LEFT, RIGHT)
        5 -> listOf(FRONT_LEFT, FRONT_RIGHT, CENTRE, LEFT, RIGHT)
        6 -> listOf(FRONT_LEFT, FRONT_RIGHT, CENTRE, LFE, LEFT, RIGHT)
        7 -> listOf(FRONT_LEFT, FRONT_RIGHT, CENTRE, LFE, LEFT, RIGHT, BACK_CENTRE)
        else -> listOf(FRONT_LEFT, FRONT_RIGHT, CENTRE, LFE, LEFT, RIGHT, LEFT, RIGHT)
    }
    val loudest = rows.sumOf { it[0].toDouble() }.toFloat()
    return ChannelMixingMatrix(channels, 2, rows.flatten().toFloatArray()).scaleBy(1f / loudest)
}
