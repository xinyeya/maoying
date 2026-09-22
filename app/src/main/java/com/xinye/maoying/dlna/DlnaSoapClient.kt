package com.xinye.maoying.dlna

import com.xinye.maoying.model.DlnaService
import org.w3c.dom.Document
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL

internal class DlnaSoapClient {

    fun invoke(
        service: DlnaService,
        action: String,
        arguments: LinkedHashMap<String, String> = linkedMapOf(),
    ): Document {
        val body = buildEnvelope(service.serviceType, action, arguments)
        val bytes = body.toByteArray(Charsets.UTF_8)

        val connection = (URL(service.controlUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            setRequestProperty("SOAPACTION", "\"${service.serviceType}#$action\"")
            setRequestProperty("Connection", "close")
            setRequestProperty("User-Agent", "CineCast/1.0 Android")
            setFixedLengthStreamingMode(bytes.size)
        }

        try {
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val responseBytes = stream?.use { BufferedInputStream(it).readBytes() } ?: ByteArray(0)

            if (code !in 200..299) {
                val text = responseBytes.toString(Charsets.UTF_8)
                throw DlnaException("$action 请求失败 HTTP $code: ${text.take(600)}")
            }

            if (responseBytes.isEmpty()) {
                return XmlSupport.parse(ByteArrayInputStream(EMPTY_SOAP_RESPONSE.toByteArray()))
            }
            return XmlSupport.parse(ByteArrayInputStream(responseBytes))
        } finally {
            connection.disconnect()
        }
    }

    private fun buildEnvelope(
        serviceType: String,
        action: String,
        arguments: LinkedHashMap<String, String>,
    ): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">")
        append("<s:Body>")
        append("<u:$action xmlns:u=\"")
        append(XmlSupport.escape(serviceType))
        append("\">")
        arguments.forEach { (key, value) ->
            append("<$key>")
            append(XmlSupport.escape(value))
            append("</$key>")
        }
        append("</u:$action>")
        append("</s:Body>")
        append("</s:Envelope>")
    }

    companion object {
        private const val TIMEOUT_MS = 5_000
        private const val EMPTY_SOAP_RESPONSE =
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body/></s:Envelope>"
    }
}

class DlnaException(message: String, cause: Throwable? = null) : Exception(message, cause)
