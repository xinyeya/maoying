package com.xinye.maoying.dlna

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.xinye.maoying.model.DlnaDevice
import com.xinye.maoying.model.DlnaService
import org.w3c.dom.Element
import java.io.BufferedInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URL
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DlnaDiscovery(private val context: Context) {

    fun discover(timeoutMs: Long): List<DlnaDevice> {
        return discover(timeoutMs, onDeviceFound = {})
    }

    /**
     * 扫描到并解析出设备后立即回调；回调发生在后台线程。
     */
    fun discover(
        timeoutMs: Long,
        onDeviceFound: (DlnaDevice) -> Unit,
    ): List<DlnaDevice> {
        val wifiManager = context.applicationContext
            .getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock("CineCast:SSDP")?.apply {
            setReferenceCounted(false)
            acquire()
        }

        val devices = Collections.synchronizedList(mutableListOf<DlnaDevice>())
        val seenLocations = Collections.synchronizedSet(mutableSetOf<String>())
        val seenDeviceIds = Collections.synchronizedSet(mutableSetOf<String>())
        val parserPool = Executors.newFixedThreadPool(3)

        try {
            val address = InetAddress.getByName(SSDP_HOST)
            val deadline = System.currentTimeMillis() + timeoutMs

            DatagramSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(0))
                socket.soTimeout = RECEIVE_TIMEOUT_MS

                SEARCH_TARGETS.forEach { target ->
                    val payload = buildSearchMessage(target).toByteArray(Charsets.UTF_8)
                    repeat(2) {
                        socket.send(DatagramPacket(payload, payload.size, address, SSDP_PORT))
                    }
                }

                val buffer = ByteArray(16 * 1024)
                while (System.currentTimeMillis() < deadline) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: java.net.SocketTimeoutException) {
                        continue
                    }

                    val response = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    val location = parseHeaders(response)["location"]?.trim()
                    if (
                        location.isNullOrBlank() ||
                        !location.startsWith("http", ignoreCase = true) ||
                        !seenLocations.add(location)
                    ) {
                        continue
                    }

                    parserPool.execute {
                        val device = runCatching { loadDevice(location) }
                            .onFailure { Log.w(TAG, "解析设备失败: $location", it) }
                            .getOrNull()
                            ?: return@execute

                        if (seenDeviceIds.add(device.stableId)) {
                            devices += device
                            runCatching { onDeviceFound(device) }
                                .onFailure { Log.w(TAG, "设备回调失败: ${device.friendlyName}", it) }
                        }
                    }
                }
            }
        } finally {
            parserPool.shutdown()
            runCatching {
                parserPool.awaitTermination(HTTP_TIMEOUT_MS + 1_000L, TimeUnit.MILLISECONDS)
            }

            if (multicastLock?.isHeld == true) {
                multicastLock.release()
            }
        }

        return synchronized(devices) {
            devices.distinctBy { it.stableId }
        }
    }

    private fun buildSearchMessage(searchTarget: String): String = buildString {
        append("M-SEARCH * HTTP/1.1\r\n")
        append("HOST: $SSDP_HOST:$SSDP_PORT\r\n")
        append("MAN: \"ssdp:discover\"\r\n")
        append("MX: 2\r\n")
        append("ST: $searchTarget\r\n")
        append("USER-AGENT: CineCast/1.0 Android\r\n")
        append("\r\n")
    }

    private fun parseHeaders(response: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        response.split("\r\n", "\n").drop(1).forEach { line ->
            val index = line.indexOf(':')
            if (index > 0) {
                val key = line.substring(0, index).trim().lowercase(Locale.US)
                val value = line.substring(index + 1).trim()
                map[key] = value
            }
        }
        return map
    }

    private fun loadDevice(location: String): DlnaDevice? {
        val connection = (URL(location).openConnection() as HttpURLConnection).apply {
            connectTimeout = HTTP_TIMEOUT_MS
            readTimeout = HTTP_TIMEOUT_MS
            requestMethod = "GET"
            setRequestProperty("User-Agent", "CineCast/1.0 Android")
            instanceFollowRedirects = true
        }

        try {
            val code = connection.responseCode
            if (code !in 200..299) return null

            BufferedInputStream(connection.inputStream).use { input ->
                val document = XmlSupport.parse(input)
                val devices = document.getElementsByTagNameNS("*", "device")
                for (index in 0 until devices.length) {
                    val element = devices.item(index) as? Element ?: continue
                    val deviceType = childText(element, "deviceType")
                    if (!deviceType.contains("MediaRenderer", ignoreCase = true)) continue

                    val services = parseServices(element, location)
                    val avTransport = services.firstOrNull {
                        it.serviceType.contains(":AVTransport:", ignoreCase = true)
                    } ?: continue

                    return DlnaDevice(
                        friendlyName = childText(element, "friendlyName").ifBlank { "DLNA 播放设备" },
                        manufacturer = childText(element, "manufacturer"),
                        modelName = childText(element, "modelName"),
                        udn = childText(element, "UDN"),
                        location = location,
                        avTransport = avTransport,
                        renderingControl = services.firstOrNull {
                            it.serviceType.contains(":RenderingControl:", ignoreCase = true)
                        },
                        connectionManager = services.firstOrNull {
                            it.serviceType.contains(":ConnectionManager:", ignoreCase = true)
                        },
                    )
                }
            }
        } finally {
            connection.disconnect()
        }
        return null
    }

    private fun parseServices(device: Element, location: String): List<DlnaService> {
        val result = mutableListOf<DlnaService>()
        val serviceNodes = device.getElementsByTagNameNS("*", "service")
        val baseUri = URI(location)

        for (index in 0 until serviceNodes.length) {
            val serviceElement = serviceNodes.item(index) as? Element ?: continue
            val serviceType = childText(serviceElement, "serviceType")
            val controlUrl = childText(serviceElement, "controlURL")
            if (serviceType.isBlank() || controlUrl.isBlank()) continue

            val resolved = runCatching { baseUri.resolve(controlUrl).toString() }
                .getOrDefault(controlUrl)
            result += DlnaService(serviceType = serviceType, controlUrl = resolved)
        }
        return result
    }

    private fun childText(parent: Element, localName: String): String {
        val nodes = parent.getElementsByTagNameNS("*", localName)
        return if (nodes.length > 0) nodes.item(0)?.textContent?.trim().orEmpty() else ""
    }

    companion object {
        private const val TAG = "CineCastDiscovery"
        private const val SSDP_HOST = "239.255.255.250"
        private const val SSDP_PORT = 1900
        private const val RECEIVE_TIMEOUT_MS = 450
        private const val HTTP_TIMEOUT_MS = 3_500

        private val SEARCH_TARGETS = listOf(
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            "urn:schemas-upnp-org:device:MediaRenderer:2",
            "ssdp:all",
        )
    }
}
