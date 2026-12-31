package com.istarvin.cloudstream.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class QualityLabelTest {
    @Test
    fun putsQualityNamesInTheUsualWords() {
        assertEquals(QualityBadge("Blu-ray", QualityTier.Standard), qualityBadge("BlueRay"))
        assertEquals(QualityBadge("4K", QualityTier.Top), qualityBadge("FourK"))
        assertEquals(QualityBadge("HD Cam", QualityTier.Poor), qualityBadge("HdCam"))
        assertEquals(QualityBadge("IMAX", QualityTier.Standard), qualityBadge("IMAX"))
    }
}
