package io.github.norbertque.pixeltone.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.google.common.truth.Truth.assertThat
import io.github.norbertque.pixeltone.playback.EqSettings
import io.github.norbertque.pixeltone.playback.Sound
import io.github.norbertque.pixeltone.ui.theme.PixeltoneTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7, sdk = [35])
class SoundPageTest {
    @get:Rule
    val compose = createComposeRule()

    private var sound by mutableStateOf(Sound(eq = EqSettings(enabled = true)))

    private fun drag(band: String, to: Float) {
        compose.onNodeWithContentDescription("$band Hz").performTouchInput { swipe(center, Offset(centerX, height * to), durationMillis = 200) }
        compose.waitForIdle()
    }

    @Test
    fun movingABandAgainKeepsWhatWasSetOnTheOthers() {
        compose.setContent { PixeltoneTheme { SoundContent(sound, onChange = { sound = it(sound) }, usbExclusive = false, onBack = {}) } }
        drag("31", to = 0.2f)
        drag("1k", to = 0.8f)
        val lowered = sound.eq.gainsDb[5]
        assertThat(lowered).isLessThan(0f)
        drag("31", to = 0.3f)
        assertThat(sound.eq.gainsDb[0]).isGreaterThan(0f)
        assertThat(sound.eq.gainsDb[5]).isEqualTo(lowered)
    }
}
