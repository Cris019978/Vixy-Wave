package com.example

import com.example.data.model.AudioSourceType
import com.example.data.model.ResolvedAudioStream
import com.example.data.model.Track
import com.example.data.source.YoutubeOpenSourceProvider
import com.example.theme.VeyraDisplayMode
import com.example.theme.VeyraThemeState
import com.example.theme.VeyraTimeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod

class ExampleUnitTest {

    @Test
    fun `time formatter computes elapsed and remaining times accurately`() {
        assertEquals("01:25", VeyraTimeFormatter.formatElapsed(85_000L))
        assertEquals("1:01:05", VeyraTimeFormatter.formatElapsed(3_665_000L))
        assertEquals("-02:00", VeyraTimeFormatter.formatRemaining(60_000L, 180_000L))
        assertEquals("-00:00", VeyraTimeFormatter.formatRemaining(200_000L, 180_000L))
    }

    @Test
    fun `track technical summary formats local and cached remote sources`() {
        val localTrack = Track(
            id = "l1",
            title = "Test",
            artist = "Artist",
            album = "Album",
            durationMs = 120_000L,
            uri = "content://media/external/audio/media/1",
            sourceType = AudioSourceType.LOCAL,
            codec = "flac",
            bitrateKbps = 960,
            sampleRateHz = 44100
        )
        assertEquals("LOCAL · FLAC · 960 kbps · 44.1 kHz", localTrack.technicalSummary())
        assertEquals("LOCAL // FLAC", localTrack.technicalOriginLabel())
        assertEquals("44.1 kHz · 960 kbps", localTrack.technicalQualityLabel())
        assertFalse(localTrack.isLazyResolvable())

        val ytTrack = localTrack.copy(
            id = "yt_dQw4w9WgXcQ",
            uri = "vixy-yt://dQw4w9WgXcQ",
            sourceType = AudioSourceType.REMOTE_FREE,
            codec = "m4a",
            bitrateKbps = 128,
            providerId = YoutubeOpenSourceProvider.PROVIDER_ID,
            isCachedOffline = false
        )
        assertTrue(ytTrack.isLazyResolvable())
        assertEquals("YT OPEN · M4A · 128 kbps · 44.1 kHz", ytTrack.technicalSummary())
        assertEquals("YT OPEN // M4A", ytTrack.technicalOriginLabel())
    }

    @Test
    fun `youtube provider parses video ids and selects optimal progressive audio stream`() {
        assertEquals(
            "abc123XYZ",
            YoutubeOpenSourceProvider.extractVideoId("vixy-yt://abc123XYZ")
        )
        assertEquals(
            "https://www.youtube.com/watch?v=abc123XYZ",
            YoutubeOpenSourceProvider.toWatchUrl("vixy-yt://abc123XYZ")
        )

        val provider = YoutubeOpenSourceProvider()
        val torrentStream = AudioStream.Builder()
            .setId("tor")
            .setContent("magnet:?xt=urn:btih:123", false)
            .setMediaFormat(MediaFormat.M4A)
            .setAverageBitrate(320)
            .setDeliveryMethod(DeliveryMethod.TORRENT)
            .build()

        assertNull(provider.selectOptimalAudioStream(listOf(torrentStream)))

        val lowOpus = AudioStream.Builder()
            .setId("249")
            .setContent("https://example.com/249.webm", true)
            .setMediaFormat(MediaFormat.WEBMA_OPUS)
            .setAverageBitrate(50)
            .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
            .build()

        val crispM4a = AudioStream.Builder()
            .setId("140")
            .setContent("https://example.com/140.m4a", true)
            .setMediaFormat(MediaFormat.M4A)
            .setAverageBitrate(128)
            .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
            .build()

        val selected = provider.selectOptimalAudioStream(listOf(torrentStream, lowOpus, crispM4a))
        assertNotNull(selected)
        assertEquals("140", selected?.id)
    }

    @Test
    fun `resolved stream expiration check respects ttl`() {
        val fresh = ResolvedAudioStream(
            trackId = "yt_1",
            streamUrl = "https://example.com/audio.m4a",
            codec = "M4A",
            bitrateKbps = 128,
            expiresAtMs = 2_000L
        )
        assertFalse(fresh.isExpired(1_500L))
        assertTrue(fresh.isExpired(2_000L))
    }

