package com.vixy.audio.scoring

import com.vixy.core.model.AudioStreamCandidate
import com.vixy.core.model.VixyTrack
import kotlin.math.abs

object AudioScorer {

    private val forbiddenTags = listOf(
        "slowed", "reverb", "sped up", "nightcore", "8d",
        "cover", "karaoke", "live", "en vivo", "instrumental"
    )

    fun selectBestStream(track: VixyTrack, candidates: List<AudioStreamCandidate>): AudioStreamCandidate? {
        val targetTitle = track.title.lowercase().trim()
        val targetArtist = track.artist.lowercase().trim()

        return candidates
            .asSequence()
            .filter { it.streamUrl.isNotBlank() }
            // Filtro duro de duración: margen máximo de ±5 segundos
            .filter { abs(it.durationMs - track.durationMs) <= 5_000L }
            // Evita variantes no pedidas en el título original
            .filter { candidate ->
                val candTitle = candidate.title.lowercase()
                forbiddenTags.none { tag -> tag in candTitle && tag !in targetTitle }
            }
            .maxByOrNull { candidate ->
                var score = 0
                val candTitle = candidate.title.lowercase()
                val candUploader = candidate.uploader.lowercase()

                // Precisión de duración (0 ms de diferencia suma más)
                val diffSeconds = abs(candidate.durationMs - track.durationMs) / 1000
                score += ((10 - diffSeconds).coerceAtLeast(0) * 3).toInt()

                // Coincidencia de título y artista
                if (targetTitle in candTitle) score += 25
                if (targetArtist in candTitle || targetArtist in candUploader) score += 20

                // Bonus por canal oficial o Topic
                if ("topic" in candUploader || "official" in candTitle) score += 15

                // Calidad de audio
                if (candidate.isLossless || candidate.codec.equals("flac", ignoreCase = true)) {
                    score += 50
                } else {
                    score += candidate.bitrateKbps.coerceAtMost(320) / 8
                    if (candidate.codec.contains("opus", ignoreCase = true)) score += 25
                    else if (candidate.codec.contains("aac", ignoreCase = true)) score += 15
                }

                score
            }
    }
}
