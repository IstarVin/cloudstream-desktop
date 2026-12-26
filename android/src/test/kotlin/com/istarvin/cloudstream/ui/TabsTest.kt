package com.istarvin.cloudstream.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TabsTest {
    @Test fun thisDeviceHasNoDownloads() {
        assertEquals(listOf("Home", "Search", "Library", "Downloads", "Settings"), tabs(onDevice = false).map { it.label })
        assertEquals(listOf("Home", "Search", "Library", "Settings"), tabs(onDevice = true).map { it.label })
    }
}
