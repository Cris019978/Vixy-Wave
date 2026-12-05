package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackDao {
    @Query("SELECT * FROM tracks ORDER BY sourceType ASC, title ASC")
    fun observeAllTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE playCount > 0 ORDER BY playCount DESC, lastPlayedAtMs DESC LIMIT :limit")
    fun observeMostPlayed(limit: Int = 12): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE playCount > 0 ORDER BY playCount DESC, lastPlayedAtMs DESC LIMIT :limit")
    suspend fun getMostPlayedSnapshot(limit: Int = 5): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE sourceType = 'LOCAL' ORDER BY title ASC LIMIT :limit")
    suspend fun getLocalSampleSnapshot(limit: Int = 5): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun getTrackById(trackId: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE id IN (:trackIds)")
    suspend fun getTracksByIds(trackIds: List<String>): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE sourceType = :sourceType")
    suspend fun getTracksBySourceSnapshot(sourceType: String): List<TrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTracks(tracks: List<TrackEntity>)

    @Query("DELETE FROM tracks WHERE sourceType = :sourceType")
    suspend fun deleteBySourceType(sourceType: String)

    @Query("UPDATE tracks SET playCount = playCount + 1, lastPlayedAtMs = :playedAtMs WHERE id = :trackId")
    suspend fun incrementPlayCount(trackId: String, playedAtMs: Long)

    @Query("UPDATE tracks SET isCachedOffline = :cached WHERE id = :trackId")
    suspend fun updateCachedState(trackId: String, cached: Boolean)

    @Query("UPDATE tracks SET isFavorite = :favorite WHERE id = :trackId")
    suspend fun setFavorite(trackId: String, favorite: Boolean)

    @Query("UPDATE tracks SET isCachedOffline = 0 WHERE sourceType = 'REMOTE_FREE'")
    suspend fun clearRemoteCachedFlags()

    @Query("DELETE FROM tracks WHERE id LIKE 'fa_%' OR providerId = 'free_archive'")
    suspend fun deleteLegacyDemoTracks()
}
