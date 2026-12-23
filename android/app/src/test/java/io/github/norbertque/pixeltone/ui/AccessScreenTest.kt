package io.github.norbertque.pixeltone.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import com.google.common.truth.Truth.assertThat
import io.github.norbertque.pixeltone.library.AUDIO_PERMISSION
import io.github.norbertque.pixeltone.ui.theme.PixeltoneTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AccessScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** What Android answers each time it's asked; it asks the user only while the rationale is on. */
    private val answers = ArrayDeque<Boolean>()
    private var allowed = false

    private val registry = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                dispatchResult(requestCode, answers.removeFirst())
            }
        }
    }

    @Before
    fun setUp() = compose.setContent {
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
            PixeltoneTheme { AccessScreen(onAllowed = { allowed = true }) }
        }
    }

    private fun rationale(shown: Boolean) =
        shadowOf(compose.activity.packageManager).setShouldShowRequestPermissionRationale(AUDIO_PERMISSION, shown)

    private fun ask(answer: Boolean) {
        answers += answer
        compose.onNodeWithText("Allow access").performClick()
        compose.waitForIdle()
    }

    @Test
    fun aSecondRefusalLeadsToTheSettings() {
        rationale(true)
        ask(answer = false)
        compose.onNodeWithText("Allow access").assertIsDisplayed()
        // From now on Android refuses by itself.
        rationale(false)
        ask(answer = false)
        compose.onNodeWithText("Allow access").assertDoesNotExist()
        compose.onNodeWithText("Open settings").assertIsDisplayed()
    }

    @Test
    fun accessIsGiven() {
        ask(answer = true)
        assertThat(allowed).isTrue()
    }
}
