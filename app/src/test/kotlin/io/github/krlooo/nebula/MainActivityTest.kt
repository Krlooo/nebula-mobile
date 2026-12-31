package io.github.krlooo.nebula

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MainActivityTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun launchesAndShowsTheTitle() {
        compose.onNodeWithText(compose.activity.getString(R.string.home_title)).assertIsDisplayed()
    }

    @Test
    fun liveTransfersAreDisabled() {
        assertFalse(BuildConfig.LIVE_TRANSFERS_ENABLED)
    }
}
