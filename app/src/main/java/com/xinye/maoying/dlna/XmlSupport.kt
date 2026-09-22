package com.xinye.maoying.dlna

import org.w3c.dom.Document
import java.io.InputStream
import javax.xml.parsers.DocumentBuilderFactory

internal object XmlSupport {
    fun parse(inputStream: InputStream): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            try {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            } catch (_: Exception) {
                // 某些 Android XML 实现不支持该 feature，忽略即可。
            }
        }
        return factory.newDocumentBuilder().parse(inputStream)
    }

    fun escape(value: String): String = buildString(value.length + 16) {
        value.forEach { char ->
            append(
                when (char) {
                    '&' -> "&amp;"
                    '<' -> "&lt;"
                    '>' -> "&gt;"
                    '"' -> "&quot;"
                    '\'' -> "&apos;"
                    else -> char
                }
            )
        }
    }
}
