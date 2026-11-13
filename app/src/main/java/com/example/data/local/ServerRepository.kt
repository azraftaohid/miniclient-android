package com.example.data.local

import kotlinx.coroutines.flow.Flow

class ServerRepository(private val dao: ServerProfileDao) {
    val savedServers: Flow<List<ServerProfile>> = dao.observeAll()

    suspend fun saveOrUpdate(profile: ServerProfile): Long {
        if (profile.id != 0L) {
            dao.update(profile)
            return profile.id
        }
        val existing = dao.findByUrl(profile.baseUrl)
        return if (existing != null) {
            val updated = profile.copy(
                id = existing.id,
                lastConnectedAt = System.currentTimeMillis()
            )
            dao.update(updated)
            existing.id
        } else {
            dao.insert(profile)
        }
    }

    suspend fun findById(id: Long): ServerProfile? = dao.findById(id)

    suspend fun touchLastConnected(id: Long, lastPath: String) {
        if (id != 0L) {
            dao.touchLastConnected(id, System.currentTimeMillis(), lastPath)
        }
    }

    suspend fun delete(id: Long) {
        dao.deleteById(id)
    }
}
