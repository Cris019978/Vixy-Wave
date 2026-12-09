package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.theme.ProgressVisualStyle
import com.example.theme.VeyraTimeFormatter
import com.example.ui.views.MorphingLoaderView
import com.example.ui.views.RemainingTimeProgressView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `app name is Vixy Wave`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Vixy : Wave", appName)
    }

    @Test
    fun `time formatter computes elapsed and remaining times accurately`() {
        assertEquals("01:25", VeyraTimeFormatter.formatElapsed(85_000L))
        assertEquals("-02:00", VeyraTimeFormatter.formatRemaining(60_000L, 180_000L))
        assertEquals("-00:00", VeyraTimeFormatter.formatRemaining(200_000L, 180_000L))
    }

    @Test
    fun `custom views instantiate and update state safely`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val loader = MorphingLoaderView(context)
        loader.setLoading(true)
        loader.setLoading(false)

        val progressView = RemainingTimeProgressView(context)
        progressView.setVisualStyle(ProgressVisualStyle.DOT_MATRIX)
        progressView.updatePlaybackProgress(30_000L, 120_000L, 60_000L, isPlaying = true)
        assertTrue(progressView.minimumHeight >= 0)
    }

    @Test
    fun `audio quality preference persists synchronously across instances`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = com.example.data.preferences.VixyAudioPreferences(context)
        assertEquals(com.example.data.preferences.AudioQualityTier.HIGH, prefs.currentState().streamingQuality)

        prefs.setStreamingQuality(com.example.data.preferences.AudioQualityTier.LOW)
        val reloaded = com.example.data.preferences.VixyAudioPreferences(context)
        assertEquals(com.example.data.preferences.AudioQualityTier.LOW, reloaded.currentState().streamingQuality)

        reloaded.setStreamingQuality(com.example.data.preferences.AudioQualityTier.STANDARD)
        assertEquals(
            com.example.data.preferences.AudioQualityTier.STANDARD,
            com.example.data.preferences.VixyAudioPreferences(context).currentState().streamingQuality
        )
    }
}