    @Test
    fun `recommended playlist exposes accurate track count and collection metadata`() {
        val sampleTrack = Track(
            id = "yt_demo1",
            title = "Lofi Chill",
            artist = "Veyra Studio",
            album = "YouTube Open Source",
            durationMs = 180_000L,
            uri = "vixy-yt://demo1",
            artworkUri = "https://i.ytimg.com/vi/demo1/hqdefault.jpg",
            sourceType = AudioSourceType.REMOTE_FREE
        )
        val playlist = com.example.data.model.RecommendedPlaylist(
            id = "pl_lofi",
            title = "Lo-Fi Nocturno",
            subtitle = "Beats para fluir",
            badge = "2 PISTAS",
            artworkUri = sampleTrack.artworkUri,
            tracks = listOf(sampleTrack, sampleTrack.copy(id = "yt_demo2"))
        )
        assertEquals(2, playlist.trackCount)
        assertEquals("Lo-Fi Nocturno", playlist.title)
        assertFalse(playlist.isLocal)
    }

    @Test
    fun `youtube provider parses innertube, piped, and invidious audio stream fallbacks`() {
        val provider = YoutubeOpenSourceProvider()

        val innerTubeJson = """
            {
              "playabilityStatus": { "status": "OK" },
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "mimeType": "video/mp4; codecs=\"avc1\"",
                    "bitrate": 800000,
                    "url": "https://rr1.example.com/video.mp4"
                  },
                  {
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "bitrate": 131072,
                    "audioSampleRate": "44100",
                    "url": "https://rr1.example.com/audio.m4a"
                  }
                ]
              }
            }
        """.trimIndent()

        val innerResolved = provider.parseInnerTubeAudioStream(
            jsonText = innerTubeJson,
            trackId = "yt_demo1",
            requiredUserAgent = "TestAgent/1.0"
        )
        assertNotNull(innerResolved)
        assertEquals("https://rr1.example.com/audio.m4a", innerResolved?.streamUrl)
        assertEquals("M4A", innerResolved?.codec)
        assertEquals(131, innerResolved?.bitrateKbps)
        assertEquals("TestAgent/1.0", innerResolved?.requiredUserAgent)

        val pipedJson = """
            {
              "audioStreams": [
                {
                  "url": "https://piped.example.com/audio.webm",
                  "mimeType": "audio/webm; codecs=\"opus\"",
                  "bitrate": 128000,
                  "videoOnly": false
                }
              ]
            }
        """.trimIndent()
        val pipedResolved = provider.parsePipedAudioStream(pipedJson, "yt_demo1")
        assertNotNull(pipedResolved)
        assertEquals("https://piped.example.com/audio.webm", pipedResolved?.streamUrl)
        assertEquals("OPUS", pipedResolved?.codec)

        val invidiousJson = """
            {
              "adaptiveFormats": [
                {
                  "type": "audio/mp4; codecs=\"mp4a.40.2\"",
                  "bitrate": "129000",
                  "url": "https://inv.example.com/audio.m4a"
                }
              ]
            }
        """.trimIndent()
        val invResolved = provider.parseInvidiousAudioStream(invidiousJson, "yt_demo1")
        assertNotNull(invResolved)
        assertEquals("https://inv.example.com/audio.m4a", invResolved?.streamUrl)
        assertEquals("M4A", invResolved?.codec)

        val pipedSearchJson = """
            {
              "items": [
                {
                  "url": "/watch?v=demoXYZ99",
                  "title": "Ambient Drift",
                  "uploaderName": "Veyra Audio",
                  "duration": 215,
                  "thumbnail": "https://i.ytimg.com/vi/demoXYZ99/hqdefault.jpg"
                }
              ]
            }
        """.trimIndent()
        val parsedTracks = provider.parsePipedSearchTracks(pipedSearchJson)
        assertEquals(1, parsedTracks.size)
        assertEquals("yt_demoXYZ99", parsedTracks.first().id)
        assertEquals("vixy-yt://demoXYZ99", parsedTracks.first().uri)
    }

    @Test
    fun `display mode defaults to normal and resolves fullscreen cleanly`() {
        assertEquals(VeyraDisplayMode.NORMAL, VeyraThemeState().displayMode)
        assertEquals(VeyraDisplayMode.NORMAL, VeyraDisplayMode.fromId(null))
        assertEquals(VeyraDisplayMode.NORMAL, VeyraDisplayMode.fromId("unknown"))
        assertEquals(VeyraDisplayMode.FULLSCREEN, VeyraDisplayMode.fromId("fullscreen"))
    }
}
