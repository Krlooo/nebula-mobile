package io.github.krlooo.nebula

import android.content.pm.ActivityInfo
import android.text.format.Formatter
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class MainActivityTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun launchesAndShowsTheTitle() {
        compose.onNodeWithText(compose.activity.getString(R.string.home_title)).assertIsDisplayed()
    }

    @Test
    fun theNotificationCannotOpenASecondActivity() {
        val activity = compose.activity
        val info = activity.packageManager.getActivityInfo(activity.componentName, 0)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TASK, info.launchMode)
    }

    @Test
    @Config(qualifiers = "en-rUS", fontScale = 2f)
    fun numbersAreSpanishOnAnyPhoneAndTheFontScaleStays() {
        val configuration = compose.activity.resources.configuration
        assertEquals("es", configuration.locales[0].language)
        assertEquals(2f, configuration.fontScale)
        assertEquals("4,2 MB", Formatter.formatShortFileSize(compose.activity, 4L shl 20))
    }

    @Test
    fun liveTransfersAreDisabled() {
        assertFalse(BuildConfig.LIVE_TRANSFERS_ENABLED)
    }
}
