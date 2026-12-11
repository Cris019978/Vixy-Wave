package com.vixy.audio.codec

import com.example.BuildConfig
import com.vixy.core.model.AudioStreamCandidate
import java.net.URLDecoder
import java.util.Locale

/**
 * Result of honest audio codec detection across explicit codec tags, MIME types, and URLs.
 */
data class DetectedCodec(
    val canonicalName: String,
    val isLossless: Boolean,
    val isKnown: Boolean,
    val rawHint: String? = null
)

/**
 * Evaluates explicit codec strings, MIME types, and stream URLs/extensions without ever
 * fabricating a default codec or picking `streams.first()` blindly.
 */
object CodecDetector {

    private val PLACEHOLDER_VALUES = setOf("", "audio", "auto", "unknown", "n/d", "stream")

    fun detect(
        explicitCodec: String? = null,
        mimeType: String? = null,
        urlOrExtension: String? = null,
        isDebug: Boolean = BuildConfig.DEBUG
    ): DetectedCodec {
        val cleanExplicit = explicitCodec?.trim()?.takeIf {
            it.isNotBlank() && it.lowercase(Locale.ROOT) !in PLACEHOLDER_VALUES
        }
        val cleanMime = mimeType?.trim()?.takeIf { it.isNotBlank() }
        val cleanUrl = urlOrExtension?.trim()?.takeIf { it.isNotBlank() }

        // 1. Explicit codec parameter inside MIME (e.g. audio/mp4; codecs="mp4a.40.2" or audio/webm; codecs="opus")
        extractMimeCodecParam(cleanMime)?.let { paramCodec ->
            matchKnownToken(paramCodec)?.let { return it }
        }

        // 2. Explicit codec field provided by extractor/metadata
        if (cleanExplicit != null) {
            matchKnownToken(cleanExplicit)?.let { return it }
        }

        // 3. MIME type inspection (mp4a / aac / m4a -> AAC, opus / webm -> Opus, flac -> FLAC, mp3 -> MP3)
        if (cleanMime != null) {
            matchKnownToken(cleanMime)?.let { return it }
        }

        // 4. URL query mime / file extension inspection
        if (cleanUrl != null) {
            detectFromUrlOrExtension(cleanUrl)?.let { return it }
        }

        // 5. Unknown codec: NEVER disguise as AAC/Opus. Expose raw hint in debug builds.
        val rawValue = cleanExplicit
            ?: cleanMime
            ?: extractExtensionOrMimeFromUrl(cleanUrl)

        return DetectedCodec(
            canonicalName = if (isDebug && !rawValue.isNullOrBlank()) rawValue else "UNKNOWN",
            isLossless = false,
            isKnown = false,
            rawHint = rawValue
        )
    }

    /**
     * Evaluates ALL received [AudioStreamCandidate] items (never blindly taking `first()`),
     * resolving honest `codec` and `isLossless` flags for every candidate before scoring.
     */
    fun evaluateCandidates(
        candidates: List<AudioStreamCandidate>,
        isDebug: Boolean = BuildConfig.DEBUG
    ): List<AudioStreamCandidate> {
        return candidates.map { candidate ->
            val detected = detect(
                explicitCodec = candidate.codec,
                mimeType = candidate.mimeType,
                urlOrExtension = candidate.streamUrl,
                isDebug = isDebug
            )
            candidate.copy(
                codec = detected.canonicalName,
                isLossless = candidate.isLossless || detected.isLossless
            )
        }
    }

    private fun matchKnownToken(raw: String): DetectedCodec? {
        val lower = raw.lowercase(Locale.ROOT)
        return when {
            lower.contains("flac") -> DetectedCodec("FLAC", isLossless = true, isKnown = true, rawHint = raw)
            lower.contains("alac") -> DetectedCodec("ALAC", isLossless = true, isKnown = true, rawHint = raw)
            lower.contains("wav") || lower.contains("lpcm") || lower.contains("pcm") ->
                DetectedCodec("WAV", isLossless = true, isKnown = true, rawHint = raw)
            lower.contains("opus") || lower.contains("webm") ->
                DetectedCodec("Opus", isLossless = false, isKnown = true, rawHint = raw)
            lower.contains("mp4a.40.34") || lower.contains("mp3") || lower.contains("mpeg") ->
                DetectedCodec("MP3", isLossless = false, isKnown = true, rawHint = raw)
            lower.contains("mp4a") || lower.contains("aac") || lower.contains("m4a") ||
                lower.contains("audio/mp4") || lower.contains("video/mp4") ->
                DetectedCodec("AAC", isLossless = false, isKnown = true, rawHint = raw)
            lower.contains("vorbis") || lower.contains("ogg") ->
                DetectedCodec("Vorbis", isLossless = false, isKnown = true, rawHint = raw)
            else -> null
        }
    }

    private fun extractMimeCodecParam(mimeType: String?): String? {
        if (mimeType.isNullOrBlank()) return null
        val match = CODECS_PARAM_REGEX.find(mimeType) ?: return null
        return match.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun detectFromUrlOrExtension(urlOrExt: String): DetectedCodec? {
        val decoded = runCatching { URLDecoder.decode(urlOrExt, "UTF-8") }.getOrDefault(urlOrExt)
        // Check `mime=` query parameter if present (common in googlevideo URLs)
        val mimeQuery = MIME_QUERY_REGEX.find(decoded)?.groupValues?.getOrNull(1)
        if (!mimeQuery.isNullOrBlank()) {
            matchKnownToken(mimeQuery)?.let { return it }
        }
        val ext = extractExtension(decoded)
        if (!ext.isNullOrBlank()) {
            matchKnownToken(ext)?.let { return it }
        }
        return null
    }

    private fun extractExtensionOrMimeFromUrl(urlOrExt: String?): String? {
        if (urlOrExt.isNullOrBlank()) return null
        val decoded = runCatching { URLDecoder.decode(urlOrExt, "UTF-8") }.getOrDefault(urlOrExt)
        MIME_QUERY_REGEX.find(decoded)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { return it }
        return extractExtension(decoded)
    }

    private fun extractExtension(raw: String): String? {
        val withoutQuery = raw.substringBefore('?').substringBefore('#')
        val lastSegment = withoutQuery.substringAfterLast('/', withoutQuery)
        val ext = if ('.' in lastSegment) {
            lastSegment.substringAfterLast('.')
        } else if (!raw.contains('/') && !raw.contains(':') && raw.length <= 8) {
            raw
        } else {
            ""
        }
        return ext.trim().takeIf { it.isNotBlank() && it.length <= 8 }
    }

    private val CODECS_PARAM_REGEX = Regex("""codecs\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE)
    private val MIME_QUERY_REGEX = Regex("""[?&]mime=([^&]+)""", RegexOption.IGNORE_CASE)
}
