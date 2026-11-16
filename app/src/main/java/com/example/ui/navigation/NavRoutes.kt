package com.example.ui.navigation

import kotlinx.serialization.Serializable

@Serializable
data object ConnectRoute

@Serializable
data object BrowserRoute

@Serializable
data class ViewerRoute(
    val endpointId: Long = 0L,
    val fileUrl: String,
    val fileName: String,
    val relativePath: String,
    val sizeDisplay: String? = null,
    val modifiedDate: String? = null,
    val rmAction: String? = null,
    val uploadAction: String? = null
)

@Serializable
data class EditorRoute(
    val endpointId: Long = 0L,
    val fileUrl: String = "",
    val fileName: String = "untitled.txt",
    val uploadAction: String,
    val rmAction: String? = null,
    val isNewFile: Boolean = true
)

@Serializable
data object TransfersRoute

@Serializable
data object SettingsRoute
