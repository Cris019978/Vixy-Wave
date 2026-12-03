package com.example.data.source.innertube

import kotlinx.serialization.Serializable

/**
 * Pure-Kotlin kotlinx.serialization DTOs for YouTube / YouTube Music InnerTube APIs
 * and open-source Piped/Invidious fallback endpoints. Zero JS engine or JNI required.
 */

@Serializable
data class InnerTubeClientDto(
    val clientName: String,
    val clientVersion: String,
    val hl: String = "es",
    val gl: String = "ES",
    val androidSdkVersion: Int? = null,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val osName: String? = null,
    val osVersion: String? = null
)

@Serializable
data class InnerTubeThirdPartyDto(
    val embedUrl: String
)

@Serializable
data class InnerTubeContextDto(
    val client: InnerTubeClientDto,
    val thirdParty: InnerTubeThirdPartyDto? = null
)

@Serializable
data class InnerTubeSearchRequest(
    val context: InnerTubeContextDto,
    val query: String? = null,
    val params: String? = null,
    val continuation: String? = null
)

@Serializable
data class InnerTubeBrowseRequest(
    val context: InnerTubeContextDto,
    val browseId: String? = null,
    val params: String? = null,
    val continuation: String? = null
)

@Serializable
data class InnerTubePlayerRequest(
    val context: InnerTubeContextDto,
    val videoId: String,
    val contentCheckOk: Boolean = true,
    val racyCheckOk: Boolean = true
)

@Serializable
data class InnerTubePlayerResponse(
    val playabilityStatus: PlayabilityStatusDto? = null,
    val streamingData: StreamingDataDto? = null
)

@Serializable
data class PlayabilityStatusDto(
    val status: String? = null,
    val reason: String? = null
)

@Serializable
data class StreamingDataDto(
    val expiresInSeconds: String? = null,
    val formats: List<AdaptiveFormatDto> = emptyList(),
    val adaptiveFormats: List<AdaptiveFormatDto> = emptyList()
)

@Serializable
data class AdaptiveFormatDto(
    val itag: Int? = null,
    val url: String? = null,
    val mimeType: String? = null,
    val bitrate: Long? = null,
    val averageBitrate: Long? = null,
    val audioSampleRate: String? = null
)

@Serializable
data class PipedStreamResponse(
    val audioStreams: List<PipedAudioStreamDto> = emptyList()
)

@Serializable
data class PipedAudioStreamDto(
    val url: String? = null,
    val mimeType: String? = null,
    val format: String? = null,
    val codec: String? = null,
    val bitrate: Long? = null,
    val videoOnly: Boolean = false
)

@Serializable
data class PipedSearchResponse(
    val items: List<PipedSearchItemDto> = emptyList()
)

@Serializable
data class PipedSearchItemDto(
    val url: String? = null,
    val title: String? = null,
    val uploaderName: String? = null,
    val duration: Long = 0L,
    val thumbnail: String? = null
)

@Serializable
data class InvidiousVideoResponse(
    val adaptiveFormats: List<InvidiousFormatDto> = emptyList()
)

@Serializable
data class InvidiousFormatDto(
    val type: String? = null,
    val bitrate: String? = null,
    val url: String? = null
)
