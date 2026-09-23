package com.xinye.maoying.dlna

import com.xinye.maoying.model.CastMedia
import com.xinye.maoying.model.DlnaDevice
import com.xinye.maoying.model.PositionInfo
import org.w3c.dom.Document
import kotlin.math.max

class DlnaController(private val device: DlnaDevice) {
    private val soap = DlnaSoapClient()

    fun setMedia(media: CastMedia) {
        val metadata = buildDidlMetadata(media)
        val arguments = linkedMapOf(
            "InstanceID" to "0",
            "CurrentURI" to media.url,
            "CurrentURIMetaData" to metadata,
        )

        try {
            soap.invoke(device.avTransport, "SetAVTransportURI", arguments)
        } catch (first: Exception) {
            // 少数老设备对 DIDL-Lite metadata 很挑剔，空 metadata 反而兼容。
            val fallback = linkedMapOf(
                "InstanceID" to "0",
                "CurrentURI" to media.url,
                "CurrentURIMetaData" to "",
            )
            try {
                soap.invoke(device.avTransport, "SetAVTransportURI", fallback)
            } catch (second: Exception) {
                throw DlnaException("设备拒绝当前视频地址: ${second.message}", second)
            }
        }
    }

    fun setNextMedia(media: CastMedia): Boolean {
        val metadata = buildDidlMetadata(media)
        val arguments = linkedMapOf(
            "InstanceID" to "0",
            "NextURI" to media.url,
            "NextURIMetaData" to metadata,
        )

        return try {
            soap.invoke(device.avTransport, "SetNextAVTransportURI", arguments)
            true
        } catch (_: Exception) {
            try {
                soap.invoke(
                    device.avTransport,
                    "SetNextAVTransportURI",
                    linkedMapOf(
                        "InstanceID" to "0",
                        "NextURI" to media.url,
                        "NextURIMetaData" to "",
                    ),
                )
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    fun play() {
        soap.invoke(
            device.avTransport,
            "Play",
            linkedMapOf("InstanceID" to "0", "Speed" to "1"),
        )
    }

    fun pause() {
        soap.invoke(
            device.avTransport,
            "Pause",
            linkedMapOf("InstanceID" to "0"),
        )
    }

    fun stop() {
        soap.invoke(
            device.avTransport,
            "Stop",
            linkedMapOf("InstanceID" to "0"),
        )
    }

    fun seek(seconds: Double) {
        soap.invoke(
            device.avTransport,
            "Seek",
            linkedMapOf(
                "InstanceID" to "0",
                "Unit" to "REL_TIME",
                "Target" to secondsToDlnaTime(seconds),
            ),
        )
    }

    fun getPositionInfo(): PositionInfo {
        val document = soap.invoke(
            device.avTransport,
            "GetPositionInfo",
            linkedMapOf("InstanceID" to "0"),
        )
        return PositionInfo(
            currentSeconds = parseDlnaTime(findText(document, "RelTime")),
            durationSeconds = parseDlnaTime(findText(document, "TrackDuration")),
            trackUri = findText(document, "TrackURI"),
        )
    }

    fun getTransportState(): String {
        val document = soap.invoke(
            device.avTransport,
            "GetTransportInfo",
            linkedMapOf("InstanceID" to "0"),
        )
        return findText(document, "CurrentTransportState")
    }

    private fun buildDidlMetadata(media: CastMedia): String {
        val title = XmlSupport.escape(
            listOf(media.title, media.episode)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
                .ifBlank { "CineCast Video" }
        )
        val url = XmlSupport.escape(media.url)
        val poster = XmlSupport.escape(media.poster)
        val protocolInfo = when {
            media.url.contains(".m3u8", ignoreCase = true) -> "http-get:*:application/vnd.apple.mpegurl:*"
            media.url.contains(".mp4", ignoreCase = true) -> "http-get:*:video/mp4:*"
            else -> "http-get:*:video/*:*"
        }

        return buildString {
            append("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" ")
            append("xmlns:dc=\"http://purl.org/dc/elements/1.1/\" ")
            append("xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">")
            append("<item id=\"0\" parentID=\"-1\" restricted=\"1\">")
            append("<dc:title>$title</dc:title>")
            append("<upnp:class>object.item.videoItem</upnp:class>")
            if (poster.isNotBlank()) {
                append("<upnp:albumArtURI>$poster</upnp:albumArtURI>")
            }
            append("<res protocolInfo=\"$protocolInfo\">$url</res>")
            append("</item></DIDL-Lite>")
        }
    }

    private fun findText(document: Document, localName: String): String {
        val nodes = document.getElementsByTagNameNS("*", localName)
        return if (nodes.length > 0) nodes.item(0)?.textContent?.trim().orEmpty() else ""
    }

    private fun secondsToDlnaTime(seconds: Double): String {
        val total = max(0, seconds.toLong())
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val secs = total % 60
        return "%02d:%02d:%02d".format(hours, minutes, secs)
    }

    private fun parseDlnaTime(value: String): Long {
        val clean = value.substringBefore('.').trim()
        val parts = clean.split(':')
        if (parts.size != 3) return 0
        val hours = parts[0].toLongOrNull() ?: return 0
        val minutes = parts[1].toLongOrNull() ?: return 0
        val seconds = parts[2].toLongOrNull() ?: return 0
        return hours * 3600 + minutes * 60 + seconds
    }
}
