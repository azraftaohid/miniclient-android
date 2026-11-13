package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.data.model.EndpointConnection

@Entity(tableName = "server_profiles")
data class ServerProfile(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val baseUrl: String,
    val username: String = "",
    val password: String = "",
    val allowInsecureTls: Boolean = false,
    val lastConnectedAt: Long = System.currentTimeMillis(),
    val lastPath: String = "/"
) {
    fun toEndpointConnection(): EndpointConnection = EndpointConnection(
        id = id,
        name = name,
        baseUrl = baseUrl,
        username = username,
        password = password,
        allowInsecureTls = allowInsecureTls
    )
}
