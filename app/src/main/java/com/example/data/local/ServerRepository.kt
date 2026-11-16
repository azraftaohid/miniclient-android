package com.example.data.local

import com.example.data.network.MiniserveClient
import kotlinx.coroutines.flow.Flow

class ServerRepository(private val dao: ServerProfileDao) {
    val savedServers: Flow<List<ServerProfile>> = dao.observeAll()

    suspend fun saveOrUpdate(profile: ServerProfile): Long {
        val normalizedUrl = MiniserveClient.normalizeEndpointUrl(profile.baseUrl)
        val normalizedProfile = profile.copy(baseUrl = normalizedUrl)
        val existingByUrl = dao.findByUrl(normalizedUrl)

        if (normalizedProfile.id != 0L) {
            if (existingByUrl != null && existingByUrl.id != normalizedProfile.id) {
                dao.deleteById(existingByUrl.id)
            }
            dao.update(normalizedProfile)
            return normalizedProfile.id
        }

        return if (existingByUrl != null) {
            val updated = normalizedProfile.copy(
                id = existingByUrl.id,
                lastConnectedAt = System.currentTimeMillis()
            )
            dao.update(updated)
            existingByUrl.id
        } else {
            dao.insert(normalizedProfile)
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
