package com.example.data.source

import com.example.data.model.ResolvedAudioStream
import com.example.data.preferences.AudioQualityTier
import kotlin.math.abs

/**
 * Pure, stateless stream selector that maps extracted audio candidates (typically NewPipe /
 * InnerTube streams capped at 160 kbps Opus) onto Vixy's 3 quality tiers with automatic fallback.
 */
object AudioQualitySelector {

    const val HIGH_TARGET_MAX_KBPS = 160
    private const val HIGH_TOLERANCE_CAP_KBPS = 172
    private const val STANDARD_TARGET_KBPS = 128

    fun selectBestStream(
        candidates: List<ResolvedAudioStream>,
        tier: AudioQualityTier,
        excludedUrls: Set<String> = emptySet()
    ): ResolvedAudioStream? {
        return orderByQuality(
            candidates = candidates.filterNot { it.streamUrl in excludedUrls },
            tier = tier
        ).firstOrNull()
    }

    fun orderByQuality(
        candidates: List<ResolvedAudioStream>,
        tier: AudioQualityTier
    ): List<ResolvedAudioStream> {
        val unique = candidates.distinctBy { it.streamUrl }
        if (unique.size <= 1) return unique

        return when (tier) {
            AudioQualityTier.HIGH -> orderHighQuality(unique)
            AudioQualityTier.STANDARD -> orderStandardQuality(unique)
            AudioQualityTier.LOW -> orderLowQuality(unique)
        }
    }

    private fun orderHighQuality(candidates: List<ResolvedAudioStream>): List<ResolvedAudioStream> {
        return candidates.sortedWith(
            compareByDescending<ResolvedAudioStream> { it.bitrateKbps in 32..HIGH_TOLERANCE_CAP_KBPS }
                .thenByDescending { it.bitrateKbps.coerceAtMost(HIGH_TARGET_MAX_KBPS) }
                .thenByDescending { codecPriority(it.codec) }
                .thenByDescending { it.bitrateKbps }
        )
    }

    private fun orderStandardQuality(candidates: List<ResolvedAudioStream>): List<ResolvedAudioStream> {
        val hasMidBand = candidates.any { it.bitrateKbps in 96..140 }
        if (hasMidBand || candidates.size < 3) {
            return candidates.sortedWith(
                compareBy<ResolvedAudioStream> { abs(it.bitrateKbps - STANDARD_TARGET_KBPS) }
                    .thenByDescending { it.bitrateKbps in 96..140 }
                    .thenByDescending { codecPriority(it.codec) }
            )
        }

        // Fallback midpoint when a track lacks a ~128 kbps stream (e.g. [48, 72, 160])
        val asc = candidates.sortedWith(
            compareBy<ResolvedAudioStream> { it.bitrateKbps }
                .thenByDescending { codecPriority(it.codec) }
        )
        val midBitrate = asc[asc.size / 2].bitrateKbps
        return asc.sortedWith(
            compareBy<ResolvedAudioStream> { abs(it.bitrateKbps - midBitrate) }
                .thenBy { abs(it.bitrateKbps - STANDARD_TARGET_KBPS) }
                .thenByDescending { codecPriority(it.codec) }
        )
    }

    private fun orderLowQuality(candidates: List<ResolvedAudioStream>): List<ResolvedAudioStream> {
        return candidates.sortedWith(
            compareByDescending<ResolvedAudioStream> { it.bitrateKbps >= 32 }
                .thenBy { it.bitrateKbps }
                .thenByDescending { codecPriority(it.codec) }
        )
    }

    private fun codecPriority(codec: String): Int = when {
        codec.equals("FLAC", ignoreCase = true) -> 4
        codec.equals("OPUS", ignoreCase = true) -> 3
        codec.equals("M4A", ignoreCase = true) || codec.equals("AAC", ignoreCase = true) -> 2
        codec.equals("MP3", ignoreCase = true) || codec.equals("WEBM", ignoreCase = true) -> 1
        else -> 0
    }
}
