package com.istarvin.cloudstream.data

import org.junit.Assert.*
import org.junit.Test

class DeviceLinksTest {
    private val hex = "0123456789abcdef".repeat(4)

    @Test fun claimLinkParsesOriginAndCode() {
        val link = DeviceLinks.parseClaimLink("  http://192.168.1.10:6969/#claim=$hex\n")!!
        assertEquals("http://192.168.1.10:6969", link.origin)
        assertEquals(hex, link.code)
        assertEquals("https://stream.example", DeviceLinks.parseClaimLink("https://stream.example/#claim=${hex.uppercase()}")!!.origin)
    }

    @Test fun claimLinkRejectsAnythingElse() {
        for (text in listOf("", "192.168.1.10:6969", "ftp://h/#claim=$hex", "http://h/#claim=abc", "http://h/#claim=${hex}0", "http://h/#claim=${"g".repeat(64)}",
            "http://h/#$hex", "http://h/x#claim=$hex", "http://h/?a=1#claim=$hex", "http://u:p@h/#claim=$hex", "http://h/"))
            assertNull(text, DeviceLinks.parseClaimLink(text))
    }

    @Test fun activateUrlYieldsTheCodeWhateverAddressTheOtherDeviceUsed() {
        assertEquals("ABC123", DeviceLinks.activateCode("http://192.168.1.10:6969/activate?code=abc123"))
        assertEquals("ABC123", DeviceLinks.activateCode("https://desktop.local:6969/activate?code=ABC123"))
        for (text in listOf("http://192.168.1.10:6969/other?code=ABC123", "http://192.168.1.10:6969/activate", "http://192.168.1.10:6969/activate?code=ABC12",
            "http://192.168.1.10:6969/activate?code=ABC1234", "http://192.168.1.10:6969/activate?code=AB-123", "http://u:p@192.168.1.10:6969/activate?code=ABC123",
            "javascript:alert(1)", "ABC123", "ftp://192.168.1.10:6969/activate?code=ABC123"))
            assertNull(text, DeviceLinks.activateCode(text))
    }
}
