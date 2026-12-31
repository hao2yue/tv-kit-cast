package com.kitcast.tv.dlna

enum class PlaybackState(val upnpValue: String) {
    NO_MEDIA_PRESENT("NO_MEDIA_PRESENT"),
    STOPPED("STOPPED"),
    TRANSITIONING("TRANSITIONING"),
    PLAYING("PLAYING"),
    PAUSED_PLAYBACK("PAUSED_PLAYBACK")
}

data class SubtitleTrack(
    val url: String,
    val mimeType: String = "",
    val label: String = "",
    val language: String = ""
)

data class MediaItem(
    val url: String,
    val title: String = "",
    val mimeType: String = "",
    val headers: Map<String, String> = emptyMap(),
    val metadataXml: String = "",
    val nextUrl: String = "",
    val nextMetadataXml: String = "",
    val subtitles: List<SubtitleTrack> = emptyList()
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
    val durationMs: Long = 0L,
    val subtitles: List<SubtitleTrack> = emptyList()
)

object DidlMetadataParser {
    private val titleRegex = Regex("<(?:dc:)?title[^>]*>(.*?)</(?:dc:)?title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val classRegex = Regex("<(?:upnp:)?class[^>]*>(.*?)</(?:upnp:)?class>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val protocolInfoRegex = Regex("protocolInfo\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
    private val protocolInfoSingleRegex = Regex("protocolInfo\\s*=\\s*'([^']+)'", RegexOption.IGNORE_CASE)
    private val durationRegex = Regex("duration\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
    private val captionInfoRegex = Regex("<(?:[a-zA-Z0-9_]+:)?CaptionInfo(?:Ex)?([^>]*)>(.*?)</(?:[a-zA-Z0-9_]+:)?CaptionInfo(?:Ex)?>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val resTagRegex = Regex("<(?:[a-zA-Z0-9_]+:)?res([^>]*)>(.*?)</(?:[a-zA-Z0-9_]+:)?res>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val secTypeRegex = Regex("(?:sec:)?type\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
    private val langAttrRegex = Regex("(?:xml:)?lang(?:uage)?\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)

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
        val subtitles = extractSubtitles(xml)
        return ParsedDidl(
            title = title,
            upnpClass = upnpClass,
            mimeType = mimeType,
            durationMs = durationMs,
            subtitles = subtitles
        )
    }

    private fun extractSubtitles(xml: String): List<SubtitleTrack> {
        val result = ArrayList<SubtitleTrack>()
        val seenUrls = HashSet<String>()

        for (m in captionInfoRegex.findAll(xml)) {
            val attrs = m.groupValues[1]
            val url = UpnpXml.xmlUnescape(m.groupValues[2]).trim()
            if (!isHttpUrl(url) || !seenUrls.add(url)) continue
            val typeHint = secTypeRegex.find(attrs)?.groupValues?.get(1)?.trim() ?: ""
            val lang = langAttrRegex.find(attrs)?.groupValues?.get(1)?.trim() ?: ""
            result.add(
                SubtitleTrack(
                    url = url,
                    mimeType = inferSubtitleMime(url, typeHint),
                    label = if (lang.isNotBlank()) "外挂字幕 ($lang)" else "外挂字幕 ${result.size + 1}",
                    language = lang
                )
            )
        }

        for (m in resTagRegex.findAll(xml)) {
            val attrs = m.groupValues[1]
            val url = UpnpXml.xmlUnescape(m.groupValues[2]).trim()
            if (!isHttpUrl(url) || seenUrls.contains(url)) continue
            val pInfo = protocolInfoRegex.find(attrs)?.groupValues?.get(1)
                ?: protocolInfoSingleRegex.find(attrs)?.groupValues?.get(1)
                ?: ""
            val rawMime = extractMimeFromProtocolInfo(pInfo)
            if (!isSubtitleHint(url, rawMime)) continue
            seenUrls.add(url)
            val lang = langAttrRegex.find(attrs)?.groupValues?.get(1)?.trim() ?: ""
            result.add(
                SubtitleTrack(
                    url = url,
                    mimeType = inferSubtitleMime(url, rawMime),
                    label = if (lang.isNotBlank()) "外挂字幕 ($lang)" else "外挂字幕 ${result.size + 1}",
                    language = lang
                )
            )
        }
        return result
    }

    private fun isHttpUrl(url: String): Boolean {
        return url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
    }

    private fun isSubtitleHint(url: String, mime: String): Boolean {
        val m = mime.lowercase()
        val u = url.substringBefore("?").lowercase()
        return m.contains("subrip") || m.contains("srt") || m.contains("vtt") ||
            m.contains("ssa") || m.contains("ass") || m.contains("ttml") ||
            m.startsWith("text/") ||
            u.endsWith(".srt") || u.endsWith(".vtt") || u.endsWith(".ass") ||
            u.endsWith(".ssa") || u.endsWith(".ttml")
    }

    internal fun inferSubtitleMime(url: String, hint: String): String {
        val h = hint.lowercase()
        val u = url.substringBefore("?").lowercase()
        return when {
            h.contains("vtt") || u.endsWith(".vtt") -> "text/vtt"
            h.contains("ass") || h.contains("ssa") || u.endsWith(".ass") || u.endsWith(".ssa") -> "text/x-ssa"
            h.contains("ttml") || u.endsWith(".ttml") || u.endsWith(".dfxp") -> "application/ttml+xml"
            else -> "application/x-subrip"
        }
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
