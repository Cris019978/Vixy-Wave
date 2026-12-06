package com.example.data.source

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.example.data.model.AudioSourceType
import com.example.data.model.Track
import com.example.playback.CacheManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class TrackDetailedInfo(
    val year: String,
    val codec: String,
    val bitrate: String,
    val fileSize: String,
    val localPath: String
)

/**
 * Off-main-thread metadata and local storage path inspector for the currently playing [Track].
 * Queries MediaStore columns (YEAR, SIZE, DATA, RELATIVE_PATH, DISPLAY_NAME, MIME_TYPE, BITRATE),
 * falls back safely to MediaMetadataRetriever for embedded audio tags, and inspects SimpleCache
 * metrics for offline-cached remote tracks.
 */
object TrackMetadataInspector {

    suspend fun inspect(context: Context, track: Track): TrackDetailedInfo = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (track.sourceType == AudioSourceType.LOCAL) {
            inspectLocalTrack(appContext, track)
        } else {
            inspectRemoteTrack(appContext, track)
        }
    }

    private fun inspectLocalTrack(context: Context, track: Track): TrackDetailedInfo {
        val uri = track.parsedUri()
        var yearInt: Int? = null
        var sizeBytes: Long? = null
        var dataPath: String? = null
        var relativePath: String? = null
        var displayName: String? = null
        var mimeType: String? = null
        var bitrateKbps: Int? = track.bitrateKbps?.takeIf { it > 0 }

        if (uri.scheme == "content") {
            val projection = buildList {
                add(MediaStore.Audio.Media.YEAR)
                add(MediaStore.Audio.Media.SIZE)
                @Suppress("DEPRECATION")
                add(MediaStore.Audio.Media.DATA)
                add(MediaStore.Audio.Media.DISPLAY_NAME)
                add(MediaStore.Audio.Media.MIME_TYPE)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    add(MediaStore.Audio.Media.RELATIVE_PATH)
                    add(MediaStore.Audio.Media.BITRATE)
                }
            }.toTypedArray()

            runCatching {
                context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        yearInt = cursor.getIntOrNull(MediaStore.Audio.Media.YEAR)?.takeIf { it in 1000..2999 }
                        sizeBytes = cursor.getLongOrNull(MediaStore.Audio.Media.SIZE)?.takeIf { it > 0L }
                        @Suppress("DEPRECATION")
                        dataPath = cursor.getStringOrNull(MediaStore.Audio.Media.DATA)?.takeIf { it.isNotBlank() }
                        displayName = cursor.getStringOrNull(MediaStore.Audio.Media.DISPLAY_NAME)
                        mimeType = cursor.getStringOrNull(MediaStore.Audio.Media.MIME_TYPE)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            relativePath = cursor.getStringOrNull(MediaStore.Audio.Media.RELATIVE_PATH)
                            if (bitrateKbps == null) {
                                val bps = cursor.getIntOrNull(MediaStore.Audio.Media.BITRATE) ?: 0
                                if (bps > 0) bitrateKbps = bps / 1000
                            }
                        }
                    }
                }
            }

            if (sizeBytes == null) {
                sizeBytes = runCatching {
                    context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                        afd.length.takeIf { it > 0L }
                    }
                }.getOrNull()
            }
        } else if (uri.scheme == "file") {
            val filePath = uri.path
            if (!filePath.isNullOrBlank()) {
                dataPath = filePath
                val file = File(filePath)
                if (file.exists() && file.length() > 0L) {
                    sizeBytes = file.length()
                }
            }
        }

        if (yearInt == null || bitrateKbps == null) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                if (yearInt == null) {
                    val yearRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)
                        ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
                    yearInt = extractFourDigitYear(yearRaw)
                }
                if (bitrateKbps == null) {
                    val bps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                        ?.toLongOrNull()
                    if (bps != null && bps > 0L) {
                        bitrateKbps = (bps / 1000L).toInt().coerceAtLeast(1)
                    }
                }
            } catch (_: Throwable) {
                // Ignore unsupported retriever metadata quietly
            } finally {
                runCatching { retriever.release() }
            }
        }

        val resolvedCodec = resolveCodecLabel(track.codec, mimeType, dataPath ?: displayName)
        val resolvedPath = buildLocalDisplayPath(
            directDataPath = dataPath,
            relativePath = relativePath,
            displayName = displayName,
            fallbackUri = uri.toString()
        )

        return TrackDetailedInfo(
            year = formatYear(yearInt, track.album),
            codec = resolvedCodec,
            bitrate = formatBitrate(bitrateKbps),
            fileSize = formatFileSize(sizeBytes),
            localPath = resolvedPath
        )
    }

    private fun inspectRemoteTrack(context: Context, track: Track): TrackDetailedInfo {
        val cachedBytes = CacheManager.getTrackCachedBytes(context, track.id)
        val isCached = track.isCachedOffline || cachedBytes > 0L
        val cacheDir = CacheManager.getCacheDirectoryPath(context)
        val sizeText = when {
            cachedBytes > 0L -> formatFileSize(cachedBytes)
            track.isCachedOffline -> "En caché offline"
            else -> "Streaming (sin descarga)"
        }
        val pathText = when {
            isCached -> "$cacheDir/${track.id}"
            else -> track.uri
        }

        return TrackDetailedInfo(
            year = formatYear(null, track.album, track.title),
            codec = resolveCodecLabel(track.codec, null, null),
            bitrate = formatBitrate(track.bitrateKbps),
            fileSize = sizeText,
            localPath = pathText
        )
    }

    internal fun formatYear(year: Int?, vararg fallbackTexts: String): String {
        if (year != null && year in 1900..2099) {
            return year.toString()
        }
        fallbackTexts.forEach { text ->
            val extracted = extractFourDigitYear(text)
            if (extracted != null) return extracted.toString()
        }
        return "N/D"
    }

    internal fun extractFourDigitYear(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val match = YEAR_REGEX.find(raw) ?: return null
        return match.value.toIntOrNull()?.takeIf { it in 1900..2099 }
    }

    internal fun resolveCodecLabel(trackCodec: String, mimeType: String?, fileNameOrPath: String?): String {
        val cleanedTrackCodec = trackCodec.trim().uppercase(Locale.US)
        if (cleanedTrackCodec.isNotBlank() && cleanedTrackCodec != "AUDIO") {
            return when (cleanedTrackCodec) {
                "MPEG" -> "MP3"
                "MP4" -> "AAC / M4A"
                "X-FLAC" -> "FLAC"
                else -> cleanedTrackCodec
            }
        }
        val mimeSub = mimeType?.substringAfter('/', "")?.trim()?.uppercase(Locale.US).orEmpty()
        if (mimeSub.isNotBlank()) {
            return when (mimeSub) {
                "MPEG" -> "MP3"
                "X-FLAC", "FLAC" -> "FLAC"
                "MP4", "AAC" -> "AAC"
                "OGG" -> "OGG"
                "WEBM" -> "OPUS"
                else -> mimeSub
            }
        }
        val ext = fileNameOrPath?.substringAfterLast('.', "")?.trim()?.uppercase(Locale.US).orEmpty()
        return if (ext.isNotBlank() && ext.length <= 6) ext else "AUDIO"
    }

    internal fun formatBitrate(bitrateKbps: Int?): String {
        return if (bitrateKbps != null && bitrateKbps > 0) {
            "$bitrateKbps kbps"
        } else {
            "N/D"
        }
    }

    internal fun formatFileSize(bytes: Long?): String {
        if (bytes == null || bytes <= 0L) return "N/D"
        val kb = bytes / 1024.0
        if (kb < 1024.0) {
            return String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
        }
        val mb = kb / 1024.0
        if (mb < 1024.0) {
            return String.format(Locale.US, "%.1f MB", mb)
        }
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    internal fun buildLocalDisplayPath(
        directDataPath: String?,
        relativePath: String?,
        displayName: String?,
        fallbackUri: String
    ): String {
        if (!directDataPath.isNullOrBlank()) {
            return directDataPath.trim()
        }
        val cleanRel = relativePath?.trim()?.trimStart('/')?.trimEnd('/').orEmpty()
        val cleanName = displayName?.trim()?.trimStart('/').orEmpty()
        return when {
            cleanRel.isNotBlank() && cleanName.isNotBlank() -> "/storage/emulated/0/$cleanRel/$cleanName"
            cleanRel.isNotBlank() -> "/storage/emulated/0/$cleanRel"
            cleanName.isNotBlank() -> "/storage/emulated/0/$cleanName"
            else -> fallbackUri
        }
    }

    private fun android.database.Cursor.getIntOrNull(column: String): Int? {
        val idx = getColumnIndex(column)
        if (idx < 0 || isNull(idx)) return null
        return getInt(idx)
    }

    private fun android.database.Cursor.getLongOrNull(column: String): Long? {
        val idx = getColumnIndex(column)
        if (idx < 0 || isNull(idx)) return null
        return getLong(idx)
    }

    private fun android.database.Cursor.getStringOrNull(column: String): String? {
        val idx = getColumnIndex(column)
        if (idx < 0 || isNull(idx)) return null
        return getString(idx)
    }

    private val YEAR_REGEX = Regex("\\b(19\\d{2}|20\\d{2})\\b")
}
