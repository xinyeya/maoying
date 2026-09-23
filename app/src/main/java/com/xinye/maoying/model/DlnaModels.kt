package com.xinye.maoying.model

import java.io.Serializable

data class DlnaService(
    val serviceType: String,
    val controlUrl: String,
) : Serializable

data class DlnaDevice(
    val friendlyName: String,
    val manufacturer: String = "",
    val modelName: String = "",
    val udn: String = "",
    val location: String,
    val avTransport: DlnaService,
    val renderingControl: DlnaService? = null,
    val connectionManager: DlnaService? = null,
) : Serializable {
    val displayName: String
        get() {
            val detail = listOf(manufacturer, modelName)
                .filter { it.isNotBlank() && !friendlyName.contains(it, ignoreCase = true) }
                .joinToString(" · ")
            return if (detail.isBlank()) friendlyName else "$friendlyName\n$detail"
        }

    val stableId: String
        get() = udn.ifBlank { location }
}

data class PositionInfo(
    val currentSeconds: Long = 0,
    val durationSeconds: Long = 0,
    val trackUri: String = "",
)
