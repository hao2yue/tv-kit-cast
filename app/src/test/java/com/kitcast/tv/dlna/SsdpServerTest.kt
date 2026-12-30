package com.kitcast.tv.dlna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SsdpServerTest {
    private val udn = "uuid:test-android-tv-001"

    @Test
    fun matchSearchTargetsSupportsAllAndSpecificTypes() {
        assertEquals(6, SsdpServer.matchSearchTargets("ssdp:all", udn).size)
        assertEquals(listOf("upnp:rootdevice"), SsdpServer.matchSearchTargets("upnp:rootdevice", udn))
        assertEquals(listOf(UpnpXml.DEVICE_TYPE), SsdpServer.matchSearchTargets(UpnpXml.DEVICE_TYPE, udn))
        assertEquals(listOf(UpnpXml.AV_TRANSPORT_TYPE), SsdpServer.matchSearchTargets(UpnpXml.AV_TRANSPORT_TYPE.lowercase(), udn))
        assertEquals(listOf(udn), SsdpServer.matchSearchTargets(udn, udn))
        assertTrue(SsdpServer.matchSearchTargets("urn:schemas-upnp-org:device:Printer:1", udn).isEmpty())
    }

    @Test
    fun buildMSearchResponseContainsRequiredHeaders() {
        val resp = SsdpServer.buildMSearchResponse(
            target = UpnpXml.DEVICE_TYPE,
            udn = udn,
            locationUrl = "http://192.168.1.100:49152/device.xml"
        )
        assertTrue(resp.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(resp.contains("LOCATION: http://192.168.1.100:49152/device.xml\r\n"))
        assertTrue(resp.contains("ST: ${UpnpXml.DEVICE_TYPE}\r\n"))
        assertTrue(resp.contains("USN: $udn::${UpnpXml.DEVICE_TYPE}\r\n"))
        assertTrue(resp.contains("EXT:\r\n"))
        assertEquals(UpnpXml.DEVICE_TYPE, SsdpServer.parseHeader(resp, "st"))
    }
}
