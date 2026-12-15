package com.example

import com.example.data.local.UserPlaylistCodec
import com.example.data.model.AudioSourceType
import com.example.data.model.RecommendedPlaylist
import com.example.data.model.RemoteCollectionKind
import com.example.data.model.RemoteSearchFilter
import com.example.data.model.ResolvedAudioStream
import com.example.data.model.Track
import com.example.data.model.UserPlaylist
import com.example.data.source.YoutubeOpenSourceProvider
import com.example.data.source.innertube.AudioStreamResolver
import com.example.data.source.innertube.InnerTubeStreamResolver
import com.example.data.source.innertube.YouTubeMusicInnerTubeClient
import com.example.data.source.newpipe.NewPipeCatalogClient
import com.example.data.source.newpipe.NewPipeStreamResolver
import com.example.data.repository.LyricsRepository
import com.example.data.repository.SyncedLyricLine
import com.example.playback.PlaybackQueueManager
import com.example.playback.PlaybackStateSnapshot
import com.example.theme.ArtworkDisplayStyle
import com.example.theme.PlayerVisualStyle
import com.example.theme.ProgressVisualStyle
import com.example.theme.VeyraDisplayMode
import com.example.theme.VeyraThemeState
import com.example.theme.VeyraTimeFormatter
import com.example.ui.player.PlayerStyle2Controller
import com.example.ui.player.PlayerUiState
import com.example.ui.player.PlayerViewModel
import com.example.ui.views.FloatingNavBarView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody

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
            codec = "opus",
            bitrateKbps = 136,
            providerId = YoutubeOpenSourceProvider.PROVIDER_ID,
            isCachedOffline = false
        )
        assertTrue(ytTrack.isLazyResolvable())
        assertEquals("YT OPEN · OPUS · 136 kbps · 44.1 kHz", ytTrack.technicalSummary())
        assertEquals("YT OPEN // OPUS", ytTrack.technicalOriginLabel())
    }

    @Test
    fun `innertube client parses songs, albums, playlists, square artwork, and explore mixes`() {
        assertEquals(
            "abc123XYZ",
            YoutubeOpenSourceProvider.extractVideoId("vixy-yt://abc123XYZ")
        )
        assertEquals(
            "https://www.youtube.com/watch?v=abc123XYZ",
            YoutubeOpenSourceProvider.toWatchUrl("vixy-yt://abc123XYZ")
        )
        assertEquals(
            "https://lh3.googleusercontent.com/cover=w544-h544-l90-rj",
            YouTubeMusicInnerTubeClient.upgradeSquareArtworkUrl(
                "https://lh3.googleusercontent.com/cover=w120-h120-l90-rj"
            )
        )

        val provider = YoutubeOpenSourceProvider()
        val searchJson = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "musicShelfRenderer": {
                                  "continuations": [
                                    { "nextContinuationData": { "continuation": "NEXT_PAGE_TOKEN_1" } }
                                  ],
                                  "contents": [
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "playlistItemData": { "videoId": "songXYZ01" },
                                        "thumbnail": {
                                          "musicThumbnailRenderer": {
                                            "thumbnail": {
                                              "thumbnails": [
                                                { "url": "https://lh3.googleusercontent.com/art1=w60-h60-l90-rj", "width": 60 }
                                              ]
                                            }
                                          }
                                        },
                                        "flexColumns": [
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Midnight Drift" } ] } } },
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Canción • Veyra Pulse • Neon Tape • 3:42" } ] } } }
                                        ]
                                      }
                                    },
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_album01" } },
                                        "thumbnail": {
                                          "musicThumbnailRenderer": {
                                            "thumbnail": {
                                              "thumbnails": [
                                                { "url": "https://lh3.googleusercontent.com/alb1=w120-h120-l90-rj", "width": 120 }
                                              ]
                                            }
                                          }
                                        },
                                        "flexColumns": [
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Neon Horizon" } ] } } },
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Álbum • Veyra Pulse • 2025" } ] } } }
                                        ]
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val catalog = provider.parseMusicSearchCatalog(
            jsonText = searchJson,
            query = "veyra",
            filter = RemoteSearchFilter.ALL
        )
        assertEquals("NEXT_PAGE_TOKEN_1", catalog.nextPageToken)
        assertEquals(1, catalog.songs.size)
        assertEquals("yt_songXYZ01", catalog.songs.first().id)
        assertEquals("Midnight Drift", catalog.songs.first().title)
        assertEquals("Veyra Pulse", catalog.songs.first().artist)
        assertEquals(222_000L, catalog.songs.first().durationMs)
        assertEquals(
            "https://lh3.googleusercontent.com/art1=w544-h544-l90-rj",
            catalog.songs.first().artworkUri
        )

        assertEquals(1, catalog.collections.size)
        assertEquals(RemoteCollectionKind.ALBUM, catalog.collections.first().kind)
        assertEquals("MPREb_album01", catalog.collections.first().browseId)
        assertEquals(
            "https://lh3.googleusercontent.com/alb1=w544-h544-l90-rj",
            catalog.collections.first().artworkUri
        )

        val exploreJson = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "musicCarouselShelfRenderer": {
                                  "contents": [
                                    {
                                      "musicTwoRowItemRenderer": {
                                        "title": { "runs": [ { "text": "Lo-Fi Nocturno Mix" } ] },
                                        "subtitle": { "runs": [ { "text": "Playlist • YouTube Music" } ] },
                                        "navigationEndpoint": { "browseEndpoint": { "browseId": "VLPL_mix01" } },
                                        "thumbnailRenderer": {
                                          "musicThumbnailRenderer": {
                                            "thumbnail": {
                                              "thumbnails": [
                                                { "url": "https://lh3.googleusercontent.com/mix1=w226-h226-l90-rj", "width": 226 }
                                              ]
                                            }
                                          }
                                        }
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val mixes = provider.parseExploreMixCollections(exploreJson)
        assertEquals(1, mixes.size)
        assertEquals("Lo-Fi Nocturno Mix", mixes.first().title)
        assertEquals(RemoteCollectionKind.PLAYLIST, mixes.first().kind)
        assertEquals("https://lh3.googleusercontent.com/mix1=w544-h544-l90-rj", mixes.first().artworkUri)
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
            album = "YouTube Music",
            durationMs = 180_000L,
            uri = "vixy-yt://demo1",
            artworkUri = "https://i.ytimg.com/vi/demo1/hqdefault.jpg",
            sourceType = AudioSourceType.REMOTE_FREE
        )
        val playlist = RecommendedPlaylist(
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
    fun `youtube provider parses innertube opus and m4a, piped, and invidious audio streams`() {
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
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "bitrate": 135000,
                    "audioSampleRate": "48000",
                    "url": "https://rr1.example.com/audio.webm"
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
        assertEquals("https://rr1.example.com/audio.webm", innerResolved?.streamUrl)
        assertEquals("Opus", innerResolved?.codec)
        assertEquals(135, innerResolved?.bitrateKbps)
        assertEquals(48000, innerResolved?.sampleRateHz)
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
        assertEquals("Opus", pipedResolved?.codec)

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
        assertEquals("AAC", invResolved?.codec)

        val pipedSearchJson = """
            {
              "items": [
                {
                  "url": "/watch?v=demoXYZ99",
                  "title": "Ambient Drift",
                  "uploaderName": "Veyra Audio",
                  "duration": 215,
                  "thumbnail": "https://i.ytimg.com/vi/demoXYZ99/mqdefault.jpg"
                }
              ]
            }
        """.trimIndent()
        val parsedTracks = provider.parsePipedSearchTracks(pipedSearchJson)
        assertEquals(1, parsedTracks.size)
        assertEquals("yt_demoXYZ99", parsedTracks.first().id)
        assertEquals("vixy-yt://demoXYZ99", parsedTracks.first().uri)
        assertEquals("https://i.ytimg.com/vi/demoXYZ99/hqdefault.jpg", parsedTracks.first().artworkUri)
    }

    @Test
    fun `display mode defaults to normal and resolves fullscreen cleanly`() {
        assertEquals(VeyraDisplayMode.NORMAL, VeyraThemeState().displayMode)
        assertEquals(VeyraDisplayMode.NORMAL, VeyraDisplayMode.fromId(null))
        assertEquals(VeyraDisplayMode.NORMAL, VeyraDisplayMode.fromId("unknown"))
        assertEquals(VeyraDisplayMode.FULLSCREEN, VeyraDisplayMode.fromId("fullscreen"))
    }

    @Test
    fun `artwork style defaults to photo ambient and resolves 75 fade cleanly`() {
        assertEquals(ArtworkDisplayStyle.PHOTO_AMBIENT, VeyraThemeState().artworkStyle)
        assertEquals(ArtworkDisplayStyle.PHOTO_AMBIENT, ArtworkDisplayStyle.fromId(null))
        assertEquals(ArtworkDisplayStyle.PHOTO_AMBIENT, ArtworkDisplayStyle.fromId("unknown"))
        assertEquals(ArtworkDisplayStyle.EXPANDED_75_FADE, ArtworkDisplayStyle.fromId("expanded_75_fade"))
    }

    @Test
    fun `play count only increments when track is ready and actively playing`() {
        val loadingOffline = PlaybackStateSnapshot(
            isConnected = true,
            isPlaying = false,
            isReady = false,
            isBuffering = true,
            currentMediaId = "yt_offline1",
            positionMs = 0L
        )
        assertFalse(PlayerViewModel.shouldRecordPlay(loadingOffline, null))

        val failedLoad = loadingOffline.copy(
            isBuffering = false,
            errorMessage = "Sin conexión a internet"
        )
        assertFalse(PlayerViewModel.shouldRecordPlay(failedLoad, null))

        val readyZeroMs = PlaybackStateSnapshot(
            isConnected = true,
            isPlaying = true,
            isReady = true,
            isBuffering = false,
            currentMediaId = "yt_online1",
            positionMs = 0L
        )
        assertFalse(PlayerViewModel.shouldRecordPlay(readyZeroMs, null))

        val activelyPlaying = readyZeroMs.copy(positionMs = 250L)
        assertTrue(PlayerViewModel.shouldRecordPlay(activelyPlaying, null))
        assertFalse(PlayerViewModel.shouldRecordPlay(activelyPlaying, "yt_online1"))
    }

    @Test
    fun `innertube extracts ranked audio candidates, filters m3u8, and detects playability restrictions`() {
        val provider = YoutubeOpenSourceProvider()

        val multiFormatJson = """
            {
              "playabilityStatus": { "status": "OK" },
              "streamingData": {
                "expiresInSeconds": "21540",
                "adaptiveFormats": [
                  {
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "bitrate": 131072,
                    "url": "https://rr1.example.com/hls/playlist.m3u8"
                  },
                  {
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "bitrate": 142000,
                    "audioSampleRate": "48000",
                    "url": "https://rr1.example.com/audio.webm"
                  },
                  {
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "bitrate": 129000,
                    "audioSampleRate": "44100",
                    "url": "https://rr1.example.com/audio.m4a"
                  }
                ],
                "formats": [
                  {
                    "mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"",
                    "bitrate": 500000,
                    "url": "https://rr1.example.com/progressive18.mp4"
                  }
                ]
              }
            }
        """.trimIndent()

        val candidates = provider.parseInnerTubeAudioCandidates(
            jsonText = multiFormatJson,
            trackId = "yt_cand1",
            requiredUserAgent = "VR-Agent/1.65"
        )
        assertEquals(3, candidates.size)
        assertEquals("https://rr1.example.com/audio.webm", candidates[0].streamUrl)
        assertEquals("https://rr1.example.com/audio.m4a", candidates[1].streamUrl)
        assertEquals("https://rr1.example.com/progressive18.mp4", candidates[2].streamUrl)
        assertFalse(candidates.any { it.streamUrl.contains(".m3u8") })

        val restrictedJson = """
            {
              "playabilityStatus": {
                "status": "LOGIN_REQUIRED",
                "reason": "Sign in to confirm you're not a bot"
              }
            }
        """.trimIndent()
        assertEquals(
            "Sign in to confirm you're not a bot",
            provider.extractPlayabilityFailure(restrictedJson)
        )
        assertTrue(provider.parseInnerTubeAudioCandidates(restrictedJson, "yt_r1").isEmpty())

        val invidiousMuxedJson = """
            {
              "adaptiveFormats": [],
              "formatStreams": [
                {
                  "type": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"",
                  "bitrate": "360000",
                  "url": "https://inv.example.com/progressive.mp4"
                }
              ]
            }
        """.trimIndent()
        val invCandidates = provider.parseInvidiousAudioCandidates(invidiousMuxedJson, "yt_inv1")
        assertEquals(1, invCandidates.size)
        assertEquals("https://inv.example.com/progressive.mp4", invCandidates.first().streamUrl)
    }

    @Test
    fun `innertube search falls back to ytimg cover when thumbnail renderer is missing`() {
        val provider = YoutubeOpenSourceProvider()
        val searchMissingThumb = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "musicShelfRenderer": {
                                  "contents": [
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "playlistItemData": { "videoId": "vidFallBack1" },
                                        "flexColumns": [
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Abrázame Jesús" } ] } } },
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Canción • Artista • 4:46" } ] } } }
                                        ]
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val catalog = provider.parseMusicSearchCatalog(searchMissingThumb, "abrazame")
        assertEquals(1, catalog.songs.size)
        assertEquals("https://i.ytimg.com/vi/vidFallBack1/hqdefault.jpg", catalog.songs.first().artworkUri)
    }

    @Test
    fun `innertube catalog client delegates playback streams to decoupled AudioStreamResolver`() {
        var invokedWithExcluded: Set<String>? = null
        val stubResolver = object : AudioStreamResolver {
            override fun resolveStream(
                videoId: String,
                trackId: String,
                excludedUrls: Set<String>
            ): ResolvedAudioStream {
                invokedWithExcluded = excludedUrls
                return ResolvedAudioStream(
                    trackId = trackId,
                    streamUrl = "https://stream.example.com/$videoId.webm",
                    codec = "OPUS",
                    bitrateKbps = 136,
                    sampleRateHz = 48000
                )
            }
        }
        val catalogClient = YouTubeMusicInnerTubeClient(streamResolver = stubResolver)
        val resolved = catalogClient.resolveAudioStream(
            videoId = "abc123",
            trackId = "yt_abc123",
            excludedUrls = setOf("https://blocked.example.com/old.m4a")
        )
        assertEquals("https://stream.example.com/abc123.webm", resolved.streamUrl)
        assertEquals(setOf("https://blocked.example.com/old.m4a"), invokedWithExcluded)
    }

    @Test
    fun `stream resolver configures multi-profile fallback with native mobile header isolation`() {
        val clients = InnerTubeStreamResolver.PLAYER_CLIENTS
        assertTrue(clients.size >= 4)
        assertEquals("ANDROID_VR", clients.first().clientName)
        assertTrue(clients.first().isNativeMobile)
        assertTrue(clients.any { it.clientName == "IOS" && it.isNativeMobile })
        assertTrue(clients.any { it.clientName == "TVHTML5" && !it.isNativeMobile })
        assertEquals(ProgressVisualStyle.ORGANIC_WAVE, VeyraThemeState().progressStyle)
    }

    @Test
    fun `newpipe stream resolver ranks progressive opus ahead of m4a and ignores hls`() {
        val hlsStream = AudioStream.Builder()
            .setId("234")
            .setContent("https://rr1.example.com/hls/playlist.m3u8", true)
            .setMediaFormat(MediaFormat.M4A)
            .setDeliveryMethod(DeliveryMethod.HLS)
            .setAverageBitrate(128)
            .build()

        val m4aStream = AudioStream.Builder()
            .setId("140")
            .setContent("https://rr1.example.com/audio140.m4a", true)
            .setMediaFormat(MediaFormat.M4A)
            .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
            .setAverageBitrate(129)
            .setAudioTrackType(AudioTrackType.ORIGINAL)
            .build()

        val opusStream = AudioStream.Builder()
            .setId("251")
            .setContent("https://rr1.example.com/audio251.webm", true)
            .setMediaFormat(MediaFormat.WEBMA_OPUS)
            .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
            .setAverageBitrate(160)
            .setAudioTrackType(AudioTrackType.ORIGINAL)
            .build()

        val resolver = NewPipeStreamResolver(fallbackResolver = null)
        val ranked = resolver.rankAudioStreams(
            streams = listOf(hlsStream, m4aStream, opusStream),
            trackId = "yt_np1"
        )

        assertEquals(2, ranked.size)
        assertEquals("https://rr1.example.com/audio251.webm", ranked[0].streamUrl)
        assertEquals("Opus", ranked[0].codec)
        assertEquals(160, ranked[0].bitrateKbps)
        assertEquals("https://rr1.example.com/audio140.m4a", ranked[1].streamUrl)
        assertEquals("AAC", ranked[1].codec)

        var resolvedId: String? = null
        val catalog = NewPipeCatalogClient(streamResolver = object : AudioStreamResolver {
            override fun resolveStream(
                videoId: String,
                trackId: String,
                excludedUrls: Set<String>
            ): ResolvedAudioStream {
                resolvedId = videoId
                return ranked.first()
            }
        })
        val picked = catalog.resolveAudioStream("npVid99", "yt_npVid99")
        assertEquals("npVid99", resolvedId)
        assertEquals("Opus", picked.codec)
        assertEquals(30_000L, FloatingNavBarView.IDLE_COLLAPSE_TIMEOUT_MS)
    }

    @Test
    fun `lyrics parser and ui state upcoming track resolve accurately`() {
        assertEquals("Cool For The Summer", LyricsRepository.cleanQueryPart("Cool For The Summer (Slowed)"))
        assertEquals("Enmity", LyricsRepository.cleanQueryPart("Enmity - Topic"))

        val parsed = LyricsRepository.parseLrcLines(
            """
            [00:12.50]Tell me what you want
            [00:16.200]What you like, it's okay
            """.trimIndent()
        )
        assertEquals(2, parsed.size)
        assertEquals(12_500L, parsed[0].timeMs)
        assertEquals("Tell me what you want", parsed[0].text)
        assertEquals(16_200L, parsed[1].timeMs)

        val t1 = Track("1", "Uno", "A", "Alb", 1000L, "u1", sourceType = AudioSourceType.LOCAL)
        val t2 = Track("2", "Dos", "A", "Alb", 1000L, "u2", sourceType = AudioSourceType.LOCAL)
        val t3 = Track("3", "Tres", "A", "Alb", 1000L, "u3", sourceType = AudioSourceType.LOCAL)

        val stateMid = PlayerUiState(
            activeQueueTracks = listOf(t1, t2, t3),
            currentQueueIndex = 0,
            currentTrack = t1
        )
        assertEquals(t2, stateMid.nextTrack)

        val stateLastRepeat = PlayerUiState(
            activeQueueTracks = listOf(t1, t2, t3),
            currentQueueIndex = 2,
            currentTrack = t3,
            playback = PlaybackStateSnapshot(repeatMode = androidx.media3.common.Player.REPEAT_MODE_ALL)
        )
        assertEquals(t1, stateLastRepeat.nextTrack)
    }

    @Test
    fun `player visual style defaults to style 1 and resolves style 2 cleanly`() {
        assertEquals(PlayerVisualStyle.STYLE_ONE_IMMERSIVE, VeyraThemeState().playerStyle)
        assertEquals(PlayerVisualStyle.STYLE_ONE_IMMERSIVE, PlayerVisualStyle.fromId(null))
        assertEquals(PlayerVisualStyle.STYLE_ONE_IMMERSIVE, PlayerVisualStyle.fromId("unknown"))
        assertEquals(PlayerVisualStyle.STYLE_TWO_MODULAR, PlayerVisualStyle.fromId("style_two_modular"))
    }

    @Test
    fun `style 2 synced lyric lookup, offset formatting, and offline cache flags work cleanly`() {
        val lines = listOf(
            SyncedLyricLine(5_000L, "Primera línea"),
            SyncedLyricLine(12_000L, "Segunda línea"),
            SyncedLyricLine(20_000L, "Tercera línea")
        )
        assertEquals(-1, PlayerStyle2Controller.findActiveLyricIndex(lines, 2_000L))
        assertEquals(0, PlayerStyle2Controller.findActiveLyricIndex(lines, 5_000L))
        assertEquals(1, PlayerStyle2Controller.findActiveLyricIndex(lines, 15_000L))
        assertEquals(2, PlayerStyle2Controller.findActiveLyricIndex(lines, 30_000L))

        assertEquals("0.0s", PlayerStyle2Controller.formatOffsetSeconds(0L))
        assertEquals("+0.5s", PlayerStyle2Controller.formatOffsetSeconds(500L))
        assertEquals("-1.5s", PlayerStyle2Controller.formatOffsetSeconds(-1500L))

        val cachedRemote = Track(
            id = "yt_offline99",
            title = "Llorarás",
            artist = "Dimension Latina",
            album = "YouTube Music",
            durationMs = 240_000L,
            uri = "vixy-yt://offline99",
            sourceType = AudioSourceType.REMOTE_FREE,
            codec = "opus",
            bitrateKbps = 160,
            providerId = YoutubeOpenSourceProvider.PROVIDER_ID,
            isCachedOffline = true
        )
        assertEquals("OPUS · 160 kbps", PlayerStyle2Controller.formatStyle2AudioSpec(cachedRemote))
        assertTrue(cachedRemote.isCachedOffline)
        assertTrue(cachedRemote.isLazyResolvable())
    }

    @Test
    fun `style 2 pull down gesture requires 70 percent zone and deliberate downward travel`() {
        val style2Config = com.example.ui.views.PullDownConfig(
            touchSlopMultiplier = 2.35f,
            verticalBiasRatio = 1.75f
        )
        val touchSlop = 24

        // Small jitter or diagonal touch must NOT start collapse
        assertFalse(
            com.example.ui.views.PullDownGestureLogic.shouldStartPull(
                dy = 36f,
                absDx = 4f,
                touchSlopPx = touchSlop,
                config = style2Config
            )
        )
        assertFalse(
            com.example.ui.views.PullDownGestureLogic.shouldStartPull(
                dy = 70f,
                absDx = 50f,
                touchSlopPx = touchSlop,
                config = style2Config
            )
        )
        // Deliberate downward drag passes threshold
        assertTrue(
            com.example.ui.views.PullDownGestureLogic.shouldStartPull(
                dy = 72f,
                absDx = 12f,
                touchSlopPx = touchSlop,
                config = style2Config
            )
        )

        // Upward or horizontal scroll intent abandons pull candidate immediately
        assertTrue(
            com.example.ui.views.PullDownGestureLogic.shouldAbandonPullCandidate(
                dy = -32f,
                absDx = 4f,
                touchSlopPx = touchSlop
            )
        )
        assertTrue(
            com.example.ui.views.PullDownGestureLogic.shouldAbandonPullCandidate(
                dy = 8f,
                absDx = 35f,
                touchSlopPx = touchSlop
            )
        )

        // 70% upper zone includes title row (~700px of 1000px) and excludes scrubber below (~760px)
        assertTrue(
            com.example.ui.views.PullDownGestureLogic.isInsideUpperZone(
                localY = 690f,
                containerHeightPx = 1000,
                maxFraction = 0.70f
            )
        )
        assertFalse(
            com.example.ui.views.PullDownGestureLogic.isInsideUpperZone(
                localY = 760f,
                containerHeightPx = 1000,
                maxFraction = 0.70f
            )
        )

        // Small pull release snaps back; deep deliberate pull or fast downward fling commits collapse
        assertFalse(
            com.example.ui.views.PullDownGestureLogic.shouldCommitCollapse(
                offsetY = 140f,
                velocityY = 400f,
                containerHeightPx = 2400f,
                thresholdDp = 136f,
                maxFraction = 0.22f,
                velocityThreshold = 1150f,
                minVelocityDistanceDp = 36f,
                density = 3f
            )
        )
        assertTrue(
            com.example.ui.views.PullDownGestureLogic.shouldCommitCollapse(
                offsetY = 420f,
                velocityY = 200f,
                containerHeightPx = 2400f,
                thresholdDp = 136f,
                maxFraction = 0.22f,
                velocityThreshold = 1150f,
                minVelocityDistanceDp = 36f,
                density = 3f
            )
        )
    }

    @Test
    fun `playback queue windowing caps large libraries at 60 items while preserving target track`() {
        val tracks = (0 until 698).map { i ->
            Track(
                id = "t_$i",
                title = "Track $i",
                artist = "Artist",
                album = "Album",
                durationMs = 180_000L,
                uri = "file:///music/$i.mp3",
                sourceType = AudioSourceType.LOCAL
            )
        }

        // Start of large library
        val startWin = PlaybackQueueManager.buildQueueWindow(tracks, targetIndex = 0)
        assertEquals(60, startWin.windowTracks.size)
        assertEquals(0, startWin.windowStartIndex)
        assertEquals(0, startWin.targetIndexInWindow)
        assertEquals("t_0", startWin.windowTracks[startWin.targetIndexInWindow].id)

        // Middle of large library keeps lookbehind & target exact
        val midWin = PlaybackQueueManager.buildQueueWindow(tracks, targetIndex = 350)
        assertEquals(60, midWin.windowTracks.size)
        assertEquals("t_350", midWin.windowTracks[midWin.targetIndexInWindow].id)

        // End of large library clamps window start to tracks.size - 60
        val endWin = PlaybackQueueManager.buildQueueWindow(tracks, targetIndex = 695)
        assertEquals(60, endWin.windowTracks.size)
        assertEquals(638, endWin.windowStartIndex)
        assertEquals("t_695", endWin.windowTracks[endWin.targetIndexInWindow].id)

        // Small queue remains unwindowed
        val smallTracks = tracks.take(12)
        val smallWin = PlaybackQueueManager.buildQueueWindow(smallTracks, targetIndex = 5)
        assertEquals(12, smallWin.windowTracks.size)
        assertEquals(0, smallWin.windowStartIndex)
        assertEquals(5, smallWin.targetIndexInWindow)
    }

    @Test
    fun `user playlist codec deduplicates track ids, handles blanks, and derives artwork`() {
        val encoded = UserPlaylistCodec.encodeTrackIds(listOf("t1", "t2", "t1", "t3"))
        assertEquals(listOf("t1", "t2", "t3"), UserPlaylistCodec.decodeTrackIds(encoded))
        assertTrue(UserPlaylistCodec.decodeTrackIds("").isEmpty())
        assertTrue(UserPlaylistCodec.decodeTrackIds("not-json").isEmpty())

        val trackNoArt = Track("1", "Uno", "A", "Alb", 1000L, "u1", artworkUri = null, sourceType = AudioSourceType.LOCAL)
        val trackWithArt = Track("2", "Dos", "A", "Alb", 1000L, "u2", artworkUri = "https://example.com/art.jpg", sourceType = AudioSourceType.LOCAL)
        val playlist = UserPlaylist(
            id = "pl_1",
            name = "Mi Mix",
            tracks = listOf(trackNoArt, trackWithArt),
            createdAtMs = 10L,
            updatedAtMs = 20L
        )
        assertEquals(2, playlist.trackCount)
        assertEquals("https://example.com/art.jpg", playlist.artworkUri)
    }

    @Test
    fun `wireframe theme mode, 8 accent swatches, appearance flags, and notifications resolve cleanly`() {
        val defaults = VeyraThemeState()
        assertEquals(com.example.theme.VeyraThemeMode.DARK, defaults.themeMode)
        assertEquals(com.example.theme.VeyraThemeMode.LIGHT, com.example.theme.VeyraThemeMode.fromId("light"))
        assertEquals(com.example.theme.VeyraThemeMode.DARK, com.example.theme.VeyraThemeMode.fromId("unknown"))
        assertEquals(com.example.theme.VeyraThemeMode.AUTO, com.example.theme.VeyraThemeMode.fromId("auto"))

        assertEquals(8, com.example.theme.VeyraAccent.entries.size)
        assertTrue(defaults.dynamicBackground)
        assertFalse(defaults.reduceAnimations)
        assertTrue(defaults.syncLyricsEnabled)
        assertEquals("Usuario", defaults.userName)

        assertEquals(7, com.example.ui.player.WireframeSubScreen.entries.size)
        assertEquals(5, com.example.data.model.RemoteSearchFilter.entries.size)
        assertEquals(3, com.example.ui.player.LibraryFilterMode.entries.size)

        val notif = com.example.ui.player.VixyNotificationItem(
            id = "dl_1",
            title = "Descarga completada",
            message = "Canción de prueba",
            timestampMs = 1_000L,
            kind = com.example.ui.player.VixyNotificationKind.DOWNLOAD_COMPLETE,
            trackId = "yt_1"
        )
        assertEquals(com.example.ui.player.VixyNotificationKind.DOWNLOAD_COMPLETE, notif.kind)
        assertEquals("yt_1", notif.trackId)
    }

    @Test
    fun `vixy audio effects manager supports dynamics processing, fallback, bass boost, and clean lifecycle`() {
        // Conservative fixed defaults preserve musical dynamics without heavy compression or clipping
        assertEquals(2.0f, com.example.playback.VixyAudioDefaults.MBC_RATIO, 0.01f)
        assertEquals(-18.0f, com.example.playback.VixyAudioDefaults.MBC_THRESHOLD_DB, 0.01f)
        assertEquals(-1.5f, com.example.playback.VixyAudioDefaults.LIMITER_THRESHOLD_DB, 0.01f)
        assertEquals(350, com.example.playback.VixyAudioDefaults.FALLBACK_LOUDNESS_GAIN_MB)
        assertEquals(450.toShort(), com.example.playback.VixyAudioDefaults.BASS_BOOST_STRENGTH)

        class FakeDynamics(val sessionId: Int, var failOnEnable: Boolean = false) :
            com.example.playback.DynamicsNormalizationHandle {
            var active = false
            var released = false
            override fun setEnabled(enabled: Boolean) {
                if (failOnEnable && enabled) throw IllegalStateException("HAL rejected DynamicsProcessing")
                active = enabled
            }
            override fun release() {
                released = true
            }
        }

        class FakeFallbackLoudness(val sessionId: Int) : com.example.playback.FallbackLoudnessHandle {
            var gainMb = 0
            var active = false
            var released = false
            override fun setTargetGain(gainMb: Int) {
                this.gainMb = gainMb
            }
            override fun setEnabled(enabled: Boolean) {
                active = enabled
            }
            override fun release() {
                released = true
            }
        }

        class FakeBass(val sessionId: Int, override val strengthSupported: Boolean = true) :
            com.example.playback.BassBoostHandle {
            var currentStrength: Short = 0
            var active = false
            var released = false
            override fun setStrength(strength: Short) {
                currentStrength = strength
            }
            override fun setEnabled(enabled: Boolean) {
                active = enabled
            }
            override fun release() {
                released = true
            }
        }

        var dynamicsSupported = true
        var failDynamicsEnable = false
        val dynamicsCreated = mutableListOf<FakeDynamics>()
        val fallbackCreated = mutableListOf<FakeFallbackLoudness>()
        val bassCreated = mutableListOf<FakeBass>()

        val manager = com.example.playback.VixyAudioEffectsManager(
            backend = object : com.example.playback.VixyAudioEffectBackend {
                override fun isDynamicsProcessingSupported(): Boolean = dynamicsSupported
                override fun isLoudnessEnhancerSupported(): Boolean = true
                override fun isBassBoostSupported(): Boolean = true

                override fun createDynamicsNormalization(audioSessionId: Int): com.example.playback.DynamicsNormalizationHandle? {
                    if (!dynamicsSupported) return null
                    return FakeDynamics(audioSessionId, failDynamicsEnable).also { dynamicsCreated += it }
                }

                override fun createFallbackLoudness(audioSessionId: Int): com.example.playback.FallbackLoudnessHandle? {
                    return FakeFallbackLoudness(audioSessionId).also { fallbackCreated += it }
                }

                override fun createBassBoost(audioSessionId: Int): com.example.playback.BassBoostHandle? {
                    return FakeBass(audioSessionId).also { bassCreated += it }
                }
            }
        )

        // 1. Saved preferences restored before valid session must wait for valid session & active playback
        manager.setAudioEffects(smartNormalizationEnabled = true, bassBoostEnabled = false)
        manager.onAudioSessionIdChanged(androidx.media3.common.C.AUDIO_SESSION_ID_UNSET)
        assertEquals(com.example.playback.NormalizationEngineMode.NONE, manager.activeNormalizationMode)
        assertFalse(manager.isBassBoostAttached)

        // 2. Valid session + STATE_READY attaches only Smart Normalization (DynamicsProcessing)
        manager.onAudioSessionIdChanged(101)
        manager.onPlaybackStateChanged(androidx.media3.common.Player.STATE_READY, 101)
        assertEquals(
            com.example.playback.NormalizationEngineMode.DYNAMICS_PROCESSING,
            manager.activeNormalizationMode
        )
        assertEquals(1, dynamicsCreated.size)
        assertTrue(dynamicsCreated[0].active)
        assertFalse(manager.isBassBoostAttached)

        // 3. Enable Bass Boost simultaneously -> both active without duplicate DynamicsProcessing instances
        manager.setAudioEffects(smartNormalizationEnabled = true, bassBoostEnabled = true)
        assertEquals(1, dynamicsCreated.size)
        assertTrue(manager.isBassBoostAttached)
        assertEquals(1, bassCreated.size)
        assertTrue(bassCreated[0].active)
        assertEquals(com.example.playback.VixyAudioDefaults.BASS_BOOST_STRENGTH, bassCreated[0].currentStrength)

        // 4. Track change keeping same sessionId does NOT duplicate or recreate effects unnecessarily
        manager.onTrackChanged(101, androidx.media3.common.Player.STATE_READY)
        assertEquals(1, dynamicsCreated.size)
        assertEquals(1, bassCreated.size)

        // 5. Disable Smart Normalization individually -> releases DynamicsProcessing while Bass Boost stays active
        manager.setAudioEffects(smartNormalizationEnabled = false, bassBoostEnabled = true)
        assertTrue(dynamicsCreated[0].released)
        assertEquals(com.example.playback.NormalizationEngineMode.NONE, manager.activeNormalizationMode)
        assertTrue(manager.isBassBoostAttached)
        assertTrue(bassCreated[0].active)

        // 6. Session ID change releases previous BassBoost and recreates on new session
        manager.onAudioSessionIdChanged(202)
        assertTrue(bassCreated[0].released)
        assertEquals(202, manager.currentSessionId)
        assertEquals(2, bassCreated.size)
        assertEquals(202, bassCreated[1].sessionId)
        assertTrue(bassCreated[1].active)

        // 7. Device without DynamicsProcessing falls back cleanly to conservative LoudnessEnhancer
        dynamicsSupported = false
        manager.setAudioEffects(smartNormalizationEnabled = true, bassBoostEnabled = true)
        assertEquals(
            com.example.playback.NormalizationEngineMode.LOUDNESS_ENHANCER_FALLBACK,
            manager.activeNormalizationMode
        )
        assertEquals(1, fallbackCreated.size)
        assertTrue(fallbackCreated[0].active)
        assertEquals(com.example.playback.VixyAudioDefaults.FALLBACK_LOUDNESS_GAIN_MB, fallbackCreated[0].gainMb)
        assertTrue(bassCreated[1].active)

        // 8. Playback ended releases all resources cleanly; resuming STATE_READY re-attaches
        manager.onPlaybackStateChanged(androidx.media3.common.Player.STATE_ENDED, 202)
        assertTrue(fallbackCreated[0].released)
        assertTrue(bassCreated[1].released)
        assertEquals(com.example.playback.NormalizationEngineMode.NONE, manager.activeNormalizationMode)
        assertFalse(manager.isBassBoostAttached)

        // 9. Runtime DynamicsProcessing failure falls back automatically to LoudnessEnhancer without crashing
        dynamicsSupported = true
        failDynamicsEnable = true
        manager.onPlaybackStateChanged(androidx.media3.common.Player.STATE_READY, 202)
        assertEquals(
            com.example.playback.NormalizationEngineMode.LOUDNESS_ENHANCER_FALLBACK,
            manager.activeNormalizationMode
        )
        assertTrue(dynamicsCreated.last().released)
        assertTrue(fallbackCreated.last().active)
        assertTrue(bassCreated.last().active)

        // 10. Disabling both + release clears everything cleanly
        manager.setAudioEffects(smartNormalizationEnabled = false, bassBoostEnabled = false)
        assertTrue(fallbackCreated.last().released)
        assertTrue(bassCreated.last().released)
        manager.release()
        assertEquals(androidx.media3.common.C.AUDIO_SESSION_ID_UNSET, manager.currentSessionId)
    }

    @Test
    fun `track metadata inspector formats year, codec, bitrate, file size, and local paths cleanly`() {
        val inspector = com.example.data.source.TrackMetadataInspector
        assertEquals("2024", inspector.formatYear(2024, "Album_A"))
        assertEquals("2021", inspector.formatYear(null, "Midnight (2021 Remaster)"))
        assertEquals("N/D", inspector.formatYear(0, "No Year"))

        assertEquals("FLAC", inspector.resolveCodecLabel("flac", null, null))
        assertEquals("MP3", inspector.resolveCodecLabel("AUDIO", "audio/mpeg", "song.mp3"))
        assertEquals("FLAC", inspector.resolveCodecLabel("AUDIO", "audio/x-flac", null))
        assertEquals("AAC / M4A", inspector.resolveCodecLabel("mp4", null, null))

        assertEquals("850 kbps", inspector.formatBitrate(850))
        assertEquals("N/D", inspector.formatBitrate(0))

        assertEquals("14.5 MB", inspector.formatFileSize((14.5 * 1024 * 1024).toLong()))
        assertEquals("512 KB", inspector.formatFileSize(512L * 1024L))
        assertEquals("N/D", inspector.formatFileSize(null))

        assertEquals(
            "/storage/emulated/0/Music/Artista_1/Album_A/Cancion_1.flac",
            inspector.buildLocalDisplayPath(
                directDataPath = "/storage/emulated/0/Music/Artista_1/Album_A/Cancion_1.flac",
                relativePath = "Music/Artista_1/Album_A/",
                displayName = "Cancion_1.flac",
                fallbackUri = "content://media/external/audio/media/42"
            )
        )
        assertEquals(
            "/storage/emulated/0/Music/Artista_1/Album_A/Cancion_1.flac",
            inspector.buildLocalDisplayPath(
                directDataPath = null,
                relativePath = "Music/Artista_1/Album_A/",
                displayName = "Cancion_1.flac",
                fallbackUri = "content://media/external/audio/media/42"
            )
        )
    }

    @Test
    fun `swipe up gesture logic isolates deliberate upward swipe from pull down and horizontal scrub`() {
        val touchSlop = 24
        val config = com.example.ui.views.SwipeUpConfig()

        // Downward pull or small upward jitter must NOT trigger swipe-up
        assertFalse(com.example.ui.views.SwipeUpGestureLogic.shouldStartSwipeUp(dy = 60f, absDx = 4f, touchSlopPx = touchSlop, config = config))
        assertFalse(com.example.ui.views.SwipeUpGestureLogic.shouldStartSwipeUp(dy = -30f, absDx = 4f, touchSlopPx = touchSlop, config = config))
        assertFalse(com.example.ui.views.SwipeUpGestureLogic.shouldStartSwipeUp(dy = -60f, absDx = 45f, touchSlopPx = touchSlop, config = config))

        // Deliberate upward drag triggers swipe-up
        assertTrue(com.example.ui.views.SwipeUpGestureLogic.shouldStartSwipeUp(dy = -64f, absDx = 12f, touchSlopPx = touchSlop, config = config))

        // Downward drag or horizontal seek scrub abandons swipe-up candidate
        assertTrue(com.example.ui.views.SwipeUpGestureLogic.shouldAbandonSwipeUpCandidate(dy = 32f, absDx = 4f, touchSlopPx = touchSlop))
        assertTrue(com.example.ui.views.SwipeUpGestureLogic.shouldAbandonSwipeUpCandidate(dy = -10f, absDx = 34f, touchSlopPx = touchSlop))

        // Commit requires deliberate travel or strong upward fling
        assertFalse(com.example.ui.views.SwipeUpGestureLogic.shouldCommitSwipeUp(upwardDistancePx = 80f, velocityY = -200f, density = 3f))
        assertTrue(com.example.ui.views.SwipeUpGestureLogic.shouldCommitSwipeUp(upwardDistancePx = 180f, velocityY = -100f, density = 3f))
        assertTrue(com.example.ui.views.SwipeUpGestureLogic.shouldCommitSwipeUp(upwardDistancePx = 90f, velocityY = -1100f, density = 3f))
    }

    @Test
    fun `artist search matcher handles case accents partial tokens typos hybrid origin and prioritizes artist songs`() {
        val localTracks = listOf(
            Track(
                id = "loc_1",
                title = "Believer",
                artist = "Imagine Dragons",
                album = "Evolve",
                durationMs = 204_000L,
                uri = "content://media/external/audio/media/10",
                artworkUri = "content://local/evolve.jpg",
                sourceType = AudioSourceType.LOCAL
            ),
            Track(
                id = "loc_2",
                title = "Cómo Te Voy a Olvidar",
                artist = "Los Ángeles Azules",
                album = "Cómo Te Voy a Olvidar",
                durationMs = 252_000L,
                uri = "content://media/external/audio/media/11",
                sourceType = AudioSourceType.LOCAL
            )
        )
        val remoteSongs = listOf(
            Track(
                id = "yt_other",
                title = "Dragons Lair",
                artist = "Other Band",
                album = "Fantasy",
                durationMs = 190_000L,
                uri = "vixy-yt://other1",
                sourceType = AudioSourceType.REMOTE_FREE
            ),
            Track(
                id = "yt_thunder",
                title = "Thunder",
                artist = "Imagine Dragons",
                album = "Evolve",
                durationMs = 187_000L,
                uri = "vixy-yt://thunder1",
                artworkUri = "https://lh3.googleusercontent.com/art=w544-h544-l90-rj",
                sourceType = AudioSourceType.REMOTE_FREE
            )
        )

        val matcher = com.example.data.source.ArtistSearchMatcher

        // Lowercase, uppercase, 1st word, 2nd word, and typo queries resolve to Imagine Dragons as HYBRID
        for (query in listOf("imagine dragons", "IMAGINE DRAGONS", "imagine", "dragons", "imagne", "drgons")) {
            val shortcut = matcher.resolveBestArtistShortcut(
                query = query,
                localTracks = localTracks,
                remoteSongs = remoteSongs
            )
            assertNotNull("Expected artist shortcut for '$query'", shortcut)
            assertEquals("Imagine Dragons", shortcut!!.name)
            assertEquals(com.example.data.model.ArtistOriginKind.HYBRID, shortcut.origin)
        }

        // Accent-insensitive 2nd and 3rd part matching ("angeles", "azules")
        for (query in listOf("angeles", "azules", "los angeles")) {
            val shortcut = matcher.resolveBestArtistShortcut(
                query = query,
                localTracks = localTracks,
                remoteSongs = emptyList()
            )
            assertNotNull("Expected artist shortcut for '$query'", shortcut)
            assertEquals("Los Ángeles Azules", shortcut!!.name)
            assertEquals(com.example.data.model.ArtistOriginKind.LOCAL, shortcut.origin)
        }

        // Prioritize artist's own songs above unrelated tracks matching a word in title
        val prioritized = matcher.prioritizeSongsForArtist(
            songs = remoteSongs,
            matchedArtistName = "Imagine Dragons",
            query = "dragons"
        )
        assertEquals("yt_thunder", prioritized.first().id)

        // Multiple related artists resolved in relevance order (e.g. "los" or "imagine")
        val moreLocal = localTracks + listOf(
            Track(
                id = "loc_bunkers",
                title = "Bailando Solo",
                artist = "Los Bunkers",
                album = "La Velocidad",
                durationMs = 240_000L,
                uri = "content://media/external/audio/media/99",
                sourceType = AudioSourceType.LOCAL
            ),
            Track(
                id = "loc_decadentes",
                title = "La Guitarra",
                artist = "Los Auténticos Decadentes",
                album = "Mi Vida Loca",
                durationMs = 210_000L,
                uri = "content://media/external/audio/media/100",
                sourceType = AudioSourceType.LOCAL
            )
        )
        val multiArtists = matcher.resolveMatchingArtists(
            query = "los",
            localTracks = moreLocal,
            remoteSongs = emptyList(),
            remoteArtists = listOf(
                com.example.data.model.RemoteArtistResult(
                    id = "art_angeles",
                    name = "Los Ángeles Azules",
                    browseId = "UCangeles123",
                    providerId = "yt_innertube"
                )
            )
        )
        assertEquals(3, multiArtists.size)
        assertEquals("Los Ángeles Azules", multiArtists.first().name)
        assertTrue(multiArtists.map { it.name }.containsAll(listOf("Los Bunkers", "Los Auténticos Decadentes")))

        val page = com.example.data.model.SearchResultPage(
            query = "los",
            items = listOf(moreLocal[1]),
            providerId = "yt_innertube",
            artistShortcut = multiArtists.firstOrNull(),
            artistShortcuts = multiArtists
        )
        val catalogItems = page.toCatalogItems(RemoteSearchFilter.ALL)
        assertTrue(catalogItems.first() is com.example.data.model.CatalogSearchItem.SectionHeader)
        val artistItems = catalogItems.filterIsInstance<com.example.data.model.CatalogSearchItem.Artist>()
        assertEquals(3, artistItems.size)
        assertEquals("Los Ángeles Azules", artistItems.first().artist.name)
    }

    @Test
    fun `innertube client parses artist search items and full artist profile releases and songs`() {
        val client = com.example.data.source.innertube.YouTubeMusicInnerTubeClient()

        val artistSearchJson = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "musicCardShelfRenderer": {
                                  "title": { "runs": [{ "text": "Imagine Dragons" }] },
                                  "subtitle": { "runs": [{ "text": "Artista · 32 M oyentes mensuales" }] },
                                  "thumbnail": {
                                    "musicThumbnailRenderer": {
                                      "thumbnail": {
                                        "thumbnails": [{ "url": "https://lh3.googleusercontent.com/id_art=w226-h226-l90-rj", "width": 226 }]
                                      }
                                    }
                                  },
                                  "onTap": {
                                    "browseEndpoint": { "browseId": "UCpx_k19S2vUut58P1T_R5rQ" }
                                  }
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val searchCatalog = client.parseMusicSearchCatalog(
            jsonText = artistSearchJson,
            query = "imagine",
            filter = RemoteSearchFilter.ARTISTS
        )
        assertEquals(1, searchCatalog.artists.size)
        assertEquals("Imagine Dragons", searchCatalog.artists.first().name)
        assertEquals("UCpx_k19S2vUut58P1T_R5rQ", searchCatalog.artists.first().browseId)
        assertEquals(
            "https://lh3.googleusercontent.com/id_art=w544-h544-l90-rj",
            searchCatalog.artists.first().artworkUri
        )

        val artistBrowseJson = """
            {
              "header": {
                "musicImmersiveHeaderRenderer": {
                  "title": { "runs": [{ "text": "Imagine Dragons" }] },
                  "thumbnail": {
                    "musicThumbnailRenderer": {
                      "thumbnail": {
                        "thumbnails": [{ "url": "https://lh3.googleusercontent.com/hero=w544-h544-l90-rj", "width": 544 }]
                      }
                    }
                  }
                }
              },
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "musicShelfRenderer": {
                                  "contents": [
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "playlistItemData": { "videoId": "7wtfhZwyrcc" },
                                        "flexColumns": [
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Believer" }] } } },
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Imagine Dragons" }, { "text": " • " }, { "text": "Evolve" }, { "text": " • " }, { "text": "3:24" }] } } }
                                        ]
                                      }
                                    }
                                  ]
                                }
                              },
                              {
                                "musicCarouselShelfRenderer": {
                                  "contents": [
                                    {
                                      "musicTwoRowItemRenderer": {
                                        "title": { "runs": [{ "text": "Mercury - Act 1" }] },
                                        "subtitle": { "runs": [{ "text": "Álbum • 2021" }] },
                                        "navigationEndpoint": {
                                          "browseEndpoint": { "browseId": "MPREb_mercury123" }
                                        },
                                        "thumbnailRenderer": {
                                          "musicThumbnailRenderer": {
                                            "thumbnail": {
                                              "thumbnails": [{ "url": "https://lh3.googleusercontent.com/mercury=w544-h544-l90-rj", "width": 544 }]
                                            }
                                          }
                                        }
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val parsedProfile = client.parseArtistProfile(
            jsonText = artistBrowseJson,
            artistName = "Imagine Dragons",
            browseId = "UCpx_k19S2vUut58P1T_R5rQ"
        )
        assertEquals("Imagine Dragons", parsedProfile.name)
        assertEquals(1, parsedProfile.topSongs.size)
        assertEquals("Believer", parsedProfile.topSongs.first().title)
        assertEquals(1, parsedProfile.releases.size)
        assertEquals("Mercury - Act 1", parsedProfile.releases.first().title)
        assertEquals("MPREb_mercury123", parsedProfile.releases.first().browseId)
    }

    @Test
    fun `navigation bar skin defaults to floating pill, resolves preference ids, and enforces 30s shrink delay`() {
        val defaults = VeyraThemeState()
        assertEquals(com.example.theme.NavBarVisualStyle.FLOATING_PILL, defaults.navBarStyle)
        assertEquals(
            com.example.theme.NavBarVisualStyle.WIREFRAME_CLASSIC,
            com.example.theme.NavBarVisualStyle.fromId("wireframe_classic")
        )
        assertEquals(
            com.example.theme.NavBarVisualStyle.FLOATING_PILL,
            com.example.theme.NavBarVisualStyle.fromId("floating_pill")
        )
        assertEquals(
            com.example.theme.NavBarVisualStyle.FLOATING_PILL,
            com.example.theme.NavBarVisualStyle.fromId(null)
        )
        assertEquals(
            com.example.theme.NavBarVisualStyle.FLOATING_PILL,
            com.example.theme.NavBarVisualStyle.fromId("unknown_skin")
        )
        assertEquals(30_000L, com.example.ui.player.FloatingNavDockController.AUTO_SHRINK_DELAY_MS)
    }

    @Test
    fun `style 3 capsule, mini player skins, previousTrack, and timer countdown resolve accurately`() {
        val defaults = VeyraThemeState()
        assertEquals(
            PlayerVisualStyle.STYLE_THREE_CAPSULE,
            PlayerVisualStyle.fromId("style_three_capsule")
        )
        assertEquals(
            com.example.theme.MiniPlayerVisualStyle.CAPSULE_TRANSPORT,
            defaults.miniPlayerStyle
        )
        assertTrue(defaults.miniPlayerDynamicPalette)
        assertEquals(
            com.example.theme.MiniPlayerVisualStyle.CLASSIC_BAR,
            com.example.theme.MiniPlayerVisualStyle.fromId("classic_bar")
        )
        assertEquals(
            com.example.theme.MiniPlayerVisualStyle.CAPSULE_TRANSPORT,
            com.example.theme.MiniPlayerVisualStyle.fromId("capsule_transport")
        )
        assertEquals(
            com.example.theme.MiniPlayerVisualStyle.CAPSULE_TRANSPORT,
            com.example.theme.MiniPlayerVisualStyle.fromId("unknown_mini")
        )

        val t1 = Track("1", "Uno", "A", "Alb", 1000L, "u1", sourceType = AudioSourceType.LOCAL)
        val t2 = Track("2", "Dos", "A", "Alb", 1000L, "u2", sourceType = AudioSourceType.LOCAL)
        val t3 = Track("3", "Tres", "A", "Alb", 1000L, "u3", sourceType = AudioSourceType.LOCAL)

        val stateStart = PlayerUiState(
            activeQueueTracks = listOf(t1, t2, t3),
            currentQueueIndex = 0,
            currentTrack = t1
        )
        assertEquals(null, stateStart.previousTrack)
        assertEquals(t2, stateStart.nextTrack)

        val stateMid = PlayerUiState(
            activeQueueTracks = listOf(t1, t2, t3),
            currentQueueIndex = 1,
            currentTrack = t2
        )
        assertEquals(t1, stateMid.previousTrack)
        assertEquals(t3, stateMid.nextTrack)

        val stateRepeatFirst = PlayerUiState(
            activeQueueTracks = listOf(t1, t2, t3),
            currentQueueIndex = 0,
            currentTrack = t1,
            playback = PlaybackStateSnapshot(repeatMode = androidx.media3.common.Player.REPEAT_MODE_ALL)
        )
        assertEquals(t3, stateRepeatFirst.previousTrack)

        assertEquals("14:59", com.example.ui.player.PlayerStyle3Controller.formatTimerCountdown(899))
        assertEquals("0:00", com.example.ui.player.PlayerStyle3Controller.formatTimerCountdown(0))
        assertEquals("0:05", com.example.ui.player.PlayerStyle3Controller.formatTimerCountdown(5))

        val (fallbackDark, fallbackLight) =
            com.example.ui.views.ArtworkColorExtractor.extractMiniPlayerPalettes(null as android.graphics.drawable.Drawable?)
        assertEquals(
            com.example.ui.views.ArtworkColorExtractor.DEFAULT_MINI_PALETTE_DARK,
            fallbackDark
        )
        assertEquals(
            com.example.ui.views.ArtworkColorExtractor.DEFAULT_MINI_PALETTE_LIGHT,
            fallbackLight
        )
    }

    @Test
    fun `queue sheet pull down gesture responds cleanly to downward swipes while ignoring taps and upward scroll`() {
        val queueConfig = com.example.ui.views.PullDownConfig(
            touchSlopMultiplier = 0.78f,
            verticalBiasRatio = 1.20f
        )
        val touchSlop = 24

        // Small tap jitter stays below 0.78 * 24 = 18.72px
        assertFalse(
            com.example.ui.views.PullDownGestureLogic.shouldStartPull(
                dy = 12f,
                absDx = 2f,
                touchSlopPx = touchSlop,
                config = queueConfig
            )
        )
        // Responsive downward drag starts dismissing the queue sheet
        assertTrue(
            com.example.ui.views.PullDownGestureLogic.shouldStartPull(
                dy = 22f,
                absDx = 6f,
                touchSlopPx = touchSlop,
                config = queueConfig
            )
        )
        // Upward drag yields immediately so RecyclerView can scroll
        assertTrue(
            com.example.ui.views.PullDownGestureLogic.shouldAbandonPullCandidate(
                dy = -30f,
                absDx = 4f,
                touchSlopPx = touchSlop
            )
        )
        // Moderate downward drag or downward fling closes the queue overlay cleanly
        assertTrue(
            com.example.ui.views.PullDownGestureLogic.shouldCommitCollapse(
                offsetY = 96f,
                velocityY = 700f,
                containerHeightPx = 1500f,
                thresholdDp = 88f,
                maxFraction = 0.22f,
                velocityThreshold = 620f,
                minVelocityDistanceDp = 24f,
                density = 3f
            )
        )
        assertFalse(
            com.example.ui.views.PullDownGestureLogic.shouldCommitCollapse(
                offsetY = 60f,
                velocityY = 120f,
                containerHeightPx = 1500f,
                thresholdDp = 88f,
                maxFraction = 0.22f,
                velocityThreshold = 620f,
                minVelocityDistanceDp = 24f,
                density = 3f
            )
        )
    }

    @Test
    fun `artist profile previews 5 tracks initially, parses songsBrowseId with continuations, and expands all songs cleanly`() {
        val sampleTracks = (1..12).map { i ->
            Track(
                id = "yt_dp_$i",
                title = "Track $i",
                artist = "Daft Punk",
                album = "Discovery",
                durationMs = 210_000L + i * 1_000L,
                uri = "vixy-yt://dp_$i",
                sourceType = AudioSourceType.REMOTE_FREE
            )
        }

        // Initial preview caps displayedTracks at 5 and keeps "Mostrar todo" visible
        val previewState = com.example.ui.player.ArtistProfileUiState(
            artistName = "Daft Punk",
            topTracks = sampleTracks,
            showAllTracks = false,
            hasFetchedAllTracks = false
        )
        assertEquals(5, previewState.displayedTracks.size)
        assertTrue(previewState.shouldShowAllButton)

        // Expanded state exposes all tracks
        val expandedState = previewState.copy(showAllTracks = true, hasFetchedAllTracks = true)
        assertEquals(12, expandedState.displayedTracks.size)
        assertTrue(expandedState.shouldShowAllButton)

        // Small catalog (<= 5) still shows button before fetch (to search full online catalog), then hides if still <= 5
        val smallBeforeFetch = com.example.ui.player.ArtistProfileUiState(
            artistName = "Indie",
            topTracks = sampleTracks.take(4),
            showAllTracks = false,
            hasFetchedAllTracks = false
        )
        assertTrue(smallBeforeFetch.shouldShowAllButton)
        val smallAfterFetch = smallBeforeFetch.copy(hasFetchedAllTracks = true)
        assertFalse(smallAfterFetch.shouldShowAllButton)

        // InnerTube extracts bottomEndpoint songsBrowseId + params from musicShelfRenderer
        val client = YouTubeMusicInnerTubeClient()
        val artistJsonWithMoreSongs = """
            {
              "header": {
                "musicImmersiveHeaderRenderer": {
                  "title": { "runs": [{ "text": "Daft Punk" }] }
                }
              },
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "musicShelfRenderer": {
                                  "title": { "runs": [{ "text": "Canciones" }] },
                                  "bottomEndpoint": {
                                    "browseEndpoint": {
                                      "browseId": "VLOLAK5uy_daftpunk_songs",
                                      "params": "ggMPOAU="
                                    }
                                  },
                                  "contents": [
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "playlistItemData": { "videoId": "FGBhQbmPwH8" },
                                        "flexColumns": [
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "One More Time" }] } } },
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Daft Punk • Discovery • 5:20" }] } } }
                                        ]
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val parsedProfile = client.parseArtistProfile(
            jsonText = artistJsonWithMoreSongs,
            artistName = "Daft Punk",
            browseId = "UC_daft"
        )
        assertEquals("VLOLAK5uy_daftpunk_songs", parsedProfile.songsBrowseId)
        assertEquals("ggMPOAU=", parsedProfile.songsBrowseParams)
        assertEquals(1, parsedProfile.topSongs.size)

        // InnerTube paginated song shelf parses both tracks and nextContinuationData
        val songsShelfJson = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "musicPlaylistShelfRenderer": {
                                  "contents": [
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "playlistItemData": { "videoId": "L93-7vRfxNs" },
                                        "flexColumns": [
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Harder, Better, Faster, Stronger" }] } } },
                                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Daft Punk • Discovery • 3:44" }] } } }
                                        ]
                                      }
                                    }
                                  ],
                                  "continuations": [
                                    { "nextContinuationData": { "continuation": "SONGS_PAGE_2_TOKEN" } }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val (shelfTracks, continuation) = client.parseBrowseTracksWithContinuation(
            jsonText = songsShelfJson,
            defaultArtist = "Daft Punk"
        )
        assertEquals(1, shelfTracks.size)
        assertEquals("Harder, Better, Faster, Stronger", shelfTracks.first().title)
        assertEquals("SONGS_PAGE_2_TOKEN", continuation)

        // Deduplication removes near-identical title/duration duplicates while preserving remixes
        val original = Track("yt_1", "Around the World", "Daft Punk", "Homework", 429_000L, "vixy-yt://1", sourceType = AudioSourceType.REMOTE_FREE)
        val duplicateTitleSameDur = Track("yt_2", "Around The World", "Daft Punk", "Musique Vol. 1", 430_000L, "vixy-yt://2", sourceType = AudioSourceType.REMOTE_FREE)
        val remixVersion = Track("yt_3", "Around the World (Radio Edit)", "Daft Punk", "Singles", 241_000L, "vixy-yt://3", sourceType = AudioSourceType.REMOTE_FREE)
        val deduped = com.example.data.source.ArtistSearchMatcher.deduplicateArtistTracks(
            listOf(original, duplicateTitleSameDur, remixVersion)
        )
        assertEquals(listOf("yt_1", "yt_3"), deduped.map { it.id })
    }

    @Test
    fun `libraryCatalog keeps all 6 categories independent without mixing local files into downloads`() {
        val localCached = Track(
            id = "loc_1",
            title = "Local Song",
            artist = "Local Artist",
            album = "Local Album",
            durationMs = 180_000L,
            uri = "content://media/external/audio/1",
            artworkUri = "content://art/1",
            sourceType = AudioSourceType.LOCAL,
            isCachedOffline = true,
            isFavorite = false
        )
        val remoteDownloaded = Track(
            id = "yt_dl_1",
            title = "Downloaded Stream",
            artist = "Online Artist",
            album = "Remote Album",
            durationMs = 200_000L,
            uri = "vixy-yt://dl_1",
            artworkUri = "https://img/dl_1.jpg",
            sourceType = AudioSourceType.REMOTE_FREE,
            isCachedOffline = true,
            isFavorite = true,
            lastPlayedAtMs = 9_000L,
            playCount = 3
        )
        val remoteStreamOnly = Track(
            id = "yt_stream_1",
            title = "Stream Only",
            artist = "Stream Artist",
            album = "",
            durationMs = 190_000L,
            uri = "vixy-yt://stream_1",
            sourceType = AudioSourceType.REMOTE_FREE,
            isCachedOffline = false,
            isFavorite = false,
            lastPlayedAtMs = 12_000L,
            playCount = 1
        )
        val tracks = listOf(localCached, remoteDownloaded, remoteStreamOnly)
        val playlists = listOf(
            com.example.data.model.UserPlaylist(
                id = "pl_1",
                name = "Gym",
                tracks = listOf(remoteDownloaded),
                createdAtMs = 1_000L,
                updatedAtMs = 2_000L
            )
        )

        val downloads = com.example.ui.player.LibraryCatalog.tracksForCategory(
            com.example.ui.player.LibraryCategoryId.DOWNLOADS,
            tracks
        )
        val local = com.example.ui.player.LibraryCatalog.tracksForCategory(
            com.example.ui.player.LibraryCategoryId.LOCAL,
            tracks
        )
        val favorites = com.example.ui.player.LibraryCatalog.tracksForCategory(
            com.example.ui.player.LibraryCategoryId.FAVORITES,
            tracks
        )
        val recents = com.example.ui.player.LibraryCatalog.tracksForCategory(
            com.example.ui.player.LibraryCategoryId.RECENTS,
            tracks
        )

        // Local tracks never leak into Descargas even if isCachedOffline == true
        assertEquals(listOf("yt_dl_1"), downloads.map { it.id })
        assertEquals(listOf("loc_1"), local.map { it.id })
        // Multi-category membership uses the same track ID without duplication
        assertEquals(listOf("yt_dl_1"), favorites.map { it.id })
        // Recents sorted by lastPlayedAtMs descending
        assertEquals(listOf("yt_stream_1", "yt_dl_1"), recents.map { it.id })

        val summaries = com.example.ui.player.LibraryCatalog.buildCategorySummaries(
            allTracks = tracks,
            userPlaylists = playlists,
            unknownAlbumLabel = "Álbum desconocido"
        ).associateBy { it.id }

        assertEquals(6, summaries.size)
        assertEquals(1, summaries[com.example.ui.player.LibraryCategoryId.DOWNLOADS]?.count)
        assertEquals(1, summaries[com.example.ui.player.LibraryCategoryId.LOCAL]?.count)
        assertEquals(1, summaries[com.example.ui.player.LibraryCategoryId.FAVORITES]?.count)
        assertEquals(1, summaries[com.example.ui.player.LibraryCategoryId.PLAYLISTS]?.count)
        assertEquals(2, summaries[com.example.ui.player.LibraryCategoryId.RECENTS]?.count)
        assertEquals(3, summaries[com.example.ui.player.LibraryCategoryId.ALBUMS]?.count)
        assertEquals(
            "https://img/dl_1.jpg",
            summaries[com.example.ui.player.LibraryCategoryId.PLAYLISTS]?.previewArtworkUri
        )
    }

    @Test
    fun `libraryCatalog groups albums, sorts recents tie-break by playCount, and exposes empty states`() {
        val playedOnceOlder = Track(
            id = "t1",
            title = "Alpha",
            artist = "Artist A",
            album = "Beta Album",
            durationMs = 150_000L,
            uri = "vixy-yt://t1",
            artworkUri = null,
            sourceType = AudioSourceType.REMOTE_FREE,
            lastPlayedAtMs = 5_000L,
            playCount = 2
        )
        val playedTieHigherCount = Track(
            id = "t2",
            title = "Gamma",
            artist = "Artist A",
            album = "Beta Album",
            durationMs = 160_000L,
            uri = "vixy-yt://t2",
            artworkUri = "https://img/beta.jpg",
            sourceType = AudioSourceType.REMOTE_FREE,
            lastPlayedAtMs = 5_000L,
            playCount = 7
        )
        val noAlbumTrack = Track(
            id = "t3",
            title = "Untitled",
            artist = "Artist B",
            album = "   ",
            durationMs = 170_000L,
            uri = "content://media/3",
            sourceType = AudioSourceType.LOCAL
        )

        val recents = com.example.ui.player.LibraryCatalog.tracksForCategory(
            com.example.ui.player.LibraryCategoryId.RECENTS,
            listOf(playedOnceOlder, playedTieHigherCount, noAlbumTrack)
        )
        assertEquals(listOf("t2", "t1"), recents.map { it.id })

        val albums = com.example.ui.player.LibraryCatalog.albumGroups(
            allTracks = listOf(playedOnceOlder, playedTieHigherCount, noAlbumTrack),
            unknownAlbumLabel = "Álbum desconocido"
        )
        assertEquals(2, albums.size)
        val betaAlbum = albums.first { it.title == "Beta Album" }
        assertEquals(2, betaAlbum.tracks.size)
        assertEquals("https://img/beta.jpg", betaAlbum.artworkUri)
        assertTrue(albums.any { it.title == "Álbum desconocido" && it.tracks.size == 1 })

        val emptySummaries = com.example.ui.player.LibraryCatalog.buildCategorySummaries(
            allTracks = emptyList(),
            userPlaylists = emptyList()
        )
        assertEquals(6, emptySummaries.size)
        assertTrue(emptySummaries.all { it.isEmpty && it.count == 0 })
    }

    @Test
    fun `audioQualitySelector maps LOW, STANDARD, and HIGH to 160 kbps Opus cap with automatic fallbacks`() {
        val lowOpus = ResolvedAudioStream("yt_q", "https://cdn/low.opus", "OPUS", 48, 48000)
        val medOpus = ResolvedAudioStream("yt_q", "https://cdn/med.opus", "OPUS", 70, 48000)
        val stdM4a = ResolvedAudioStream("yt_q", "https://cdn/std.m4a", "M4A", 128, 44100)
        val highOpus = ResolvedAudioStream("yt_q", "https://cdn/high.opus", "OPUS", 160, 48000)
        val fullList = listOf(lowOpus, medOpus, stdM4a, highOpus)

        assertEquals(
            highOpus.streamUrl,
            com.example.data.source.AudioQualitySelector.selectBestStream(
                fullList,
                com.example.data.preferences.AudioQualityTier.HIGH
            )?.streamUrl
        )
        assertEquals(
            stdM4a.streamUrl,
            com.example.data.source.AudioQualitySelector.selectBestStream(
                fullList,
                com.example.data.preferences.AudioQualityTier.STANDARD
            )?.streamUrl
        )
        assertEquals(
            lowOpus.streamUrl,
            com.example.data.source.AudioQualitySelector.selectBestStream(
                fullList,
                com.example.data.preferences.AudioQualityTier.LOW
            )?.streamUrl
        )

        // Fallback when song lacks 160 kbps: HIGH takes highest available (128 M4A)
        val limitedList = listOf(lowOpus, stdM4a)
        assertEquals(
            stdM4a.streamUrl,
            com.example.data.source.AudioQualitySelector.selectBestStream(
                limitedList,
                com.example.data.preferences.AudioQualityTier.HIGH
            )?.streamUrl
        )

        // Fallback when song lacks ~128 kbps: STANDARD selects intermediate midpoint
        val gappedList = listOf(lowOpus, medOpus, highOpus)
        assertEquals(
            medOpus.streamUrl,
            com.example.data.source.AudioQualitySelector.selectBestStream(
                gappedList,
                com.example.data.preferences.AudioQualityTier.STANDARD
            )?.streamUrl
        )

        // Single stream fallback never fails across all 3 tiers
        val singleOnly = listOf(ResolvedAudioStream("yt_q", "https://cdn/only.m4a", "M4A", 96, 44100))
        com.example.data.preferences.AudioQualityTier.entries.forEach { tier ->
            assertEquals(
                "https://cdn/only.m4a",
                com.example.data.source.AudioQualitySelector.selectBestStream(singleOnly, tier)?.streamUrl
            )
        }

        // Opus wins tie-break at equal bitrate
        val stdOpus = ResolvedAudioStream("yt_q", "https://cdn/std.opus", "OPUS", 128, 48000)
        assertEquals(
            stdOpus.streamUrl,
            com.example.data.source.AudioQualitySelector.selectBestStream(
                listOf(stdM4a, stdOpus),
                com.example.data.preferences.AudioQualityTier.STANDARD
            )?.streamUrl
        )
    }

    @Test
    fun `youtubeOpenSourceProvider reuses extracted candidate pool across quality hot-swaps without re-extracting`() {
        var extractionCount = 0
        var activeTier = com.example.data.preferences.AudioQualityTier.HIGH

        val candidates = listOf(
            ResolvedAudioStream("yt_swap", "https://cdn/48.opus", "OPUS", 48, 48000),
            ResolvedAudioStream("yt_swap", "https://cdn/128.m4a", "M4A", 128, 44100),
            ResolvedAudioStream("yt_swap", "https://cdn/160.opus", "OPUS", 160, 48000)
        )

        val stubResolver = object : AudioStreamResolver {
            override fun resolveStream(
                videoId: String,
                trackId: String,
                excludedUrls: Set<String>
            ): ResolvedAudioStream = candidates.last()

            override fun resolveStreamWithCandidates(
                videoId: String,
                trackId: String,
                excludedUrls: Set<String>,
                qualityTier: com.example.data.preferences.AudioQualityTier
            ): com.example.data.source.innertube.StreamResolutionResult {
                extractionCount++
                val chosen = com.example.data.source.AudioQualitySelector.selectBestStream(
                    candidates = candidates,
                    tier = qualityTier,
                    excludedUrls = excludedUrls
                ) ?: candidates.first()
                return com.example.data.source.innertube.StreamResolutionResult(
                    selectedStream = chosen,
                    allCandidates = candidates
                )
            }
        }

        val provider = YoutubeOpenSourceProvider(
            newPipeClient = NewPipeCatalogClient(streamResolver = stubResolver),
            qualityProvider = { activeTier }
        )

        // First resolution extracts once and selects HIGH (160 kbps Opus)
        val first = provider.resolveStreamBlocking("vixy-yt://swapVideo1")
        assertEquals(160, first.bitrateKbps)
        assertEquals("OPUS", first.codec)
        assertEquals(1, extractionCount)

        // Hot-swapping to STANDARD and LOW reuses in-memory candidates with zero re-extraction
        activeTier = com.example.data.preferences.AudioQualityTier.STANDARD
        val second = provider.resolveStreamBlocking("vixy-yt://swapVideo1")
        assertEquals(128, second.bitrateKbps)
        assertEquals("M4A", second.codec)
        assertEquals(1, extractionCount)

        activeTier = com.example.data.preferences.AudioQualityTier.LOW
        val third = provider.resolveStreamBlocking("vixy-yt://swapVideo1")
        assertEquals(48, third.bitrateKbps)
        assertEquals("OPUS", third.codec)
        assertEquals(1, extractionCount)
    }

    @Test
    fun `vixyAudioFocusController handles call transient pause, notification smooth ducking, and user pause cleanly`() {
        var focusRequestResult = android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var abandonCount = 0
        var lastRampFrom: Float? = null
        var lastRampTo: Float? = null

        class FakeTarget : com.example.playback.AudioFocusTarget {
            override var isPlaying: Boolean = false
            override var playWhenReady: Boolean = false
            private var currentVolume: Float = 1.0f
            override val volume: Float get() = currentVolume
            var playCalls = 0
            var pauseCalls = 0
            override fun play() {
                playCalls++
                isPlaying = true
                playWhenReady = true
            }
            override fun pause() {
                pauseCalls++
                isPlaying = false
                playWhenReady = false
            }
            override fun setVolume(volume: Float) {
                currentVolume = volume
            }
        }

        val target = FakeTarget()
        val platform = object : com.example.playback.AudioFocusPlatform {
            override fun requestAudioFocus(listener: android.media.AudioManager.OnAudioFocusChangeListener): Int =
                focusRequestResult

            override fun abandonAudioFocus(listener: android.media.AudioManager.OnAudioFocusChangeListener) {
                abandonCount++
            }

            override fun animateVolume(
                from: Float,
                to: Float,
                durationMs: Long,
                onUpdate: (Float) -> Unit
            ) {
                lastRampFrom = from
                lastRampTo = to
                onUpdate(to)
            }

            override fun cancelVolumeAnimation() = Unit
        }

        val controller = com.example.playback.VixyAudioFocusController(target, platform)

        // 1. Start playback -> focus granted
        target.play()
        assertTrue(controller.onPlaybackRequested())
        assertTrue(controller.hasAudioFocus)
        assertEquals(1.0f, target.volume, 0.01f)

        // 2. Notification arrives -> smooth duck down without pausing, then restore on GAIN
        controller.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertTrue(controller.isDucked)
        assertTrue(target.isPlaying)
        assertEquals(1.0f, lastRampFrom ?: -1f, 0.01f)
        assertEquals(com.example.playback.VixyAudioFocusController.DUCK_VOLUME, target.volume, 0.01f)

        controller.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(controller.isDucked)
        assertEquals(1.0f, target.volume, 0.01f)
        assertEquals(1.0f, lastRampTo ?: -1f, 0.01f)

        // 3. Incoming call -> pauses playback and resumes when call ends
        controller.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(target.isPlaying)
        assertTrue(controller.resumeOnFocusGain)

        controller.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(target.isPlaying)
        assertFalse(controller.resumeOnFocusGain)

        // 4. User manually pauses during a transient loss -> does NOT auto-resume on GAIN
        controller.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(controller.resumeOnFocusGain)
        controller.onPlaybackPausedOrEnded()
        assertFalse(controller.resumeOnFocusGain)
        controller.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(target.isPlaying)

        // 5. Competing app permanent focus loss -> pauses and abandons focus without auto-resume
        target.play()
        assertTrue(controller.onPlaybackRequested())
        controller.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(target.isPlaying)
        assertFalse(controller.hasAudioFocus)
        assertTrue(abandonCount >= 1)

        // 6. Delayed focus while phone call is ongoing -> stays paused until GAIN arrives
        focusRequestResult = android.media.AudioManager.AUDIOFOCUS_REQUEST_DELAYED
        target.play()
        assertFalse(controller.onPlaybackRequested())
        assertFalse(target.isPlaying)
        assertTrue(controller.resumeOnFocusGain)

        controller.onAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(target.isPlaying)
        assertFalse(controller.resumeOnFocusGain)
    }

    @Test
    fun `buildPureOnlineSearchState excludes local tracks and produces strictly online results`() {
        val localTrack = Track(
            id = "loc_daft_1",
            title = "Get Lucky (Local MP3)",
            artist = "Daft Punk",
            album = "Downloads",
            durationMs = 240_000L,
            uri = "content://media/external/audio/99",
            sourceType = AudioSourceType.LOCAL,
            providerId = "local_mediastore",
            isCachedOffline = true
        )
        val onlineTrack = Track(
            id = "yt_daft_1",
            title = "Instant Crush",
            artist = "Daft Punk",
            album = "Random Access Memories",
            durationMs = 337_000L,
            uri = "vixy-yt://a5uQMwRMHcs",
            sourceType = AudioSourceType.REMOTE_FREE,
            providerId = YoutubeOpenSourceProvider.PROVIDER_ID,
            isCachedOffline = false
        )
        val catalog = com.example.data.model.CatalogSearchResult(
            query = "Daft Punk",
            filter = RemoteSearchFilter.ALL,
            songs = listOf(localTrack, onlineTrack),
            artists = listOf(
                com.example.data.model.RemoteArtistResult(
                    id = "art_daft",
                    browseId = "UC_daft",
                    name = "Daft Punk",
                    subtitle = "Artista",
                    providerId = YoutubeOpenSourceProvider.PROVIDER_ID
                )
            ),
            providerId = YoutubeOpenSourceProvider.PROVIDER_ID
        )

        val state = com.example.data.repository.TrackRepository.buildPureOnlineSearchState(
            query = "Daft Punk",
            filter = RemoteSearchFilter.ALL,
            pageToken = null,
            catalog = catalog
        )
        assertTrue(state is com.example.data.model.RemoteLoadState.Success)
        val page = (state as com.example.data.model.RemoteLoadState.Success).data
        assertEquals(listOf("yt_daft_1"), page.items.map { it.id })
        assertTrue(page.items.none { it.sourceType == AudioSourceType.LOCAL })
        assertTrue(
            page.artistShortcuts.all {
                it.origin == com.example.data.model.ArtistOriginKind.ONLINE
            }
        )
    }

    @Test
    fun `style 4 technical skin resolves enum, formats codec pill, and computes morph interpolation accurately`() {
        assertEquals(
            PlayerVisualStyle.STYLE_FOUR_TECHNICAL,
            PlayerVisualStyle.fromId("style_four_technical")
        )

        val opusTrack = Track(
            id = "yt_op1",
            title = "blud (Slowed)",
            artist = "raen",
            album = "Single",
            durationMs = 132_000L,
            uri = "vixy-yt://op1",
            sourceType = AudioSourceType.REMOTE_FREE,
            codec = "opus",
            bitrateKbps = 132
        )
        assertEquals(
            "Opus · 132 kbps",
            com.example.ui.player.PlayerStyle4Controller.formatStyle4CodecSpec(opusTrack)
        )
        assertEquals(
            "FLAC",
            com.example.ui.player.PlayerStyle4Controller.formatStyle4CodecSpec(
                opusTrack.copy(codec = "flac", bitrateKbps = null)
            )
        )
        assertEquals(
            "AUDIO",
            com.example.ui.player.PlayerStyle4Controller.formatStyle4CodecSpec(null)
        )

        assertEquals(
            1f,
            com.example.ui.player.PlayerStyle4Controller.computeStyle4ControlsFadeAlpha(0f),
            0.001f
        )
        assertEquals(
            0f,
            com.example.ui.player.PlayerStyle4Controller.computeStyle4ControlsFadeAlpha(0.5f),
            0.001f
        )
        assertEquals(
            1f,
            com.example.ui.player.PlayerStyle4Controller.computeStyle4OverlayAlpha(0.70f),
            0.001f
        )
        assertEquals(
            0f,
            com.example.ui.player.PlayerStyle4Controller.computeStyle4OverlayAlpha(1f),
            0.001f
        )
        assertEquals(
            11f,
            com.example.ui.player.PlayerStyle4Controller.lerp(0f, 22f, 0.5f),
            0.001f
        )
    }

    @Test
    fun `pill progress style, pause-gated rewind, sweep lyric fraction, and style4 button fallback work cleanly`() {
        assertEquals(ProgressVisualStyle.PILL_CAPSULE, ProgressVisualStyle.fromId("pill_capsule"))
        assertEquals("Pastilla", ProgressVisualStyle.PILL_CAPSULE.labelEs)

        assertFalse(com.example.playback.PlaybackController.shouldAllowRewindOrPrevious(isPlaying = true))
        assertTrue(com.example.playback.PlaybackController.shouldAllowRewindOrPrevious(isPlaying = false))

        assertEquals(
            com.example.ui.views.ArtworkColorExtractor.DEFAULT_STYLE4_PLAY_BUTTON_COLOR,
            com.example.ui.views.ArtworkColorExtractor.extractStyle4PlayButtonColor(null)
        )
        assertEquals(
            com.example.ui.views.ArtworkColorExtractor.DEFAULT_STYLE4_PLAY_BUTTON_COLOR,
            com.example.ui.views.ArtworkColorExtractor.extractStyle4PlayButtonColor(
                com.example.ui.views.ArtworkColorExtractor.DEFAULT_PALETTE
            )
        )

        val lines = listOf(
            SyncedLyricLine(10_000L, "Tiene lo suyo y le va bien"),
            SyncedLyricLine(12_000L, "Pero de noche conmigo")
        )
        assertEquals(
            0f,
            com.example.ui.player.PlayerStyle4Controller.computeLineSweepFraction(lines, -1, 5_000L),
            0.001f
        )
        val midFrac = com.example.ui.player.PlayerStyle4Controller.computeLineSweepFraction(lines, 0, 10_940L)
        assertEquals(0.5f, midFrac, 0.02f)
        val endFrac = com.example.ui.player.PlayerStyle4Controller.computeLineSweepFraction(lines, 0, 11_950L)
        assertEquals(1f, endFrac, 0.001f)
    }

    @Test
    fun `harmonia fft analyzer accurately separates bass mid treble and silence`() {
        val sampleRate = 44100
        val n = com.example.playback.VixyAudioSpectrumEngine.FFT_SIZE

        fun sineWave(freqHz: Double): FloatArray = FloatArray(n) { i ->
            kotlin.math.sin(2.0 * kotlin.math.PI * freqHz * i / sampleRate.toDouble()).toFloat()
        }

        val silence = com.example.playback.VixyAudioSpectrumEngine.analyzePcmFrame(FloatArray(n), sampleRate)
        assertEquals(0f, silence.bass, 0.001f)
        assertEquals(0f, silence.mid, 0.001f)
        assertEquals(0f, silence.treble, 0.001f)
        assertTrue(silence.bands.all { it == 0f })

        val bassAnalysis = com.example.playback.VixyAudioSpectrumEngine.analyzePcmFrame(sineWave(180.0), sampleRate)
        assertTrue("Expected dominant bass (${bassAnalysis.bass}) > mid (${bassAnalysis.mid})", bassAnalysis.bass > bassAnalysis.mid)
        assertTrue("Expected dominant bass (${bassAnalysis.bass}) > treble (${bassAnalysis.treble})", bassAnalysis.bass > bassAnalysis.treble)

        val midAnalysis = com.example.playback.VixyAudioSpectrumEngine.analyzePcmFrame(sineWave(1000.0), sampleRate)
        assertTrue("Expected dominant mid (${midAnalysis.mid}) > bass (${midAnalysis.bass})", midAnalysis.mid > midAnalysis.bass)
        assertTrue("Expected dominant mid (${midAnalysis.mid}) > treble (${midAnalysis.treble})", midAnalysis.mid > midAnalysis.treble)

        val trebleAnalysis = com.example.playback.VixyAudioSpectrumEngine.analyzePcmFrame(sineWave(8000.0), sampleRate)
        assertTrue("Expected dominant treble (${trebleAnalysis.treble}) > bass (${trebleAnalysis.bass})", trebleAnalysis.treble > trebleAnalysis.bass)
        assertTrue("Expected dominant treble (${trebleAnalysis.treble}) > mid (${trebleAnalysis.mid})", trebleAnalysis.treble > trebleAnalysis.mid)
    }

    @Test
    fun `style 5 harmonia config, orientation hysteresis, and simple adaptive fallbacks behave deterministically`() {
        assertEquals(
            PlayerVisualStyle.STYLE_FIVE_HARMONIA,
            PlayerVisualStyle.fromId("style_five_harmonia")
        )
        assertEquals(
            com.example.theme.HarmoniaVisualizerStyle.ARMONIA,
            com.example.theme.HarmoniaVisualizerStyle.fromId("armonia")
        )
        assertEquals(
            com.example.theme.HarmoniaVisualizerStyle.REBOTE,
            com.example.theme.HarmoniaVisualizerStyle.fromId("unknown_style")
        )
        assertEquals(
            com.example.theme.HarmoniaVisualizerStyle.FLUJO,
            com.example.theme.HarmoniaVisualizerStyle.fromId("flujo")
        )

        val defaults = VeyraThemeState()
        assertTrue(defaults.harmoniaVisualizerEnabled)
        assertEquals(com.example.theme.HarmoniaVisualizerStyle.REBOTE, defaults.harmoniaVisualizerStyle)
        assertTrue(defaults.harmoniaLyricsAutoScroll)

        assertEquals(
            com.example.ui.views.OrientationTiltDetector.TiltZone.LANDSCAPE,
            com.example.ui.views.OrientationTiltDetector.classifyAngle(90)
        )
        assertEquals(
            com.example.ui.views.OrientationTiltDetector.TiltZone.LANDSCAPE,
            com.example.ui.views.OrientationTiltDetector.classifyAngle(270)
        )
        assertEquals(
            com.example.ui.views.OrientationTiltDetector.TiltZone.PORTRAIT,
            com.example.ui.views.OrientationTiltDetector.classifyAngle(0)
        )
        assertEquals(
            com.example.ui.views.OrientationTiltDetector.TiltZone.NEUTRAL,
            com.example.ui.views.OrientationTiltDetector.classifyAngle(45)
        )
        // Deadband hysteresis preserves latched state inside neutral zone & unknown angle
        assertTrue(com.example.ui.views.OrientationTiltDetector.updateLandscapeLatch(true, 45))
        assertFalse(com.example.ui.views.OrientationTiltDetector.updateLandscapeLatch(false, 45))
        assertTrue(com.example.ui.views.OrientationTiltDetector.updateLandscapeLatch(true, -1))
        assertFalse(com.example.ui.views.OrientationTiltDetector.updateLandscapeLatch(true, 180))

        assertEquals(
            com.example.ui.views.ArtworkColorExtractor.DEFAULT_HARMONIA_THEME,
            com.example.ui.views.ArtworkColorExtractor.extractSimpleAdaptiveTheme(null, isAmbientMode = false)
        )
        assertEquals(
            com.example.ui.views.ArtworkColorExtractor.DEFAULT_AMBIENT_THEME,
            com.example.ui.views.ArtworkColorExtractor.extractSimpleAdaptiveTheme(null, isAmbientMode = true)
        )
    }

    @Test
    fun `open metadata, audio scorer, and cascading resolver select best source with fallback`() =
        kotlinx.coroutines.runBlocking {
            val apiService = object : com.vixy.metadata.open.OpenCatalogApiService {
                override suspend fun search(
                    query: String,
                    limit: Int
                ): List<com.vixy.metadata.open.OpenTrackMetadataDto> = listOf(
                    com.vixy.metadata.open.OpenTrackMetadataDto(
                        id = "dz_abc123",
                        rawId = "abc123",
                        source = com.vixy.metadata.open.OpenCatalogSource.DEEZER,
                        title = "Instant Crush (Official Audio)",
                        artist = "Daft Punk",
                        album = "Random Access Memories",
                        durationMs = 337_000L,
                        artworkUrl = "https://e-cdns-images.dzcdn.net/images/cover/1000x1000.jpg",
                        isrc = "USQX91300108"
                    )
                )
            }
            val openProvider = com.vixy.metadata.open.OpenMetadataProvider(apiService)
            val tracks = openProvider.searchTracks("Instant Crush Daft Punk")
            assertEquals(1, tracks.size)
            val track = tracks.first()
            assertEquals("dz_abc123", track.id)
            assertEquals("Instant Crush", track.title)
            assertEquals("Daft Punk", track.artist)
            assertEquals("https://e-cdns-images.dzcdn.net/images/cover/1000x1000.jpg", track.artworkUrl)
            assertEquals("USQX91300108", track.isrc)
            val registry = com.vixy.audio.player.VixyTrackRegistry()
            registry.put(track)
            assertEquals(track, registry.get("dz_abc123"))
            assertEquals("vixy-track", com.vixy.audio.player.VixyMediaItemMapper.SCHEME_VIXY_TRACK)

            val candidates = listOf(
                com.vixy.core.model.AudioStreamCandidate(
                    title = "Instant Crush (Slowed + Reverb)",
                    uploader = "Random Channel",
                    durationMs = 337_000L,
                    streamUrl = "https://cdn/slowed.opus",
                    bitrateKbps = 160,
                    codec = "opus"
                ),
                com.vixy.core.model.AudioStreamCandidate(
                    title = "Instant Crush",
                    uploader = "Daft Punk - Topic",
                    durationMs = 350_000L, // > 5s difference -> excluded
                    streamUrl = "https://cdn/toolong.flac",
                    bitrateKbps = 900,
                    codec = "flac",
                    isLossless = true
                ),
                com.vixy.core.model.AudioStreamCandidate(
                    title = "Instant Crush",
                    uploader = "Daft Punk - Topic",
                    durationMs = 337_200L,
                    streamUrl = "https://cdn/good.opus",
                    bitrateKbps = 160,
                    codec = "opus"
                )
            )
            val chosen = com.vixy.audio.scoring.AudioScorer.selectBestStream(track, candidates)
            assertEquals("https://cdn/good.opus", chosen?.streamUrl)

            // 1) Local resolver wins when available
            val localWins = com.vixy.audio.resolver.CascadingAudioResolver(
                localResolver = com.vixy.audio.resolver.LocalLibraryResolver { "content://media/1.flac" },
                highQualityResolver = { error("Should not call high quality when local exists") },
                opusFallbackResolver = { error("Should not call opus fallback when local exists") }
            ).resolveForTrack(track)
            assertTrue(localWins is com.vixy.core.model.ResolvedAudio.Ready)
            assertEquals("Local FLAC", (localWins as com.vixy.core.model.ResolvedAudio.Ready).qualityLabel)
            assertTrue(localWins.isLossless)

            // 2) Falls back to Opus when high-quality resolver fails/returns null
            val fallbackWins = com.vixy.audio.resolver.CascadingAudioResolver(
                localResolver = com.vixy.audio.resolver.LocalLibraryResolver { null },
                highQualityResolver = { throw IllegalStateException("Lossless upstream timeout") },
                opusFallbackResolver = com.vixy.audio.resolver.ScoredStreamResolver("Opus", false) { candidates }
            ).resolveForTrack(track)
            assertTrue(fallbackWins is com.vixy.core.model.ResolvedAudio.Ready)
            assertEquals("https://cdn/good.opus", (fallbackWins as com.vixy.core.model.ResolvedAudio.Ready).uriOrUrl)
            assertEquals("Opus 160k (Opus)", fallbackWins.qualityLabel)

            // 3) Returns Unavailable when all tiers fail
            val unavailable = com.vixy.audio.resolver.CascadingAudioResolver(
                localResolver = { null },
                highQualityResolver = { null },
                opusFallbackResolver = { null }
            ).resolveForTrack(track)
            assertTrue(unavailable is com.vixy.core.model.ResolvedAudio.Unavailable)
        }

    @Test
    fun `vixy media3 connector cache, registry, and bridge helpers preserve state cleanly`() {
        var nowMs = 1_000L
        val cache = com.vixy.audio.player.ResolvedAudioMemoryCache(
            streamTtlMs = 5_000L,
            clockMs = { nowMs }
        )
        val remoteReady = com.vixy.core.model.ResolvedAudio.Ready(
            uriOrUrl = "https://cdn.vixy.audio/stream.opus",
            qualityLabel = "OPUS 160k",
            isLossless = false,
            headers = mapOf("Authorization" to "Bearer token")
        )
        cache.put("t1", remoteReady)
        assertEquals(remoteReady, cache.getValid("t1"))
        nowMs = 6_001L
        assertEquals(null, cache.getValid("t1"))

        val localReady = com.vixy.core.model.ResolvedAudio.Ready(
            uriOrUrl = "content://media/external/audio/media/99",
            qualityLabel = "Local",
            isLossless = false
        )
        cache.put("t_local", localReady)
        nowMs = 999_999_999L
        assertEquals(localReady, cache.getValid("t_local"))

        val registry = com.vixy.audio.player.VixyTrackRegistry(maxEntries = 32)
        val legacyTrack = Track(
            id = "yt_123",
            title = "Veridis Quo",
            artist = "Daft Punk",
            album = "Discovery",
            durationMs = 345_000L,
            uri = "vixy-yt://123",
            artworkUri = "https://img/veridis.jpg",
            sourceType = AudioSourceType.REMOTE_FREE,
            isCachedOffline = true
        )
        val vixyTrack = with(com.example.playback.VixyModularBridge.Companion) {
            legacyTrack.toVixyTrack()
        }
        assertEquals(com.vixy.core.model.AudioSourceType.DOWNLOADED, vixyTrack.sourceType)
        registry.put(vixyTrack)
        assertEquals(vixyTrack, registry.get("yt_123"))

        assertTrue(
            com.vixy.audio.player.CascadingResolvingDataSource.isRetryableStreamFailure(
                java.net.SocketTimeoutException("timeout")
            )
        )
        assertFalse(
            com.vixy.audio.player.CascadingResolvingDataSource.isRetryableStreamFailure(
                IllegalArgumentException("bad arg")
            )
        )
    }

    @Test
    fun `codec detector evaluates explicit tokens, mimeTypes, urls, unknown debug raw hint, and all candidates`() {
        // Explicit codecs & MIME codec parameters
        assertEquals("AAC", com.vixy.audio.codec.CodecDetector.detect(explicitCodec = "mp4a.40.2").canonicalName)
        assertEquals("Opus", com.vixy.audio.codec.CodecDetector.detect(mimeType = "audio/webm; codecs=\"opus\"").canonicalName)
        assertEquals("AAC", com.vixy.audio.codec.CodecDetector.detect(mimeType = "audio/mp4").canonicalName)
        assertEquals("FLAC", com.vixy.audio.codec.CodecDetector.detect(mimeType = "audio/flac").canonicalName)
        assertTrue(com.vixy.audio.codec.CodecDetector.detect(mimeType = "audio/flac").isLossless)
        assertEquals("MP3", com.vixy.audio.codec.CodecDetector.detect(mimeType = "audio/mpeg").canonicalName)

        // URL extension and query mime inspection
        assertEquals(
            "Opus",
            com.vixy.audio.codec.CodecDetector.detect(urlOrExtension = "https://rr1.example.com/videoplayback?mime=audio%2Fwebm").canonicalName
        )
        assertEquals(
            "AAC",
            com.vixy.audio.codec.CodecDetector.detect(urlOrExtension = "https://cdn.example.com/track/song.m4a").canonicalName
        )

        // Unknown codec must NEVER lie as AAC: expose raw value in debug mode, UNKNOWN otherwise
        val unknownDebug = com.vixy.audio.codec.CodecDetector.detect(
            explicitCodec = "atrac9",
            mimeType = "audio/x-sony-atrac9",
            isDebug = true
        )
        assertFalse(unknownDebug.isKnown)
        assertEquals("atrac9", unknownDebug.canonicalName)
        assertEquals("atrac9", unknownDebug.rawHint)

        val unknownRelease = com.vixy.audio.codec.CodecDetector.detect(
            explicitCodec = "atrac9",
            isDebug = false
        )
        assertFalse(unknownRelease.isKnown)
        assertEquals("UNKNOWN", unknownRelease.canonicalName)
        assertEquals("atrac9", unknownRelease.rawHint)

        // evaluateCandidates inspects ALL candidates instead of blindly taking first()
        val rawCandidates = listOf(
            com.vixy.core.model.AudioStreamCandidate(
                title = "Track",
                uploader = "Topic",
                durationMs = 200_000L,
                streamUrl = "https://cdn.example.com/a.m4a",
                bitrateKbps = 128,
                codec = "audio",
                mimeType = "audio/mp4"
            ),
            com.vixy.core.model.AudioStreamCandidate(
                title = "Track",
                uploader = "Topic",
                durationMs = 200_000L,
                streamUrl = "https://cdn.example.com/b.flac",
                bitrateKbps = 960,
                codec = "",
                mimeType = "audio/flac"
            )
        )
        val evaluated = com.vixy.audio.codec.CodecDetector.evaluateCandidates(rawCandidates, isDebug = true)
        assertEquals(2, evaluated.size)
        assertEquals("AAC", evaluated[0].codec)
        assertFalse(evaluated[0].isLossless)
        assertEquals("FLAC", evaluated[1].codec)
        assertTrue(evaluated[1].isLossless)
    }

    @Test
    fun `dsp config enforces normalizer before enhancer and safe headroom across all presets`() {
        assertEquals(8, com.vixy.audio.dsp.VixyDspPreset.entries.size)
        assertEquals(com.vixy.audio.dsp.VixyDspPreset.NEUTRO, com.vixy.audio.dsp.VixyDspPreset.fromKey(null))
        assertEquals(com.vixy.audio.dsp.VixyDspPreset.CLARIDAD, com.vixy.audio.dsp.VixyDspPreset.fromKey("claridad"))
        assertEquals(com.vixy.audio.dsp.VixyDspPreset.ROCK, com.vixy.audio.dsp.VixyDspPreset.fromKey("rock"))
        assertEquals(com.vixy.audio.dsp.VixyDspPreset.CUSTOM, com.vixy.audio.dsp.VixyDspPreset.fromKey("personalizado"))

        com.vixy.audio.dsp.VixyDspPreset.entries.forEach { preset ->
            val config = com.vixy.audio.dsp.AudioDspConfig(
                preset = preset,
                normalizerEnabled = true,
                enhancerEnabled = true,
                bassBoostEnabled = false
            )
            assertEquals(
                listOf(com.vixy.audio.dsp.DspStage.NORMALIZER, com.vixy.audio.dsp.DspStage.ENHANCER),
                config.stageOrder
            )
            val chain = config.resolveChain()
            assertEquals(
                listOf(com.vixy.audio.dsp.DspStage.NORMALIZER, com.vixy.audio.dsp.DspStage.ENHANCER),
                chain.orderedStages
            )
            assertTrue("Normalizer must stay active before Enhancer", chain.normalizer.enabled)
            assertTrue("Limiter ceiling must protect against clipping", chain.peakCeilingDb <= -1.2f)
            assertTrue(
                "Band gains must stay bounded to avoid saturation",
                chain.enhancer.bandGainsDb.all { it in -4.5f..4.5f }
            )
        }

        // Neutral preset disables tonal coloration even if enhancer toggle is true
        val neutralChain = com.vixy.audio.dsp.AudioDspConfig(
            preset = com.vixy.audio.dsp.VixyDspPreset.NEUTRO,
            normalizerEnabled = true,
            enhancerEnabled = true
        ).resolveChain()
        assertFalse(neutralChain.enhancer.enabled)
        assertTrue(neutralChain.enhancer.bandGainsDb.all { it == 0f })
    }

    @Test
    fun `deezer and musicbrainz parsers and track source origin helpers classify open catalog vs youtube accurately`() {
        val deezerJson = """
            {
              "data": [
                {
                  "id": 3135556,
                  "title": "Starlight (Remastered 2021)",
                  "duration": 240,
                  "artist": { "name": "Muse" },
                  "album": {
                    "title": "Black Holes and Revelations",
                    "cover_medium": "https://cdn/250.jpg",
                    "cover_big": "https://cdn/500.jpg",
                    "cover_xl": "https://cdn/1000.jpg"
                  }
                }
              ]
            }
        """.trimIndent()
        val mbJson = """
            {
              "recordings": [
                {
                  "id": "mbid-rec-99",
                  "title": "Starlight",
                  "length": 240000,
                  "artist-credit": [{ "name": "Muse", "artist": { "name": "Muse" } }],
                  "isrcs": ["GBAHT0600014"],
                  "releases": [{ "id": "rel-mbid-42", "title": "Black Holes and Revelations" }]
                }
              ]
            }
        """.trimIndent()
        val service = com.vixy.metadata.open.DeezerMusicBrainzApiService(okhttp3.OkHttpClient())
        val parsedDeezer = service.parseDeezerSearchResponse(deezerJson)
        assertEquals(1, parsedDeezer.size)
        assertEquals("dz_3135556", parsedDeezer[0].id)
        assertEquals(240_000L, parsedDeezer[0].durationMs)
        assertEquals("https://cdn/1000.jpg", parsedDeezer[0].artworkUrl)

        val parsedMb = service.parseMusicBrainzSearchResponse(mbJson)
        assertEquals(1, parsedMb.size)
        assertEquals("mb_mbid-rec-99", parsedMb[0].id)
        assertEquals("GBAHT0600014", parsedMb[0].isrc)
        assertEquals(
            "https://coverartarchive.org/release/rel-mbid-42/front-500",
            parsedMb[0].artworkUrl
        )

        val deezerTrack = Track(
            id = "dz_3135556",
            title = "Starlight",
            artist = "Muse",
            album = "Black Holes and Revelations",
            durationMs = 240_000L,
            uri = "vixy-track://track/dz_3135556",
            sourceType = AudioSourceType.REMOTE_FREE,
            providerId = Track.PROVIDER_OPEN_METADATA
        )
        assertTrue(deezerTrack.isLazyResolvable())
        assertTrue(deezerTrack.isOpenCatalogOrigin())
        assertFalse(deezerTrack.isYoutubeOrigin())

        val youtubeTrack = Track(
            id = "yt_abc123",
            title = "Starlight",
            artist = "Muse",
            album = "YouTube Music",
            durationMs = 240_000L,
            uri = "vixy-yt://abc123",
            sourceType = AudioSourceType.REMOTE_FREE,
            providerId = Track.PROVIDER_YOUTUBE
        )
        assertTrue(youtubeTrack.isLazyResolvable())
        assertTrue(youtubeTrack.isYoutubeOrigin())
        assertFalse(youtubeTrack.isOpenCatalogOrigin())

        val localTrack = deezerTrack.copy(
            id = "local_1",
            uri = "content://media/external/audio/media/1",
            sourceType = AudioSourceType.LOCAL,
            providerId = Track.PROVIDER_LOCAL
        )
        assertFalse(localTrack.isLazyResolvable())
        assertFalse(localTrack.isOpenCatalogOrigin())
        assertFalse(localTrack.isYoutubeOrigin())
    }

    @Test
    fun `deezer and musicbrainz service queries public endpoints without api keys, enriches isrc, and falls back to musicbrainz`() =
        kotlinx.coroutines.runBlocking {
            var failDeezerSearch = false
            val seenMusicBrainzUserAgents = mutableListOf<String?>()
            val mockClient = okhttp3.OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    val host = req.url.host
                    val path = req.url.encodedPath
                    val mediaType = "application/json".toMediaType()
                    when {
                        host == "api.deezer.com" && path == "/search" -> {
                            if (failDeezerSearch) {
                                okhttp3.Response.Builder()
                                    .request(req)
                                    .protocol(okhttp3.Protocol.HTTP_1_1)
                                    .code(503)
                                    .message("Service Unavailable")
                                    .body("""{"error":{"code":4,"message":"Quota limit"}}""".toResponseBody(mediaType))
                                    .build()
                            } else {
                                okhttp3.Response.Builder()
                                    .request(req)
                                    .protocol(okhttp3.Protocol.HTTP_1_1)
                                    .code(200)
                                    .message("OK")
                                    .body(
                                        """
                                        {
                                          "data": [
                                            {
                                              "id": 916424,
                                              "title": "Digital Love",
                                              "duration": 301,
                                              "artist": { "name": "Daft Punk" },
                                              "album": {
                                                "title": "Discovery",
                                                "cover_xl": "https://cdn-images.dzcdn.net/images/cover/dl-1000.jpg"
                                              }
                                            }
                                          ]
                                        }
                                        """.trimIndent().toResponseBody(mediaType)
                                    )
                                    .build()
                            }
                        }
                        host == "api.deezer.com" && path == "/track/916424" -> {
                            okhttp3.Response.Builder()
                                .request(req)
                                .protocol(okhttp3.Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body("""{"id":916424,"isrc":"GBDUW0000059"}""".toResponseBody(mediaType))
                                .build()
                        }
                        host == "musicbrainz.org" && path == "/ws/2/recording/" -> {
                            seenMusicBrainzUserAgents += req.header("User-Agent")
                            okhttp3.Response.Builder()
                                .request(req)
                                .protocol(okhttp3.Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(
                                    """
                                    {
                                      "recordings": [
                                        {
                                          "id": "mb-rec-dl",
                                          "title": "Digital Love",
                                          "length": 301000,
                                          "artist-credit": [{ "name": "Daft Punk", "artist": { "name": "Daft Punk" } }],
                                          "isrcs": ["GBDUW0000059"],
                                          "releases": [{ "id": "mb-rel-discovery", "title": "Discovery" }]
                                        }
                                      ]
                                    }
                                    """.trimIndent().toResponseBody(mediaType)
                                )
                                .build()
                        }
                        else -> error("Unexpected request: $host$path")
                    }
                }
                .build()

            val api = com.vixy.metadata.open.DeezerMusicBrainzApiService(httpClient = mockClient)
            val provider = com.vixy.metadata.open.OpenMetadataProvider(api)

            // 1) Primary search hits Deezer without keys and resolves cover_xl + durationMs
            val deezerTracks = provider.searchTracks("Digital Love Daft Punk")
            assertEquals(1, deezerTracks.size)
            assertEquals("dz_916424", deezerTracks[0].id)
            assertEquals(301_000L, deezerTracks[0].durationMs)
            assertEquals("https://cdn-images.dzcdn.net/images/cover/dl-1000.jpg", deezerTracks[0].artworkUrl)

            // 2) Enrich ISRC via Deezer /track/{id}
            val enriched = provider.enrichTrackDetails(deezerTracks[0])
            assertEquals("GBDUW0000059", enriched.isrc)

            // 3) Deezer failure falls back cleanly to MusicBrainz + Cover Art Archive with valid User-Agent
            failDeezerSearch = true
            val mbTracks = provider.searchTracks("Digital Love Daft Punk")
            assertEquals(1, mbTracks.size)
            assertEquals("mb_mb-rec-dl", mbTracks[0].id)
            assertEquals("GBDUW0000059", mbTracks[0].isrc)
            assertEquals("https://coverartarchive.org/release/mb-rel-discovery/front-500", mbTracks[0].artworkUrl)
            assertEquals(
                listOf(com.vixy.metadata.open.DeezerMusicBrainzApiService.CLIENT_USER_AGENT),
                seenMusicBrainzUserAgents
            )
        }

    @Test
    fun `full list shuffle preserves all 120 tracks and resolves display indices accurately`() {
        val totalTracks = 120
        // Simulate a complete 120-item cyclic shuffle order (well beyond the old 60-track cap)
        val shuffleOrder = (0 until totalTracks).shuffled(java.util.Random(42L))
        val posByTimeline = IntArray(totalTracks)
        shuffleOrder.forEachIndexed { pos, timelineIdx -> posByTimeline[timelineIdx] = pos }

        val currentTimelineIdx = shuffleOrder[17]
        val ordered = com.example.playback.PlaybackController.computeOrderedTimelineIndices(
            itemCount = totalTracks,
            currentIndex = currentTimelineIdx,
            shuffleEnabled = true,
            nextProvider = { idx ->
                val pos = posByTimeline[idx]
                if (pos + 1 < totalTracks) shuffleOrder[pos + 1] else -1
            },
            prevProvider = { idx ->
                val pos = posByTimeline[idx]
                if (pos - 1 >= 0) shuffleOrder[pos - 1] else -1
            }
        )

        assertEquals(totalTracks, ordered.size)
        assertEquals(shuffleOrder, ordered)

        val shuffledSnapshot = com.example.playback.PlaybackStateSnapshot(
            shuffleEnabled = true,
            queueTimelineIndices = ordered
        )
        assertEquals(shuffleOrder[0], shuffledSnapshot.resolveTimelineIndex(0))
        assertEquals(shuffleOrder[99], shuffledSnapshot.resolveTimelineIndex(99))
        assertEquals(shuffleOrder[119], shuffledSnapshot.resolveTimelineIndex(119))

        val linear = com.example.playback.PlaybackController.computeOrderedTimelineIndices(
            itemCount = totalTracks,
            currentIndex = currentTimelineIdx,
            shuffleEnabled = false,
            nextProvider = { -1 },
            prevProvider = { -1 }
        )
        assertEquals((0 until totalTracks).toList(), linear)
    }

    @Test
    fun `library downloads category includes active downloading tracks and excludes local tracks`() {
        val localTrack = com.example.data.model.Track(
            id = "loc_1",
            title = "Local Song",
            artist = "Local Artist",
            album = "Local Album",
            durationMs = 180_000L,
            uri = "content://media/external/audio/media/1",
            sourceType = com.example.data.model.AudioSourceType.LOCAL,
            isCachedOffline = true
        )
        val cachedRemote = com.example.data.model.Track(
            id = "rem_cached",
            title = "Cached Remote",
            artist = "Remote Artist",
            album = "Remote Album",
            durationMs = 200_000L,
            uri = "vixy-yt://watch?v=cached1",
            sourceType = com.example.data.model.AudioSourceType.REMOTE_FREE,
            isCachedOffline = true
        )
        val activeRemote = com.example.data.model.Track(
            id = "rem_downloading",
            title = "Active Download",
            artist = "Stream Artist",
            album = "Stream Album",
            durationMs = 210_000L,
            uri = "vixy-yt://watch?v=active1",
            artworkUri = null,
            sourceType = com.example.data.model.AudioSourceType.REMOTE_FREE,
            isCachedOffline = false
        )
        // Duplicate active entry for already-cached track should be deduplicated
        val duplicateActiveCached = cachedRemote.copy(isCachedOffline = false)

        val downloads = com.example.ui.player.LibraryCatalog.tracksForCategory(
            category = com.example.ui.player.LibraryCategoryId.DOWNLOADS,
            allTracks = listOf(localTrack, cachedRemote),
            activeDownloadingTracks = listOf(activeRemote, duplicateActiveCached, localTrack)
        )

        assertEquals(listOf("rem_downloading", "rem_cached"), downloads.map { it.id })

        val summaries = com.example.ui.player.LibraryCatalog.buildCategorySummaries(
            allTracks = listOf(localTrack, cachedRemote),
            userPlaylists = emptyList(),
            activeDownloadingTracks = listOf(activeRemote)
        )
        val downloadsSummary = summaries.first {
            it.id == com.example.ui.player.LibraryCategoryId.DOWNLOADS
        }
        assertEquals(2, downloadsSummary.count)
    }

    @Test
    fun `dsp enhancer presets and normalizer bind independently to audioSessionId and isolate effect failures`() {
        // 1. VixyDspConfig keeps NormalizerStageSpec.enabled strictly decoupled from Enhancer preset
        val enhancerOnlyChain = com.vixy.audio.dsp.AudioDspConfig(
            preset = com.vixy.audio.dsp.VixyDspPreset.CLARIDAD,
            normalizerEnabled = false,
            enhancerEnabled = true,
            bassBoostEnabled = false
        ).resolveChain()
        assertFalse(enhancerOnlyChain.normalizer.enabled)
        assertTrue(enhancerOnlyChain.enhancer.enabled)

        val bothChain = com.vixy.audio.dsp.AudioDspConfig(
            preset = com.vixy.audio.dsp.VixyDspPreset.ACTITUD,
            normalizerEnabled = true,
            enhancerEnabled = true,
            bassBoostEnabled = true
        ).resolveChain()
        assertTrue(bothChain.normalizer.enabled)
        assertTrue(bothChain.enhancer.enabled)

        // 2. Fake backend tracking DynamicsProcessing, LoudnessEnhancer, Equalizer fallback, and BassBoost
        class FakeDp(val sessionId: Int) : com.example.playback.DynamicsNormalizationHandle {
            var active = false
            var released = false
            var lastChain: com.vixy.audio.dsp.VixyResolvedDspChain? = null
            override fun setEnabled(enabled: Boolean) { this.active = enabled }
            override fun updateChain(chain: com.vixy.audio.dsp.VixyResolvedDspChain) { this.lastChain = chain }
            override fun release() { released = true }
        }
        class FakeEq(val sessionId: Int, var failApply: Boolean = false) : com.example.playback.FallbackEqualizerHandle {
            var active = false
            var released = false
            var lastGains: FloatArray? = null
            override fun applyPresetCurve(bandCutoffsHz: FloatArray, bandGainsDb: FloatArray) {
                if (failApply) throw IllegalStateException("Equalizer HAL failure")
                lastGains = bandGainsDb.copyOf()
            }
            override fun setEnabled(enabled: Boolean) {
                if (failApply && enabled) throw IllegalStateException("Equalizer HAL failure")
                this.active = enabled
            }
            override fun release() { released = true }
        }
        class FakeLoudness(val sessionId: Int) : com.example.playback.FallbackLoudnessHandle {
            var gain = 0
            var active = false
            var released = false
            override fun setTargetGain(gainMb: Int) { gain = gainMb }
            override fun setEnabled(enabled: Boolean) { this.active = enabled }
            override fun release() { released = true }
        }
        class FakeBassFx(val sessionId: Int, var failEnable: Boolean = false) : com.example.playback.BassBoostHandle {
            override val strengthSupported = true
            var currentStrength: Short = 0
            var active = false
            var released = false
            override fun setStrength(strength: Short) { this.currentStrength = strength }
            override fun setEnabled(enabled: Boolean) {
                if (failEnable && enabled) throw RuntimeException("BassBoost unsupported")
                this.active = enabled
            }
            override fun release() { released = true }
        }

        var dpSupported = true
        var eqSupported = true
        var bassSupported = true
        var failEq = false
        var failBass = false
        val dps = mutableListOf<FakeDp>()
        val eqs = mutableListOf<FakeEq>()
        val louds = mutableListOf<FakeLoudness>()
        val basses = mutableListOf<FakeBassFx>()

        val manager = com.example.playback.VixyAudioEffectsManager(
            backend = object : com.example.playback.VixyAudioEffectBackend {
                override fun isDynamicsProcessingSupported() = dpSupported
                override fun isLoudnessEnhancerSupported() = true
                override fun isEqualizerSupported() = eqSupported
                override fun isBassBoostSupported() = bassSupported
                override fun createDynamicsNormalization(audioSessionId: Int) =
                    if (dpSupported) FakeDp(audioSessionId).also { dps += it } else null
                override fun createFallbackLoudness(audioSessionId: Int) =
                    FakeLoudness(audioSessionId).also { louds += it }
                override fun createFallbackEqualizer(audioSessionId: Int) =
                    if (eqSupported) FakeEq(audioSessionId, failEq).also { eqs += it } else null
                override fun createBassBoost(audioSessionId: Int) =
                    if (bassSupported) FakeBassFx(audioSessionId, failBass).also { basses += it } else null
            }
        )

        // Attach session 55 and active playback with only Enhancer CLARIDAD (Normalizer OFF, Bass OFF)
        manager.onPlaybackStateChanged(androidx.media3.common.Player.STATE_READY, 55)
        manager.setDspConfig(
            com.vixy.audio.dsp.AudioDspConfig(
                preset = com.vixy.audio.dsp.VixyDspPreset.CLARIDAD,
                normalizerEnabled = false,
                enhancerEnabled = true,
                bassBoostEnabled = false
            )
        )
        var applied = manager.appliedState
        assertEquals(55, applied.audioSessionId)
        assertTrue(applied.hasValidSession)
        assertFalse(applied.normalizerApplied)
        assertTrue(applied.enhancerApplied)
        assertEquals(com.vixy.audio.dsp.VixyDspPreset.CLARIDAD, applied.enhancerPresetApplied)
        assertEquals(com.example.playback.EnhancerEngineMode.DYNAMICS_PROCESSING_POST_EQ, applied.enhancerMode)
        assertFalse(applied.bassBoostApplied)
        assertFalse(dps.last().lastChain!!.normalizer.enabled)
        assertTrue(dps.last().lastChain!!.enhancer.enabled)

        // Turn ON Normalizer + BassBoost independently while keeping CLARIDAD -> all 3 active together
        manager.setDspConfig(
            com.vixy.audio.dsp.AudioDspConfig(
                preset = com.vixy.audio.dsp.VixyDspPreset.CLARIDAD,
                normalizerEnabled = true,
                enhancerEnabled = true,
                bassBoostEnabled = true
            )
        )
        applied = manager.appliedState
        assertTrue(applied.normalizerApplied)
        assertTrue(applied.enhancerApplied)
        assertTrue(applied.bassBoostApplied)
        assertEquals(com.example.playback.NormalizationEngineMode.DYNAMICS_PROCESSING, applied.normalizationMode)

        // Switch track with recreated audioSessionId 77 -> re-attaches all active effects cleanly on 77
        manager.onAudioSessionIdChanged(77)
        assertTrue(dps[0].released)
        assertTrue(basses[0].released)
        applied = manager.appliedState
        assertEquals(77, applied.audioSessionId)
        assertTrue(applied.normalizerApplied)
        assertTrue(applied.enhancerApplied)
        assertTrue(applied.bassBoostApplied)

        // Fallback mode (no DynamicsProcessing) + BassBoost exception -> ONLY BassBoost reports unsupported,
        // while LoudnessEnhancer Normalizer and Equalizer Enhancer stay active without stepping on each other
        dpSupported = false
        failBass = true
        manager.onAudioSessionIdChanged(88)
        applied = manager.appliedState
        assertEquals(88, applied.audioSessionId)
        assertTrue(applied.normalizerApplied)
        assertEquals(com.example.playback.NormalizationEngineMode.LOUDNESS_ENHANCER_FALLBACK, applied.normalizationMode)
        assertTrue(applied.enhancerApplied)
        assertEquals(com.example.playback.EnhancerEngineMode.EQUALIZER_FALLBACK, applied.enhancerMode)
        assertFalse(applied.bassBoostApplied)
        assertFalse(applied.bassBoostSupported)
        assertTrue(louds.last().active)
        assertTrue(eqs.last().active)

        // Equalizer failure also isolates itself without turning off Normalizer
        failBass = false
        failEq = true
        manager.onAudioSessionIdChanged(99)
        applied = manager.appliedState
        assertTrue(applied.normalizerApplied)
        assertTrue(applied.normalizerSupported)
        assertFalse(applied.enhancerApplied)
        assertFalse(applied.enhancerSupported)
        assertEquals(com.vixy.audio.dsp.VixyDspPreset.NEUTRO, applied.enhancerPresetApplied)
        assertTrue(applied.bassBoostApplied)
        assertTrue(applied.bassBoostSupported)
    }

    @Test
    fun `audius open provider discovers and caches hosts, falls back on failure, parses trending and search, and probes direct stream`() =
        kotlinx.coroutines.runBlocking {
            var discoveryCalls = 0
            var node1Calls = 0
            var nowMs = 1_000_000L

            val fakeClient = okhttp3.OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    val url = req.url.toString()
                    val (code, body, contentType) = when {
                        url.trimEnd('/') == "https://api.audius.co" -> {
                            discoveryCalls++
                            Triple(
                                200,
                                """{"data":["https://node1.audius.test","https://node2.audius.test"]}""",
                                "application/json"
                            )
                        }
                        url.startsWith("https://node1.audius.test") -> {
                            node1Calls++
                            Triple(500, """{"error":"node1 down"}""", "application/json")
                        }
                        url.startsWith("https://node2.audius.test/v1/tracks/trending") -> {
                            Triple(
                                200,
                                """
                                {
                                  "data": [
                                    {
                                      "id": "9988",
                                      "title": "Neon Horizon",
                                      "duration": 212,
                                      "is_streamable": true,
                                      "user": { "name": "Kira Synth", "handle": "kirasynth" },
                                      "artwork": {
                                        "_480x480": "https://cdn.audius.test/480.jpg",
                                        "_1000x1000": "https://cdn.audius.test/1000.jpg"
                                      }
                                    },
                                    {
                                      "id": "blocked1",
                                      "title": "Blocked Track",
                                      "duration": 100,
                                      "is_streamable": false,
                                      "user": { "name": "Nobody" }
                                    }
                                  ]
                                }
                                """.trimIndent(),
                                "application/json"
                            )
                        }
                        url.startsWith("https://node2.audius.test/v1/tracks/search") -> {
                            Triple(
                                200,
                                """
                                {
                                  "data": [
                                    {
                                      "id": "5511",
                                      "title": "Midnight Pulse",
                                      "duration": 185,
                                      "user": { "name": "Lumen Wave" },
                                      "artwork": { "_1000x1000": "https://cdn.audius.test/pulse1000.jpg" }
                                    }
                                  ]
                                }
                                """.trimIndent(),
                                "application/json"
                            )
                        }
                        url.startsWith("https://node2.audius.test/v1/tracks/9988/stream") -> {
                            Triple(200, "", "audio/mpeg")
                        }
                        url.startsWith("https://node2.audius.test/v1/tracks/dead/stream") -> {
                            Triple(404, "Not Found", "text/plain")
                        }
                        else -> Triple(404, "Not Found", "text/plain")
                    }

                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(code)
                        .message("OK")
                        .body(body.toResponseBody(contentType.toMediaType()))
                        .build()
                }
                .build()

            val registry = com.vixy.audio.player.VixyTrackRegistry()
            val provider = com.vixy.metadata.open.AudiusOpenProvider(
                httpClient = fakeClient,
                clockMs = { nowMs },
                onTrackMapped = { registry.put(it) }
            )

            // 1. Trending discovers host, falls back from node1 -> node2, skips unstreamable track, registers vixy-track
            val trending = provider.fetchTrendingTracks(limit = 10)
            assertEquals(1, discoveryCalls)
            assertEquals(1, node1Calls)
            assertEquals(1, trending.size)
            val t0 = trending[0]
            assertEquals("aud_9988", t0.id)
            assertEquals("Neon Horizon", t0.title)
            assertEquals("Kira Synth", t0.artist)
            assertEquals("Audius", t0.album)
            assertEquals(212_000L, t0.durationMs)
            assertEquals("https://cdn.audius.test/480.jpg", t0.artworkUrl)
            val expectedVirtualUri = "${com.vixy.audio.player.VixyMediaItemMapper.SCHEME_VIXY_TRACK}://track/${t0.id}"
            assertEquals("vixy-track://track/aud_9988", expectedVirtualUri)
            assertNotNull(registry.get("aud_9988"))

            // 2. Search uses cached host & healthy preferred node2 (no extra discovery or node1 retry)
            val searchResults = provider.searchTracks("midnight", limit = 10)
            assertEquals(1, discoveryCalls)
            assertEquals(1, node1Calls)
            assertEquals(1, searchResults.size)
            assertEquals("aud_5511", searchResults[0].id)
            assertEquals("https://cdn.audius.test/pulse1000.jpg", searchResults[0].artworkUrl)
            assertNotNull(registry.get("aud_5511"))

            // 3. Direct stream probe returns Ready with Audius URL and detected MP3 codec
            val ready = provider.resolveDirectStream(t0) as? com.vixy.core.model.ResolvedAudio.Ready
            assertNotNull(ready)
            assertEquals("https://node2.audius.test/v1/tracks/9988/stream?app_name=Vixy", ready?.uriOrUrl)
            assertEquals("MP3 (Audius)", ready?.qualityLabel)

            // 4. Dead direct stream returns null cleanly so CascadingAudioResolver falls back
            val deadResult = provider.resolveDirectStream(t0.copy(id = "aud_dead"))
            assertEquals(null, deadResult)

            // 5. Track model & SearchSourceMode Audius origin flags
            val domainTrack = Track(
                id = t0.id,
                title = t0.title,
                artist = t0.artist,
                album = t0.album,
                durationMs = t0.durationMs,
                uri = expectedVirtualUri,
                artworkUri = t0.artworkUrl,
                sourceType = AudioSourceType.REMOTE_FREE,
                codec = "MP3",
                providerId = Track.PROVIDER_AUDIUS
            )
            assertTrue(domainTrack.isAudiusOrigin())
            assertFalse(domainTrack.isOpenCatalogOrigin())
            assertFalse(domainTrack.isYoutubeOrigin())
            assertTrue(domainTrack.isLazyResolvable())
            assertEquals("AUDIUS // MP3", domainTrack.technicalOriginLabel())
            assertEquals(3, com.example.data.model.SearchSourceMode.entries.size)
        }

    @Test
    fun `cascading audio resolver tries audius direct stream first and falls back to search when direct stream fails`() =
        kotlinx.coroutines.runBlocking {
            val track = com.vixy.core.model.VixyTrack(
                id = "aud_42",
                title = "Skyline",
                artist = "Nova",
                album = "Audius",
                durationMs = 190_000L,
                sourceType = com.vixy.core.model.AudioSourceType.STREAM
            )
            var directCalls = 0
            var hqCalls = 0
            var opusCalls = 0

            val resolverWithSuccess = com.vixy.audio.resolver.CascadingAudioResolver(
                localResolver = com.vixy.core.model.AudioResolver { null },
                highQualityResolver = com.vixy.core.model.AudioResolver {
                    hqCalls++
                    com.vixy.core.model.ResolvedAudio.Ready("https://yt.example/hq.m4a", "AAC 128k", false)
                },
                opusFallbackResolver = com.vixy.core.model.AudioResolver {
                    opusCalls++
                    com.vixy.core.model.ResolvedAudio.Ready("https://yt.example/opus.webm", "Opus 160k", false)
                },
                directStreamResolver = com.vixy.core.model.AudioResolver {
                    directCalls++
                    com.vixy.core.model.ResolvedAudio.Ready("https://node.audius.test/v1/tracks/42/stream?app_name=Vixy", "MP3 (Audius)", false)
                }
            )
            val firstResolved = resolverWithSuccess.resolveForTrack(track) as com.vixy.core.model.ResolvedAudio.Ready
            assertEquals("https://node.audius.test/v1/tracks/42/stream?app_name=Vixy", firstResolved.uriOrUrl)
            assertEquals(1, directCalls)
            assertEquals(0, hqCalls)
            assertEquals(0, opusCalls)

            // When direct stream returns null, falls back to highQuality -> opusFallback
            val resolverWithFallback = com.vixy.audio.resolver.CascadingAudioResolver(
                localResolver = com.vixy.core.model.AudioResolver { null },
                highQualityResolver = com.vixy.core.model.AudioResolver {
                    hqCalls++
                    null
                },
                opusFallbackResolver = com.vixy.core.model.AudioResolver {
                    opusCalls++
                    com.vixy.core.model.ResolvedAudio.Ready("https://yt.example/opus.webm", "Opus 160k", false)
                },
                directStreamResolver = com.vixy.core.model.AudioResolver {
                    directCalls++
                    null
                }
            )
            val fallbackResolved = resolverWithFallback.resolveForTrack(track) as com.vixy.core.model.ResolvedAudio.Ready
            assertEquals("https://yt.example/opus.webm", fallbackResolved.uriOrUrl)
            assertEquals(2, directCalls)
            assertEquals(1, hqCalls)
            assertEquals(1, opusCalls)
        }

    @Test
    fun `audius open provider fetches trending playlists with inline tracks, lazy track fallback, and playlist search fallback`() =
        kotlinx.coroutines.runBlocking {
            var trendingCalls = 0
            var lazyTracksCalls = 0

            val fakeClient = okhttp3.OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    val url = req.url.toString()
                    val (code, body, contentType) = when {
                        url.trimEnd('/') == "https://api.audius.co" -> Triple(
                            200,
                            """{"data":["https://node1.audius.test"]}""",
                            "application/json"
                        )
                        url.startsWith("https://node1.audius.test/v1/playlists/trending") -> {
                            trendingCalls++
                            if (trendingCalls == 1) {
                                Triple(
                                    200,
                                    """
                                    {
                                      "data": [
                                        {
                                          "id": "pl100",
                                          "playlist_name": "Cyber Synthwave",
                                          "user": { "name": "Curator One" },
                                          "artwork": { "_480x480": "https://cdn.audius.test/pl100.jpg" },
                                          "tracks": [
                                            {
                                              "id": "tr1",
                                              "title": "Outrun Night",
                                              "duration": 200,
                                              "user": { "name": "Synth Artist" },
                                              "artwork": { "_480x480": "https://cdn.audius.test/tr1.jpg" }
                                            }
                                          ]
                                        },
                                        {
                                          "id": "pl200",
                                          "playlist_name": "Lazy Chill Mix",
                                          "user": { "name": "Curator Two" },
                                          "artwork": { "_1000x1000": "https://cdn.audius.test/pl200.jpg" }
                                        }
                                      ]
                                    }
                                    """.trimIndent(),
                                    "application/json"
                                )
                            } else {
                                Triple(200, """{"data":[]}""", "application/json")
                            }
                        }
                        url.startsWith("https://node1.audius.test/v1/playlists/pl200/tracks") -> {
                            lazyTracksCalls++
                            Triple(
                                200,
                                """
                                {
                                  "data": [
                                    {
                                      "id": "tr2",
                                      "title": "Velvet Rain",
                                      "duration": 175,
                                      "user": { "name": "LoFi Beat" },
                                      "artwork": { "_480x480": "https://cdn.audius.test/tr2.jpg" }
                                    }
                                  ]
                                }
                                """.trimIndent(),
                                "application/json"
                            )
                        }
                        url.startsWith("https://node1.audius.test/v1/playlists/search") -> Triple(
                            200,
                            """
                            {
                              "data": [
                                {
                                  "id": "pl300",
                                  "playlist_name": "Trending Hits Mix",
                                  "user": { "name": "Curator Three" },
                                  "tracks": [
                                    {
                                      "id": "tr3",
                                      "title": "Daylight",
                                      "duration": 190,
                                      "user": { "name": "Pop Wave" },
                                      "artwork": { "_480x480": "https://cdn.audius.test/tr3.jpg" }
                                    }
                                  ]
                                }
                              ]
                            }
                            """.trimIndent(),
                            "application/json"
                        )
                        else -> Triple(404, "Not Found", "text/plain")
                    }
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(code)
                        .message("OK")
                        .body(body.toResponseBody(contentType.toMediaType()))
                        .build()
                }
                .build()

            val registry = com.vixy.audio.player.VixyTrackRegistry()
            val provider = com.vixy.metadata.open.AudiusOpenProvider(
                httpClient = fakeClient,
                onTrackMapped = { registry.put(it) }
            )

            // 1. Trending playlists parses inline tracks and fetches lazy tracks for pl200
            val playlists = provider.fetchTrendingPlaylists(limit = 5)
            assertEquals(2, playlists.size)
            assertEquals("aud_pl_pl100", playlists[0].id)
            assertEquals("Cyber Synthwave", playlists[0].title)
            assertEquals("Audius · Curator One", playlists[0].subtitle)
            assertEquals("https://cdn.audius.test/pl100.jpg", playlists[0].artworkUrl)
            assertEquals(1, playlists[0].tracks.size)
            assertEquals("aud_tr1", playlists[0].tracks[0].id)

            assertEquals("aud_pl_pl200", playlists[1].id)
            assertEquals(1, lazyTracksCalls)
            assertEquals(1, playlists[1].tracks.size)
            assertEquals("aud_tr2", playlists[1].tracks[0].id)
            assertNotNull(registry.get("aud_tr1"))
            assertNotNull(registry.get("aud_tr2"))

            // 2. Empty trending falls back to /v1/playlists/search?query=trending and derives artwork from first track
            val fallbackPlaylists = provider.fetchTrendingPlaylists(limit = 5)
            assertEquals(1, fallbackPlaylists.size)
            assertEquals("aud_pl_pl300", fallbackPlaylists[0].id)
            assertEquals("https://cdn.audius.test/tr3.jpg", fallbackPlaylists[0].artworkUrl)
            assertNotNull(registry.get("aud_tr3"))
        }

    @Test
    fun `equalizer custom frequency bands and bass boost strength update live on active audioSessionId`() {
        val customConfig = com.vixy.audio.dsp.AudioDspConfig(
            preset = com.vixy.audio.dsp.VixyDspPreset.CUSTOM,
            normalizerEnabled = true,
            enhancerEnabled = true,
            bassBoostEnabled = true,
            bassBoostStrength = 820,
            customBandGainsDb = floatArrayOf(6.5f, -3.0f, 1.5f, 4.0f, 12.0f)
        )
        val chain = customConfig.resolveChain()
        assertTrue(chain.enhancer.enabled)
        assertEquals(820.toShort(), chain.enhancer.bassBoostStrength)
        assertEquals(6.5f, chain.enhancer.bandGainsDb[0], 0.01f)
        assertEquals(-3.0f, chain.enhancer.bandGainsDb[1], 0.01f)
        assertEquals(1.5f, chain.enhancer.bandGainsDb[2], 0.01f)
        assertEquals(4.0f, chain.enhancer.bandGainsDb[3], 0.01f)
        assertEquals(com.vixy.audio.dsp.AudioDspConfig.MAX_CUSTOM_BAND_GAIN_DB, chain.enhancer.bandGainsDb[4], 0.01f)
        assertTrue("Limiter headroom must protect custom boosts", chain.peakCeilingDb <= -1.2f)

        class FakeDp(val sessionId: Int) : com.example.playback.DynamicsNormalizationHandle {
            var updateCalls = 0
            var active = false
            var lastChain: com.vixy.audio.dsp.VixyResolvedDspChain? = null
            override fun setEnabled(enabled: Boolean) { active = enabled }
            override fun updateChain(chain: com.vixy.audio.dsp.VixyResolvedDspChain) {
                updateCalls++
                lastChain = chain
            }
            override fun release() {}
        }
        class FakeEq : com.example.playback.FallbackEqualizerHandle {
            var applyCalls = 0
            var lastGains: FloatArray? = null
            override fun applyPresetCurve(bandCutoffsHz: FloatArray, bandGainsDb: FloatArray) {
                applyCalls++
                lastGains = bandGainsDb.copyOf()
            }
            override fun setEnabled(enabled: Boolean) {}
            override fun release() {}
        }
        class FakeBass : com.example.playback.BassBoostHandle {
            override val strengthSupported = true
            var strengthCalls = 0
            var lastStrength: Short = 0
            override fun setStrength(strength: Short) {
                strengthCalls++
                lastStrength = strength
            }
            override fun setEnabled(enabled: Boolean) {}
            override fun release() {}
        }

        var dpSupported = true
        val dps = mutableListOf<FakeDp>()
        val eqs = mutableListOf<FakeEq>()
        val basses = mutableListOf<FakeBass>()

        val manager = com.example.playback.VixyAudioEffectsManager(
            backend = object : com.example.playback.VixyAudioEffectBackend {
                override fun isDynamicsProcessingSupported() = dpSupported
                override fun isLoudnessEnhancerSupported() = true
                override fun isEqualizerSupported() = true
                override fun isBassBoostSupported() = true
                override fun createDynamicsNormalization(audioSessionId: Int) =
                    if (dpSupported) FakeDp(audioSessionId).also { dps += it } else null
                override fun createFallbackLoudness(audioSessionId: Int) = null
                override fun createFallbackEqualizer(audioSessionId: Int) =
                    FakeEq().also { eqs += it }
                override fun createBassBoost(audioSessionId: Int) =
                    FakeBass().also { basses += it }
            }
        )

        manager.onPlaybackStateChanged(androidx.media3.common.Player.STATE_READY, 321)
        manager.setDspConfig(customConfig)

        assertEquals(1, dps.size)
        assertEquals(1, basses.size)
        assertEquals(820.toShort(), basses[0].lastStrength)
        assertEquals(820, manager.appliedState.bassBoostStrengthApplied)
        assertEquals(6.5f, manager.appliedState.bandGainsDbApplied[0], 0.01f)

        // Updating a single custom band or bass strength re-applies in-place without recreating handles
        manager.setDspConfig(
            customConfig.copy(
                bassBoostStrength = 200,
                customBandGainsDb = floatArrayOf(-2.0f, -3.0f, 1.5f, 4.0f, 5.0f)
            )
        )
        assertEquals(1, dps.size)
        assertEquals(1, basses.size)
        assertTrue(dps[0].updateCalls >= 2)
        assertEquals(-2.0f, dps[0].lastChain!!.enhancer.bandGainsDb[0], 0.01f)
        assertEquals(200.toShort(), basses[0].lastStrength)
        assertEquals(200, manager.appliedState.bassBoostStrengthApplied)
        assertEquals(-2.0f, manager.appliedState.bandGainsDbApplied[0], 0.01f)

        // Fallback Equalizer path also updates live when custom bands change
        dpSupported = false
        manager.onAudioSessionIdChanged(654)
        assertEquals(1, eqs.size)
        assertEquals(-2.0f, eqs[0].lastGains!![0], 0.01f)
        manager.setDspConfig(
            customConfig.copy(
                preset = com.vixy.audio.dsp.VixyDspPreset.ROCK,
                bassBoostStrength = 600
            )
        )
        assertEquals(com.vixy.audio.dsp.VixyDspPreset.ROCK, manager.appliedState.enhancerPresetApplied)
        assertEquals(3.2f, eqs[0].lastGains!![0], 0.01f)
        assertEquals(600, manager.appliedState.bassBoostStrengthApplied)
    }

    @Test
    fun `ambient vinyl rotational scrub wraps across pi boundary and clamps progress`() {
        // Crossing +180 -> -180 radians clockwise produces small positive angle delta
        val clockwiseWrap = com.example.ui.views.VinylAmbientTurntableView.normalizeDeltaAngleDeg(
            prevRad = Math.toRadians(175.0).toFloat(),
            nextRad = Math.toRadians(-175.0).toFloat()
        )
        assertEquals(10f, clockwiseWrap, 0.1f)

        // Crossing -180 -> +180 radians counter-clockwise produces small negative angle delta
        val ccwWrap = com.example.ui.views.VinylAmbientTurntableView.normalizeDeltaAngleDeg(
            prevRad = Math.toRadians(-175.0).toFloat(),
            nextRad = Math.toRadians(175.0).toFloat()
        )
        assertEquals(-10f, ccwWrap, 0.1f)

        // Scrubbing forward clockwise on a 180s track (45s per full turn -> 180 deg = +0.125)
        val forward = com.example.ui.views.VinylAmbientTurntableView.computeVinylScrubProgress(
            currentProgress = 0.25f,
            deltaAngleDeg = 180f,
            durationMs = 180_000L
        )
        assertEquals(0.375f, forward, 0.001f)

        // Scrubbing counter-clockwise rewinds accurately and clamps to [0, 1]
        val rewindClamped = com.example.ui.views.VinylAmbientTurntableView.computeVinylScrubProgress(
            currentProgress = 0.05f,
            deltaAngleDeg = -360f,
            durationMs = 180_000L
        )
        assertEquals(0f, rewindClamped, 0.001f)

        val forwardClamped = com.example.ui.views.VinylAmbientTurntableView.computeVinylScrubProgress(
            currentProgress = 0.95f,
            deltaAngleDeg = 360f,
            durationMs = 180_000L
        )
        assertEquals(1f, forwardClamped, 0.001f)

        // Zero duration safely returns clamped current progress
        assertEquals(
            0.4f,
            com.example.ui.views.VinylAmbientTurntableView.computeVinylScrubProgress(
                currentProgress = 0.4f,
                deltaAngleDeg = 90f,
                durationMs = 0L
            ),
            0.001f
        )
    }

    @Test
    fun `crossfade engine enforces 1 to 20s range, equal power curve, and trigger boundaries`() {
        // 1. Clamp seconds to [1, 20]
        assertEquals(1, com.example.playback.VixyCrossfadeEngine.clampSeconds(0))
        assertEquals(1, com.example.playback.VixyCrossfadeEngine.clampSeconds(-5))
        assertEquals(8, com.example.playback.VixyCrossfadeEngine.clampSeconds(8))
        assertEquals(20, com.example.playback.VixyCrossfadeEngine.clampSeconds(20))
        assertEquals(20, com.example.playback.VixyCrossfadeEngine.clampSeconds(45))

        // 2. Overlap window respects full duration on normal tracks and caps safely on short tracks
        assertEquals(
            12_000L,
            com.example.playback.VixyCrossfadeEngine.computeCrossfadeWindowMs(
                durationMs = 180_000L,
                crossfadeSeconds = 12
            )
        )
        assertEquals(
            20_000L,
            com.example.playback.VixyCrossfadeEngine.computeCrossfadeWindowMs(
                durationMs = 200_000L,
                crossfadeSeconds = 30
            )
        )
        assertEquals(
            4_500L,
            com.example.playback.VixyCrossfadeEngine.computeCrossfadeWindowMs(
                durationMs = 10_000L,
                crossfadeSeconds = 20
            )
        )
        assertEquals(
            0L,
            com.example.playback.VixyCrossfadeEngine.computeCrossfadeWindowMs(
                durationMs = 2_000L,
                crossfadeSeconds = 6
            )
        )

        // 3. Equal-power volume curve maintains constant energy across transition
        val (outStart, inStart) = com.example.playback.VixyCrossfadeEngine.computeEqualPowerVolumes(0f)
        assertEquals(1f, outStart, 0.001f)
        assertEquals(0f, inStart, 0.001f)

        val (outMid, inMid) = com.example.playback.VixyCrossfadeEngine.computeEqualPowerVolumes(0.5f)
        assertEquals(0.7071f, outMid, 0.01f)
        assertEquals(0.7071f, inMid, 0.01f)

        val (outEnd, inEnd) = com.example.playback.VixyCrossfadeEngine.computeEqualPowerVolumes(1f)
        assertEquals(0f, outEnd, 0.001f)
        assertEquals(1f, inEnd, 0.001f)

        // 4. Trigger rules respect enabled flag, playback state, REPEAT_MODE_ONE, and remaining window
        assertFalse(
            com.example.playback.VixyCrossfadeEngine.shouldTriggerCrossfade(
                enabled = false,
                isPlaying = true,
                repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF,
                hasNextItem = true,
                durationMs = 180_000L,
                positionMs = 175_000L,
                crossfadeSeconds = 10
            )
        )
        assertFalse(
            com.example.playback.VixyCrossfadeEngine.shouldTriggerCrossfade(
                enabled = true,
                isPlaying = true,
                repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE,
                hasNextItem = true,
                durationMs = 180_000L,
                positionMs = 175_000L,
                crossfadeSeconds = 10
            )
        )
        assertFalse(
            com.example.playback.VixyCrossfadeEngine.shouldTriggerCrossfade(
                enabled = true,
                isPlaying = true,
                repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF,
                hasNextItem = true,
                durationMs = 180_000L,
                positionMs = 160_000L,
                crossfadeSeconds = 10
            )
        )
        assertTrue(
            com.example.playback.VixyCrossfadeEngine.shouldTriggerCrossfade(
                enabled = true,
                isPlaying = true,
                repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF,
                hasNextItem = true,
                durationMs = 180_000L,
                positionMs = 172_000L,
                crossfadeSeconds = 10
            )
        )
    }

    @Test
    fun `ambient custom config compact codec round-trips layout, actions, clamping, and stays under 1 KB`() {
        val rawGesturePoints = (0..15).map { idx ->
            com.example.data.preferences.AmbientPoint(
                x = 12f + idx * 5f,
                y = 85f - idx * 4.5f
            )
        }
        val customConfig = com.example.data.preferences.AmbientCustomConfig(
            autoTiltPromptEnabled = false,
            autoEnterOnLandscape = true,
            portraitDoubleTapEnter = true,
            gestureSensitivity = com.example.data.preferences.AmbientGestureSensitivity.SENSITIVE,
            ringMode = com.example.data.preferences.AmbientRingMode.VOLUME_CONTROL,
            headerDoubleTapAction = com.example.data.preferences.AmbientAction.TOGGLE_CROSSFADE,
            headerSwipeDownAction = com.example.data.preferences.AmbientAction.TOGGLE_EQ,
            discSwipeLeftAction = com.example.data.preferences.AmbientAction.SEEK_FORWARD_10,
            discSwipeRightAction = com.example.data.preferences.AmbientAction.SEEK_BACK_10,
            lyricsTapAction = com.example.data.preferences.AmbientAction.PLAY_PAUSE,
            showTouchboxesInAmbient = true,
            customGestures = listOf(
                com.example.data.preferences.AmbientCustomGesture(
                    id = "g1",
                    name = "Diagonal EQ",
                    action = com.example.data.preferences.AmbientAction.TOGGLE_EQ,
                    points = rawGesturePoints,
                    enabled = true
                )
            )
        ).withUpdatedElement(com.example.data.preferences.AmbientElementId.EXTRA_ACTION_BTN) { el ->
            el.copy(
                xNorm = 0.88f,
                yNorm = 0.82f,
                scale = 1.25f,
                visible = true,
                primaryAction = com.example.data.preferences.AmbientAction.TOGGLE_SHUFFLE,
                secondaryAction = com.example.data.preferences.AmbientAction.VOLUME_UP
            )
        }.withUpdatedElement(com.example.data.preferences.AmbientElementId.CURRENT_DISC) { el ->
            // Verify bounds clamping works safely
            el.copy(xNorm = 1.4f, yNorm = -0.2f, scale = 3.0f)
        }

        val compactJson = com.example.data.preferences.AmbientCustomConfigCodec.encodeCompactJson(customConfig)
        val byteSize = compactJson.toByteArray(Charsets.UTF_8).size
        assertTrue("Compact JSON should stay well under 1 KB, was $byteSize bytes", byteSize < 1024)

        val decoded = com.example.data.preferences.AmbientCustomConfigCodec.decodeCompactJson(compactJson)
        assertFalse(decoded.autoTiltPromptEnabled)
        assertTrue(decoded.autoEnterOnLandscape)
        assertTrue(decoded.portraitDoubleTapEnter)
        assertEquals(com.example.data.preferences.AmbientGestureSensitivity.SENSITIVE, decoded.gestureSensitivity)
        assertEquals(com.example.data.preferences.AmbientRingMode.VOLUME_CONTROL, decoded.ringMode)
        assertEquals(com.example.data.preferences.AmbientAction.TOGGLE_CROSSFADE, decoded.headerDoubleTapAction)
        assertEquals(com.example.data.preferences.AmbientAction.SEEK_FORWARD_10, decoded.discSwipeLeftAction)
        assertEquals(com.example.data.preferences.AmbientAction.SEEK_BACK_10, decoded.discSwipeRightAction)
        assertEquals(com.example.data.preferences.AmbientAction.PLAY_PAUSE, decoded.lyricsTapAction)
        assertTrue(decoded.showTouchboxesInAmbient)

        val extra = decoded.element(com.example.data.preferences.AmbientElementId.EXTRA_ACTION_BTN)
        assertEquals(0.88f, extra.xNorm, 0.002f)
        assertEquals(0.82f, extra.yNorm, 0.002f)
        assertEquals(1.25f, extra.scale, 0.02f)
        assertTrue(extra.visible)
        assertEquals(com.example.data.preferences.AmbientAction.TOGGLE_SHUFFLE, extra.primaryAction)
        assertEquals(com.example.data.preferences.AmbientAction.VOLUME_UP, extra.secondaryAction)

        val clampedDisc = decoded.element(com.example.data.preferences.AmbientElementId.CURRENT_DISC)
        assertEquals(0.95f, clampedDisc.xNorm, 0.002f)
        assertEquals(0.06f, clampedDisc.yNorm, 0.002f)
        assertEquals(1.45f, clampedDisc.scale, 0.02f)

        assertEquals(1, decoded.customGestures.size)
        assertEquals("Diagonal EQ", decoded.customGestures.first().name)
        assertEquals(com.example.data.preferences.AmbientAction.TOGGLE_EQ, decoded.customGestures.first().action)
        assertEquals(16, decoded.customGestures.first().points.size)
        assertTrue(decoded.customizedCount >= 3)
    }

    @Test
    fun `ambient gesture recognizer normalizes strokes and accurately matches candidate gestures`() {
        // Build a V-shaped raw gesture in screen coordinates
        val vRaw = listOf(
            com.example.data.preferences.AmbientPoint(120f, 100f),
            com.example.data.preferences.AmbientPoint(150f, 180f),
            com.example.data.preferences.AmbientPoint(180f, 260f),
            com.example.data.preferences.AmbientPoint(210f, 180f),
            com.example.data.preferences.AmbientPoint(240f, 100f)
        )
        val vNorm = com.example.ui.views.AmbientGestureRecognizer.resampleAndNormalize(vRaw)
        assertEquals(com.example.ui.views.AmbientGestureRecognizer.SAMPLE_COUNT, vNorm.size)

        // Build a horizontal line stroke
        val lineRaw = listOf(
            com.example.data.preferences.AmbientPoint(40f, 300f),
            com.example.data.preferences.AmbientPoint(160f, 302f),
            com.example.data.preferences.AmbientPoint(280f, 299f)
        )
        val lineNorm = com.example.ui.views.AmbientGestureRecognizer.resampleAndNormalize(lineRaw)
        assertEquals(com.example.ui.views.AmbientGestureRecognizer.SAMPLE_COUNT, lineNorm.size)

        val candidates = listOf(
            com.example.data.preferences.AmbientCustomGesture(
                id = "v_id",
                name = "V Gesture",
                action = com.example.data.preferences.AmbientAction.TOGGLE_EQ,
                points = vNorm,
                enabled = true
            ),
            com.example.data.preferences.AmbientCustomGesture(
                id = "line_id",
                name = "Line Gesture",
                action = com.example.data.preferences.AmbientAction.NEXT_TRACK,
                points = lineNorm,
                enabled = true
            )
        )

        // Scaled & shifted V stroke should match V Gesture cleanly
        val probeV = listOf(
            com.example.data.preferences.AmbientPoint(500f, 200f),
            com.example.data.preferences.AmbientPoint(565f, 365f),
            com.example.data.preferences.AmbientPoint(625f, 520f),
            com.example.data.preferences.AmbientPoint(685f, 360f),
            com.example.data.preferences.AmbientPoint(745f, 200f)
        )
        val matched = com.example.ui.views.AmbientGestureRecognizer.matchBestGesture(
            rawStroke = probeV,
            candidates = candidates,
            sensitivity = com.example.data.preferences.AmbientGestureSensitivity.NORMAL
        )
        assertNotNull(matched)
        assertEquals("v_id", matched!!.gesture.id)
        assertTrue(matched.confidence >= 0.70f)

        // Reverse horizontal swipe should NOT falsely match forward Line or V under Relaxed sensitivity
        val reverseLine = listOf(
            com.example.data.preferences.AmbientPoint(300f, 100f),
            com.example.data.preferences.AmbientPoint(180f, 100f),
            com.example.data.preferences.AmbientPoint(60f, 100f)
        )
        val noMatch = com.example.ui.views.AmbientGestureRecognizer.matchBestGesture(
            rawStroke = reverseLine,
            candidates = candidates,
            sensitivity = com.example.data.preferences.AmbientGestureSensitivity.RELAXED
        )
        assertEquals(null, noMatch)
    }

    @Test
    fun `online preload policy only triggers when playing online tracks, skips offline or local, and prunes finished keys`() {
        val localA = com.example.playback.OnlinePreloadPolicy.PreloadTrackDescriptor(
            "loc_a",
            "content://media/external/audio/media/1",
            AudioSourceType.LOCAL
        )
        val onlineA = com.example.playback.OnlinePreloadPolicy.PreloadTrackDescriptor(
            "yt_a",
            "vixy-yt://abc123",
            AudioSourceType.REMOTE_FREE
        )
        val onlineB = com.example.playback.OnlinePreloadPolicy.PreloadTrackDescriptor(
            "yt_b",
            "https://cdn.audius.co/stream/b.mp3",
            AudioSourceType.REMOTE_FREE
        )
        val onlineC = com.example.playback.OnlinePreloadPolicy.PreloadTrackDescriptor(
            "yt_c",
            "vixy-track://track_c",
            AudioSourceType.REMOTE_FREE
        )

        // Default preference enables online preloading out of the box
        assertTrue(com.example.data.preferences.VixySoundPreferencesState().preloadOnlineEnabled)

        // 1. Local current song -> NEVER preloads even when next track is online
        val localCurrentDecision = com.example.playback.OnlinePreloadPolicy.evaluate(
            preloadEnabled = true,
            isPlaying = true,
            playbackState = androidx.media3.common.Player.STATE_READY,
            currentTrack = localA,
            currentIndex = 0,
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF,
            nextIndex = 1,
            nextTrack = onlineB,
            isNextAlreadyOffline = false
        )
        assertEquals(com.example.playback.OnlinePreloadPolicy.PreloadDecision.DisabledAndClear, localCurrentDecision)

        // 2. Online current song + online next song -> preloads next & retains {current, next}
        val onlineDecision = com.example.playback.OnlinePreloadPolicy.evaluate(
            preloadEnabled = true,
            isPlaying = true,
            playbackState = androidx.media3.common.Player.STATE_READY,
            currentTrack = onlineA,
            currentIndex = 0,
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF,
            nextIndex = 1,
            nextTrack = onlineB,
            isNextAlreadyOffline = false
        )
        assertTrue(onlineDecision is com.example.playback.OnlinePreloadPolicy.PreloadDecision.PreloadNext)
        val preloadAB = onlineDecision as com.example.playback.OnlinePreloadPolicy.PreloadDecision.PreloadNext
        assertEquals("yt_b", preloadAB.target.mediaId)
        assertEquals(setOf("yt_a", "yt_b"), preloadAB.retainKeys)

        // 3. Advancing to B while C is next -> retains {B, C}, so consumed A is automatically deleted
        val advancedDecision = com.example.playback.OnlinePreloadPolicy.evaluate(
            preloadEnabled = true,
            isPlaying = true,
            playbackState = androidx.media3.common.Player.STATE_READY,
            currentTrack = onlineB,
            currentIndex = 1,
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF,
            nextIndex = 2,
            nextTrack = onlineC,
            isNextAlreadyOffline = false
        ) as com.example.playback.OnlinePreloadPolicy.PreloadDecision.PreloadNext
        assertEquals("yt_c", advancedDecision.target.mediaId)
        assertEquals(setOf("yt_b", "yt_c"), advancedDecision.retainKeys)
        assertFalse("yt_a" in advancedDecision.retainKeys)

        // 4. Online current + local next -> skips preload, retains only current
        val nextLocalDecision = com.example.playback.OnlinePreloadPolicy.evaluate(
            preloadEnabled = true,
            isPlaying = true,
            playbackState = androidx.media3.common.Player.STATE_READY,
            currentTrack = onlineB,
            currentIndex = 1,
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF,
            nextIndex = 2,
            nextTrack = localA,
            isNextAlreadyOffline = true
        )
        assertEquals(com.example.playback.OnlinePreloadPolicy.PreloadDecision.HoldAndRetain(setOf("yt_b")), nextLocalDecision)

        // 5. Online next already downloaded offline -> avoids duplicating into temp cache
        val alreadyOfflineDecision = com.example.playback.OnlinePreloadPolicy.evaluate(
            preloadEnabled = true,
            isPlaying = true,
            playbackState = androidx.media3.common.Player.STATE_READY,
            currentTrack = onlineA,
            currentIndex = 0,
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF,
            nextIndex = 1,
            nextTrack = onlineB,
            isNextAlreadyOffline = true
        )
        assertEquals(com.example.playback.OnlinePreloadPolicy.PreloadDecision.HoldAndRetain(setOf("yt_a")), alreadyOfflineDecision)

        // 6. REPEAT_MODE_ONE skips preloading next track
        val repeatOneDecision = com.example.playback.OnlinePreloadPolicy.evaluate(
            preloadEnabled = true,
            isPlaying = true,
            playbackState = androidx.media3.common.Player.STATE_READY,
            currentTrack = onlineA,
            currentIndex = 0,
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE,
            nextIndex = 1,
            nextTrack = onlineB,
            isNextAlreadyOffline = false
        )
        assertEquals(com.example.playback.OnlinePreloadPolicy.PreloadDecision.HoldAndRetain(setOf("yt_a")), repeatOneDecision)

        // 7. Pausing holds existing temp cache without starting a new download
        val pausedDecision = com.example.playback.OnlinePreloadPolicy.evaluate(
            preloadEnabled = true,
            isPlaying = false,
            playbackState = androidx.media3.common.Player.STATE_READY,
            currentTrack = onlineA,
            currentIndex = 0,
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF,
            nextIndex = 1,
            nextTrack = onlineB,
            isNextAlreadyOffline = false
        )
        assertEquals(com.example.playback.OnlinePreloadPolicy.PreloadDecision.HoldAndRetain(setOf("yt_a", "yt_b")), pausedDecision)

        // 8. Feature disabled clears temp cache
        val disabledDecision = com.example.playback.OnlinePreloadPolicy.evaluate(
            preloadEnabled = false,
            isPlaying = true,
            playbackState = androidx.media3.common.Player.STATE_READY,
            currentTrack = onlineA,
            currentIndex = 0,
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF,
            nextIndex = 1,
            nextTrack = onlineB,
            isNextAlreadyOffline = false
        )
        assertEquals(com.example.playback.OnlinePreloadPolicy.PreloadDecision.DisabledAndClear, disabledDecision)
    }

    @Test
    fun `crossfade transition action preserves handoff seek and manual skip clamps safely`() {
        // 1. Handoff seekTo(preparedTargetIndex, pos) triggers MEDIA_ITEM_TRANSITION_REASON_SEEK -> MUST preserve handoff
        assertEquals(
            com.example.playback.VixyCrossfadeEngine.TransitionAction.KEEP_HANDOFF,
            com.example.playback.VixyCrossfadeEngine.resolveTransitionAction(
                isCrossfading = false,
                isHandoff = true,
                reason = androidx.media3.common.Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
                transitionedMediaId = "track_next",
                preparedTargetMediaId = "track_next"
            )
        )

        // 2. Natural EOF transition while still fading enters handoff on same target
        assertEquals(
            com.example.playback.VixyCrossfadeEngine.TransitionAction.ENTER_HANDOFF,
            com.example.playback.VixyCrossfadeEngine.resolveTransitionAction(
                isCrossfading = true,
                isHandoff = false,
                reason = androidx.media3.common.Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                transitionedMediaId = "track_next",
                preparedTargetMediaId = "track_next"
            )
        )

        // 3. Unexpected target or manual seek to a different track cancels cleanly
        assertEquals(
            com.example.playback.VixyCrossfadeEngine.TransitionAction.CANCEL,
            com.example.playback.VixyCrossfadeEngine.resolveTransitionAction(
                isCrossfading = false,
                isHandoff = true,
                reason = androidx.media3.common.Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
                transitionedMediaId = "track_other",
                preparedTargetMediaId = "track_next"
            )
        )

        // 4. Manual skip clamps safely to remaining track time and skips fade when near EOF
        assertEquals(
            8_000L,
            com.example.playback.VixyCrossfadeEngine.computeManualCrossfadeWindowMs(
                durationMs = 180_000L,
                remainingMs = 120_000L,
                crossfadeSeconds = 8
            )
        )
        assertEquals(
            1_720L,
            com.example.playback.VixyCrossfadeEngine.computeManualCrossfadeWindowMs(
                durationMs = 180_000L,
                remainingMs = 2_000L,
                crossfadeSeconds = 8
            )
        )
        assertEquals(
            0L,
            com.example.playback.VixyCrossfadeEngine.computeManualCrossfadeWindowMs(
                durationMs = 180_000L,
                remainingMs = 500L,
                crossfadeSeconds = 8
            )
        )
    }

    @Test
    fun `audio effects manager skips redundant hardware updates across track transitions on same session`() {
        var dpUpdates = 0
        var bassStrengthCalls = 0

        val manager = com.example.playback.VixyAudioEffectsManager(
            backend = object : com.example.playback.VixyAudioEffectBackend {
                override fun isDynamicsProcessingSupported() = true
                override fun isLoudnessEnhancerSupported() = true
                override fun isEqualizerSupported() = true
                override fun isBassBoostSupported() = true
                override fun createDynamicsNormalization(audioSessionId: Int) =
                    object : com.example.playback.DynamicsNormalizationHandle {
                        override fun updateChain(chain: com.vixy.audio.dsp.VixyResolvedDspChain) {
                            dpUpdates++
                        }
                        override fun setEnabled(enabled: Boolean) {}
                        override fun release() {}
                    }
                override fun createFallbackLoudness(audioSessionId: Int) = null
                override fun createFallbackEqualizer(audioSessionId: Int) = null
                override fun createBassBoost(audioSessionId: Int) =
                    object : com.example.playback.BassBoostHandle {
                        override val strengthSupported = true
                        override fun setStrength(strength: Short) {
                            bassStrengthCalls++
                        }
                        override fun setEnabled(enabled: Boolean) {}
                        override fun release() {}
                    }
            }
        )

        manager.onPlaybackStateChanged(androidx.media3.common.Player.STATE_READY, 444)
        manager.setDspConfig(
            com.vixy.audio.dsp.AudioDspConfig(
                preset = com.vixy.audio.dsp.VixyDspPreset.CUSTOM,
                normalizerEnabled = true,
                enhancerEnabled = true,
                bassBoostEnabled = true,
                bassBoostStrength = 450,
                customBandGainsDb = floatArrayOf(2f, 1f, 0f, 1.5f, 3f)
            )
        )
        assertEquals(1, dpUpdates)
        assertEquals(1, bassStrengthCalls)

        // Repeated track transitions on the same audioSessionId should NOT re-write identical DSP params
        manager.onTrackChanged(444, androidx.media3.common.Player.STATE_READY)
        manager.onPlaybackStateChanged(androidx.media3.common.Player.STATE_READY, 444)
        manager.onTrackChanged(444, androidx.media3.common.Player.STATE_READY)
        assertEquals(1, dpUpdates)
        assertEquals(1, bassStrengthCalls)
    }
}
