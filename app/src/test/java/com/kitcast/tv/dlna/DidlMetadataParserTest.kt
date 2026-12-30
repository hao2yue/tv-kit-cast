package com.kitcast.tv.dlna

import org.junit.Assert.assertEquals
import org.junit.Test

class DidlMetadataParserTest {
    @Test
    fun parsesEscapedChineseDidlLite() {
        val didl = """&lt;DIDL-Lite xmlns=&quot;urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/&quot;&gt;
            &lt;item id=&quot;1&quot; parentID=&quot;0&quot; restricted=&quot;1&quot;&gt;
              &lt;dc:title&gt;流浪地球 2 &amp;amp; 幕后花絮&lt;/dc:title&gt;
              &lt;upnp:class&gt;object.item.videoItem.movie&lt;/upnp:class&gt;
              &lt;res duration=&quot;02:53:10.000&quot; protocolInfo=&quot;http-get:*:application/vnd.apple.mpegurl:*&quot;&gt;https://cdn.example.com/a.m3u8?k=1&amp;amp;t=2&lt;/res&gt;
            &lt;/item&gt;
          &lt;/DIDL-Lite&gt;"""

        val parsed = DidlMetadataParser.parse(didl)
        assertEquals("流浪地球 2 & 幕后花絮", parsed.title)
        assertEquals("object.item.videoItem.movie", parsed.upnpClass)
        assertEquals("application/vnd.apple.mpegurl", parsed.mimeType)
        assertEquals((2 * 3600 + 53 * 60 + 10) * 1000L, parsed.durationMs)
    }

    @Test
    fun extractsMimeWithoutCodecParameters() {
        assertEquals(
            "video/mp4",
            DidlMetadataParser.extractMimeFromProtocolInfo("http-get:*:video/mp4;codecs=avc1.42E01E:DLNA.ORG_PN=AVC_MP4")
        )
        assertEquals("", DidlMetadataParser.extractMimeFromProtocolInfo("http-get:*:*:*"))
    }
}
