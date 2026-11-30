package com.codetic.saoreo

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoZoomTest {
    private val viewport = IntSize(100, 200)
    private val square = Size(200f, 200f)
    private val center = Offset(50f, 100f)

    @Test fun zoomKeepsTheTappedPointStationaryWithinTheImageBounds() {
        val zoom = PhotoZoom()
        zoom.transform(3f, Offset(75f, 125f), Offset.Zero, viewport, square)
        assertEquals(Offset(-50f, -50f), zoom.translation)
        zoom.transform(3f, center, Offset(500f, -500f), viewport, square)
        assertEquals(Offset(100f, -50f), zoom.translation)
    }

    @Test fun zoomIsBoundedAndReturnsToCenteredAspectFit() {
        val zoom = PhotoZoom()
        zoom.transform(10f, center, Offset(500f, 500f), viewport, Size.Unspecified)
        assertEquals(5f, zoom.scale, 0f)
        zoom.transform(.2f, center, Offset(30f, 10f), viewport, square)
        assertEquals(1f, zoom.scale, 0f)
        assertEquals(Offset.Zero, zoom.translation)
    }
}
