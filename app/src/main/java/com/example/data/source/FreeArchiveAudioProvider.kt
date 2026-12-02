package com.example.data.source

import com.example.data.model.AudioSourceType
import com.example.data.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Decoupled provider serving royalty-free / Creative Commons public audio streams
 * with zero custom backend dependency. Streams are progressively cached on disk
 * by Media3 SimpleCache for offline-first replay.
 */
class FreeArchiveAudioProvider : AudioSourceProvider {

    override val providerId: String = "free_open_archive"
    override val displayName: String = "Veyra Free Streams"
    override val sourceType: AudioSourceType = AudioSourceType.REMOTE_FREE
    override val supportsRemoteSearch: Boolean = true

    override suspend fun fetchTracks(): List<Track> = withContext(Dispatchers.IO) {
        CURATED_FREE_STREAMS
    }

    companion object {
        private val CURATED_FREE_STREAMS = listOf(
            Track(
                id = "free_sh_01",
                title = "Nocturne Telemetry I",
                artist = "SoundHelix Collective",
                album = "Open Synthesis",
                durationMs = 372_000L,
                uri = "https://www.soundhelix.com/examples/mp3/SoundHelix-Song-1.mp3",
                artworkUri = null,
                sourceType = AudioSourceType.REMOTE_FREE,
                codec = "MP3",
                bitrateKbps = 192,
                sampleRateHz = 44100,
                providerId = "free_open_archive"
            ),
            Track(
                id = "free_sh_02",
                title = "Monochrome Pulse II",
                artist = "SoundHelix Collective",
                album = "Open Synthesis",
                durationMs = 425_000L,
                uri = "https://www.soundhelix.com/examples/mp3/SoundHelix-Song-2.mp3",
                artworkUri = null,
                sourceType = AudioSourceType.REMOTE_FREE,
                codec = "MP3",
                bitrateKbps = 192,
                sampleRateHz = 44100,
                providerId = "free_open_archive"
            ),
            Track(
                id = "free_sh_03",
                title = "Carbon Drift IV",
                artist = "SoundHelix Collective",
                album = "Open Synthesis",
                durationMs = 344_000L,
                uri = "https://www.soundhelix.com/examples/mp3/SoundHelix-Song-4.mp3",
                artworkUri = null,
                sourceType = AudioSourceType.REMOTE_FREE,
                codec = "MP3",
                bitrateKbps = 192,
                sampleRateHz = 44100,
                providerId = "free_open_archive"
            ),
            Track(
                id = "free_sh_04",
                title = "Signal Horizon VIII",
                artist = "SoundHelix Collective",
                album = "Open Synthesis",
                durationMs = 325_000L,
                uri = "https://www.soundhelix.com/examples/mp3/SoundHelix-Song-8.mp3",
                artworkUri = null,
                sourceType = AudioSourceType.REMOTE_FREE,
                codec = "MP3",
                bitrateKbps = 192,
                sampleRateHz = 44100,
                providerId = "free_open_archive"
            )
        )
    }
}
