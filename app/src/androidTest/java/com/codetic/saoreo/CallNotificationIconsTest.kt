package com.codetic.saoreo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.content.ContextCompat
import androidx.core.graphics.PathParser
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CallNotificationIconsTest {
    @Test fun approvedAudioIconsMatchOriginalMaterialPathsAt24px() {
        verify(incomingCallIcon(PairKind.AUDIO), "M20 5.41L18.59 4 7 15.59V9H5v10h10v-2H8.41z")
        verify(missedCallIcon(PairKind.AUDIO), "M19.59 7L12 14.59 6.41 9H11V7H3v8h2v-4.59l7 7 9-9z")
        assertTrue(incomingCallIcon(PairKind.VIDEO) != incomingCallIcon(PairKind.AUDIO))
        assertTrue(missedCallIcon(PairKind.VIDEO) != missedCallIcon(PairKind.AUDIO))
    }

    private fun verify(resource: Int, path: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val actual = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        val expected = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        val drawable = checkNotNull(ContextCompat.getDrawable(context, resource))
        drawable.setBounds(0, 0, 24, 24)
        drawable.draw(Canvas(actual))
        Canvas(expected).drawPath(PathParser.createPathFromPathData(path), Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
        })
        for (y in 0 until 24) for (x in 0 until 24) {
            assertEquals("Mask at $x,$y", Color.alpha(expected.getPixel(x, y)) >= 128, Color.alpha(actual.getPixel(x, y)) >= 128)
        }
    }
}
