package com.nexttv

import com.nexttv.core.tv.ASPECT_FILL
import com.nexttv.core.tv.ASPECT_ORIGINAL
import com.nexttv.core.tv.AspectRatioVideoLayout
import com.nexttv.core.tv.isUhdVideo
import com.nexttv.core.tv.playerResizeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackUhdPolicyTest {
    @Test fun uhdRecognizesBoth4KShapes() {
        assertTrue(isUhdVideo(3840, 2160))
        assertTrue(isUhdVideo(4096, 2160))
        assertTrue(isUhdVideo(1920, 2160))
        assertFalse(isUhdVideo(1920, 1080))
        assertFalse(isUhdVideo(1280, 720))
    }

    @Test fun uhdFillUsesSurfaceCropInsteadOfTextureStretch() {
        assertEquals(AspectRatioVideoLayout.RESIZE_FILL, playerResizeMode(ASPECT_FILL, false))
        assertEquals(AspectRatioVideoLayout.RESIZE_ZOOM, playerResizeMode(ASPECT_FILL, true))
    }

    @Test fun originalStillUsesFitWithSurface() {
        assertEquals(AspectRatioVideoLayout.RESIZE_FIT, playerResizeMode(ASPECT_ORIGINAL, true))
    }
}
