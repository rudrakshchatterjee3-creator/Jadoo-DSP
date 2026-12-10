package com.jadoo.amp.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BannerAssetTest {

    @Test
    fun acceptsUpdateBannerImages() {
        assertTrue(UpdateChecker.isBannerAssetName("update-banner.jpg"))
        assertTrue(UpdateChecker.isBannerAssetName("update-banner.JPEG"))
        assertTrue(UpdateChecker.isBannerAssetName("Update-Banner.png"))
        assertTrue(UpdateChecker.isBannerAssetName("update-banner.webp"))
    }

    @Test
    fun rejectsOtherAssets() {
        assertFalse(UpdateChecker.isBannerAssetName("JadOO-DSP-release.apk"))
        assertFalse(UpdateChecker.isBannerAssetName("screenshot.jpg"))
        assertFalse(UpdateChecker.isBannerAssetName("update-banner.gif"))
        assertFalse(UpdateChecker.isBannerAssetName("update-banner"))
        assertFalse(UpdateChecker.isBannerAssetName("old-update-banner.jpg"))
    }

    @Test
    fun sampleSizeKeepsWidthAtOrAboveCap() {
        assertEquals(1, BannerLoader.sampleSizeFor(1200, 1600))
        assertEquals(1, BannerLoader.sampleSizeFor(3199, 1600))
        assertEquals(2, BannerLoader.sampleSizeFor(3200, 1600))
        assertEquals(4, BannerLoader.sampleSizeFor(6400, 1600))
    }
}
