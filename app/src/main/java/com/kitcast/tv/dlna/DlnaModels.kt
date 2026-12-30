package com.kitcast.tv.dlna

enum class PlaybackState(val upnpValue: String) {
    NO_MEDIA_PRESENT("NO_MEDIA_PRESENT"),
    STOPPED("STOPPED"),
    TRANSITIONING("TRANSITIONING"),
    PLAYING("PLAYING"),
    PAUSED_PLAYBACK("PAUSED_PLAYBACK")
}

data class MediaItem(
    val url: String,
    val title: String = "",
    val mimeType: String = "",
    val headers: Map<String, String> = emptyMap(),
    val metadataXml: String = "",
    val nextUrl: String = "",
    val nextMetadataXml: String = ""
)

data class TransportSnapshot(
    val state: PlaybackState = PlaybackState.NO_MEDIA_PRESENT,
    val currentUrl: String = "",
    val title: String = "",
    val metadataXml: String = "",
    val nextUrl: String = "",
    val nextMetadataXml: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Int = 50,
    val muted: Boolean = false,
    val errorMessage: String = ""
)

data class ParsedDidl(
    val title: String = "",
    val upnpClass: String = "",
    val mimeType: String = "",
    val durationMs: Long = 0L
)

object DidlMetadataParser {
    private val titleRegex = Regex("<(?:dc:)?title[^>]*>(.*?)</(?:dc:)?title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val classRegex = Regex("<(?:upnp:)?class[^>]*>(.*?)</(?:upnp:)?class>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val protocolInfoRegex = Regex("protocolInfo\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
    private val protocolInfoSingleRegex = Regex("protocolInfo\\s*=\\s*'([^']+)'", RegexOption.IGNORE_CASE)
    private val durationRegex = Regex("duration\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)

    fun parse(rawMetadata: String?): ParsedDidl {
        if (rawMetadata.isNullOrBlank()) return ParsedDidl()
        // Some Chinese apps double-escape DIDL-Lite inside SOAP CurrentURIMetaData.
        var xml = UpnpXml.xmlUnescape(rawMetadata.trim())
        if (xml.contains("&lt;DIDL-Lite", ignoreCase = true) || xml.contains("&lt;item", ignoreCase = true)) {
            xml = UpnpXml.xmlUnescape(xml)
        }
        val title = titleRegex.find(xml)?.groupValues?.get(1)?.let { UpnpXml.xmlUnescape(it).trim() } ?: ""
        val upnpClass = classRegex.find(xml)?.groupValues?.get(1)?.let { UpnpXml.xmlUnescape(it).trim() } ?: ""
        val protocolInfo = protocolInfoRegex.find(xml)?.groupValues?.get(1)
            ?: protocolInfoSingleRegex.find(xml)?.groupValues?.get(1)
            ?: ""
        val mimeType = extractMimeFromProtocolInfo(protocolInfo)
        val durationMs = durationRegex.find(xml)?.groupValues?.get(1)?.let { UpnpXml.parseTime(it) } ?: 0L
        return ParsedDidl(
            title = title,
            upnpClass = upnpClass,
            mimeType = mimeType,
            durationMs = durationMs
        )
    }

    fun extractMimeFromProtocolInfo(protocolInfo: String): String {
        val parts = protocolInfo.split(":")
        if (parts.size >= 3) {
            val raw = parts[2].trim()
            if (raw.isNotEmpty() && raw != "*") {
                return raw.substringBefore(";").trim()
            }
        }
        return ""
    }
}
