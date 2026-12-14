package com.generativemascot.app.ui

import android.graphics.Bitmap
import android.app.Application
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=Application::class)
class VideoBackgroundKeyTest {
    @Test fun matrixCorrectionOnlyAppliesToUntaggedSdrVideo() {
        val untagged=androidx.media3.common.Format.Builder().setSampleMimeType("video/avc").build()
        assertTrue(usesUntaggedLegacyMatrix(untagged))
        assertFalse(usesUntaggedLegacyMatrix(androidx.media3.common.Format.Builder().setSampleMimeType("audio/aac").build()))
        for(space in listOf(androidx.media3.common.C.COLOR_SPACE_BT601,androidx.media3.common.C.COLOR_SPACE_BT709,androidx.media3.common.C.COLOR_SPACE_BT2020)) {
            val tagged=untagged.buildUpon().setColorInfo(androidx.media3.common.ColorInfo.Builder().setColorSpace(space).build()).build()
            assertFalse(usesUntaggedLegacyMatrix(tagged))
        }
        assertFalse(usesUntaggedLegacyMatrix(untagged.buildUpon().setColorInfo(androidx.media3.common.ColorInfo.Builder().setColorTransfer(androidx.media3.common.C.COLOR_TRANSFER_ST2084).build()).build()))
    }
    @Test fun compressedAndShadedGreenDisappear() {
        for(color in listOf(Color.GREEN,Color.rgb(0,140,0),Color.rgb(20,110,25))) {
            assertEquals(Color.TRANSPARENT,keyedPixel(color,Color.GREEN))
        }
    }
    @Test fun compressedTealFurRemainsOpaqueAgainstGreen() {
        for (sample in listOf(Color.rgb(47, 95, 69), Color.rgb(63, 111, 84), Color.rgb(88, 147, 120))) {
            assertEquals(sample, keyedPixel(sample, Color.GREEN))
        }
    }

    @Test fun mixedEdgeIsRemovedOrRetainsOnlyNeutralPartialAlpha() {
        val edge=keyedPixel(Color.rgb(120,150,120),Color.GREEN)
        assertTrue(Color.alpha(edge) in 0..254)
        if(Color.alpha(edge)>0) {
            assertTrue(Color.green(edge)<150)
            assertEquals(120,Color.red(edge));assertEquals(120,Color.blue(edge))
        }
    }
    @Test fun faintGreenFringeIsRemovedButTurquoiseClothingSurvives() {
        val fringe = keyedPixel(Color.rgb(105, 120, 104), Color.GREEN)
        assertTrue(Color.alpha(fringe) < 240)
        assertTrue(Color.green(fringe) <= maxOf(Color.red(fringe), Color.blue(fringe)) + 8)
        assertEquals(Color.rgb(50, 160, 143), keyedPixel(Color.rgb(50, 160, 143), Color.GREEN))
    }
    @Test fun foregroundColorsAndExistingTransparencySurvive() {
        for(color in listOf(Color.rgb(190,30,70),Color.WHITE,Color.argb(120,60,70,150))) {
            assertEquals(color,keyedPixel(color,Color.GREEN))
        }
        assertEquals(Color.TRANSPARENT,keyedPixel(Color.argb(0,255,0,0),Color.GREEN))
    }
    @Test fun neutralFrameOutputIsTransparentWithoutChangingTheSource() {
        val original=Bitmap.createBitmap(intArrayOf(Color.GREEN,Color.RED),2,1,Bitmap.Config.ARGB_8888)
        val keyed=keyBitmap(original,Color.GREEN)
        assertEquals(Color.GREEN,original.getPixel(0,0))
        assertEquals(Color.TRANSPARENT,keyed.getPixel(0,0))
        assertEquals(Color.RED,keyed.getPixel(1,0))
        val gray=Color.rgb(232,244,252)
        assertEquals(Color.TRANSPARENT,keyedPixel(gray,gray))
        assertEquals(Color.RED,keyedPixel(Color.RED,gray))
        original.recycle();keyed.recycle()
    }
}
