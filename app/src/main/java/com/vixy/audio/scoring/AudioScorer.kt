package com.vixy.audio.scoring

import com.vixy.audio.codec.CodecDetector
import com.vixy.core.model.AudioStreamCandidate
import com.vixy.core.model.VixyTrack
import kotlin.math.abs

object AudioScorer {

    private val forbiddenTags = listOf(
        "slowed", "reverb", "sped up", "nightcore", "8d",
        "cover", "karaoke", "live", "en vivo", "instrumental"
    )

    fun selectBestStream(track: VixyTrack, candidates: List<AudioStreamCandidate>): AudioStreamCandidate? {
        if (candidates.isEmpty()) return null
        val targetTitle = track.title.lowercase().trim()
        val targetArtist = track.artist.lowercase().trim()

        val evaluatedCandidates = CodecDetector.evaluateCandidates(candidates)

        return evaluatedCandidates
            .asSequence()
            .filter { it.streamUrl.isNotBlank() }
            // Filtro duro de duración: margen máximo de ±5 segundos (si la pista objetivo conoce su duración)
            .filter { candidate ->
                track.durationMs <= 0L || abs(candidate.durationMs - track.durationMs) <= 5_000L
            }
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
                if (track.durationMs > 0L) {
                    val diffSeconds = abs(candidate.durationMs - track.durationMs) / 1000
                    score += ((10 - diffSeconds).coerceAtLeast(0) * 3).toInt()
                }

                // Coincidencia de título y artista
                if (targetTitle.isNotBlank() && targetTitle in candTitle) score += 25
                if (targetArtist.isNotBlank() && (targetArtist in candTitle || targetArtist in candUploader)) score += 20

                // Bonus por canal oficial o Topic
                if ("topic" in candUploader || "official" in candTitle) score += 15

                // Calidad y códec real detectado (Opus/AAC/FLAC)
                if (candidate.isLossless || candidate.codec.equals("flac", ignoreCase = true)) {
                    score += 50
                } else {
                    score += candidate.bitrateKbps.coerceAtMost(320) / 8
                    when {
                        candidate.codec.equals("Opus", ignoreCase = true) -> score += 25
                        candidate.codec.equals("AAC", ignoreCase = true) -> score += 15
                        candidate.codec.equals("MP3", ignoreCase = true) -> score += 8
                    }
                }

                score
            }
    }
}
