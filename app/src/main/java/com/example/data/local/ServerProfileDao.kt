package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ServerProfileDao {
    @Query("SELECT * FROM server_profiles ORDER BY lastConnectedAt DESC")
    fun observeAll(): Flow<List<ServerProfile>>

    @Query("SELECT * FROM server_profiles WHERE baseUrl = :baseUrl LIMIT 1")
    suspend fun findByUrl(baseUrl: String): ServerProfile?

    @Query("SELECT * FROM server_profiles WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): ServerProfile?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(profile: ServerProfile): Long

    @Update
    suspend fun update(profile: ServerProfile)

    @Query("UPDATE server_profiles SET lastConnectedAt = :timestamp, lastPath = :lastPath WHERE id = :id")
    suspend fun touchLastConnected(id: Long, timestamp: Long, lastPath: String)

    @Query("DELETE FROM server_profiles WHERE id = :id")
    suspend fun deleteById(id: Long)
}
