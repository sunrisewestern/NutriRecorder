package com.nutrirecorder.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoSampleTest {
    @Test fun smallLibraryThumbIsNotShrunkBelowTheView() {
        // A 480 px thumbnail shown at 44 dp on a ~3x screen (132 px) was decoded at 1/8 (60 px).
        assertEquals(2, photoSampleFor(480, 360, 132))
        assertEquals(8, photoSampleFor(1080, 1080, 132))
    }

    @Test fun diaryPhotoInARowStillSubsamples() {
        assertEquals(8, photoSampleFor(1568, 1176, 110)) // 147 px short side, still >= 110
        assertEquals(4, photoSampleFor(1568, 1176, 200))
    }

    @Test fun fullWidthPreviewKeepsFullResolution() {
        assertEquals(1, photoSampleFor(1080, 810, 1000))
        assertEquals(1, photoSampleFor(480, 360, 1000))
    }

    @Test fun unknownSizeDecodesWhole() = assertEquals(1, photoSampleFor(-1, -1, 100))
}
