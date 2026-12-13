package com.vixy.audio.resolver

import com.vixy.audio.codec.CodecDetector
import com.vixy.audio.scoring.AudioScorer
import com.vixy.core.model.AudioResolver
import com.vixy.core.model.AudioStreamCandidate
import com.vixy.core.model.ResolvedAudio
import com.vixy.core.model.VixyTrack

class LocalLibraryResolver(
    private val findLocalUri: suspend (VixyTrack) -> String?
) : AudioResolver {
    override suspend fun resolve(track: VixyTrack): ResolvedAudio? {
        val uri = findLocalUri(track) ?: return null
        val detected = CodecDetector.detect(urlOrExtension = uri)
        val isLossless = detected.isLossless ||
            uri.endsWith(".flac", ignoreCase = true) ||
            uri.endsWith(".wav", ignoreCase = true)
        return ResolvedAudio.Ready(
            uriOrUrl = uri,
            qualityLabel = if (isLossless) "Local ${detected.canonicalName}" else "Local",
            isLossless = isLossless
        )
    }
}

class ScoredStreamResolver(
    private val tierName: String,
    private val preferLossless: Boolean,
    private val fetchCandidates: suspend (VixyTrack) -> List<AudioStreamCandidate>
) : AudioResolver {

    override suspend fun resolve(track: VixyTrack): ResolvedAudio? {
        val rawCandidates = runCatching { fetchCandidates(track) }.getOrElse { return null }
        if (rawCandidates.isEmpty()) return null

        val evaluated = CodecDetector.evaluateCandidates(rawCandidates)
        val filtered = if (preferLossless) {
            evaluated.filter { it.isLossless || it.codec.equals("FLAC", ignoreCase = true) }
        } else {
            evaluated
        }

        val best = AudioScorer.selectBestStream(track, filtered.ifEmpty { evaluated }) ?: return null
        val label = if (best.isLossless || best.codec.equals("FLAC", ignoreCase = true)) {
            best.codec
        } else {
            "${best.codec} ${best.bitrateKbps}k"
        }

        return ResolvedAudio.Ready(
            uriOrUrl = best.streamUrl,
            qualityLabel = if (best.isLossless) label else "$label ($tierName)",
            isLossless = best.isLossless
        )
    }
}

class CascadingAudioResolver(
    private val localResolver: AudioResolver,
    private val highQualityResolver: AudioResolver,
    private val opusFallbackResolver: AudioResolver,
    private val directStreamResolver: AudioResolver? = null
) {
    suspend fun resolveForTrack(track: VixyTrack): ResolvedAudio {
        // 1. Archivo local primero (sin red, soporta lossless local si existe)
        localResolver.resolve(track)?.let { return it }

        // 2. Stream directo de fuente abierta (ej. Audius /v1/tracks/{id}/stream) si aplica
        directStreamResolver?.let { resolver ->
            runCatching { resolver.resolve(track) }
                .getOrNull()
                ?.let { return it }
        }

        // 3. Intento de máxima calidad (FLAC / mayor fidelidad)
        runCatching { highQualityResolver.resolve(track) }
            .getOrNull()
            ?.let { return it }

        // 4. Fallback automático a flujo ligero / Opus si falla o no hay alta calidad
        runCatching { opusFallbackResolver.resolve(track) }
            .getOrNull()
            ?.let { return it }

        return ResolvedAudio.Unavailable("Sin fuente de audio disponible para '${track.title}'.")
    }
}
