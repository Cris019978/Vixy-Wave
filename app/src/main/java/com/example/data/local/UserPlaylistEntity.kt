package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Entity(tableName = "user_playlists")
data class UserPlaylistEntity(
    @PrimaryKey val id: String,
    val name: String,
    val trackIdsJson: String,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

object UserPlaylistCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encodeTrackIds(trackIds: List<String>): String {
        return json.encodeToString(trackIds.distinct())
    }

    fun decodeTrackIds(rawJson: String): List<String> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<String>>(rawJson)
        }.getOrDefault(emptyList())
    }
}
