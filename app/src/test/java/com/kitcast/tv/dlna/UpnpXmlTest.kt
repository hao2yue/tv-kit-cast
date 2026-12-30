package com.kitcast.tv.dlna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpnpXmlTest {
    @Test
    fun buildDeviceDescriptionContainsRequiredServicesAndEscapesName() {
        val xml = UpnpXml.buildDeviceDescription(
            udn = "uuid:1234-5678",
            friendlyName = "夏普电视 <KitCast & Home>",
            baseUrl = "http://192.168.1.50:49152"
        )
        assertTrue(xml.contains("<friendlyName>夏普电视 &lt;KitCast &amp; Home&gt;</friendlyName>"))
        assertTrue(xml.contains("<UDN>uuid:1234-5678</UDN>"))
        assertTrue(xml.contains(UpnpXml.DEVICE_TYPE))
        assertTrue(xml.contains(UpnpXml.AV_TRANSPORT_TYPE))
        assertTrue(xml.contains(UpnpXml.RENDERING_CONTROL_TYPE))
        assertTrue(xml.contains(UpnpXml.CONNECTION_MANAGER_TYPE))
        assertTrue(xml.contains("<dlna:X_DLNADOC"))
    }

    @Test
    fun formatAndParseTimeHandleCommonFormats() {
        assertEquals("00:00:00", UpnpXml.formatTime(0L))
        assertEquals("00:00:00", UpnpXml.formatTime(-5000L))
        assertEquals("01:02:03", UpnpXml.formatTime((3600 + 120 + 3) * 1000L))
        assertEquals("10:00:05", UpnpXml.formatTime((36000 + 5) * 1000L))

        assertEquals(3723000L, UpnpXml.parseTime("01:02:03"))
        assertEquals(3723000L, UpnpXml.parseTime("01:02:03.456"))
        assertEquals(3723000L, UpnpXml.parseTime("1:02:03"))
        assertEquals(125000L, UpnpXml.parseTime("02:05"))
        assertEquals(0L, UpnpXml.parseTime("invalid"))
        assertEquals(0L, UpnpXml.parseTime(null))
    }

    @Test
    fun xmlEscapeAndUnescapeRoundTrip() {
        val raw = "https://example.com/v.m3u8?a=1&b=2&title=\"测试\"&x='y'"
        val escaped = UpnpXml.xmlEscape(raw)
        assertEquals(raw, UpnpXml.xmlUnescape(escaped))
        assertEquals("你好", UpnpXml.xmlUnescape("&#20320;&#x597D;"))
    }
}
