package com.example.data.source.innertube

import com.example.data.model.ResolvedAudioStream

/**
 * Cleanly separates playback stream resolution (`/youtubei/v1/player` + client fallbacks + probing)
 * from catalog metadata browsing/searching (`/youtubei/v1/search`, `/youtubei/v1/browse`).
 *
 * Updating headers, `clientName`, `clientVersion`, or fallback profiles inside an
 * [AudioStreamResolver] implementation will never affect search or browse endpoints.
 */
interface AudioStreamResolver {
    fun resolveStream(
        videoId: String,
        trackId: String,
        excludedUrls: Set<String> = emptySet()
    ): ResolvedAudioStream
}

/**
 * Client identity profile sent inside `context.client` and HTTP headers when calling
 * `/youtubei/v1/player`.
 */
data class InnerTubePlayerProfile(
    val clientId: String,
    val clientName: String,
    val clientVersion: String,
    val userAgent: String,
    val playerHost: String = "https://www.youtube.com",
    val isNativeMobile: Boolean = true,
    val androidSdkVersion: Int? = null,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val osName: String? = null,
    val osVersion: String? = null,
    val embedUrl: String? = null
)
