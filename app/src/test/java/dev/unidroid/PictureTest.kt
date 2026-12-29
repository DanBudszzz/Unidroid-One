package dev.unidroid

import dev.unidroid.hybrid.GameSettings
import dev.unidroid.player.Picture
import org.junit.Assert.assertEquals
import org.junit.Test

class PictureTest {
    @Test fun keepsTheGamesShape() {
        assertEquals(2169 to 1220, Picture(1920, 1080).place(2712, 1220))
        assertEquals(1627 to 1220, Picture(1024, 768).place(2712, 1220))
        assertEquals(1600 to 900, Picture(1920, 1080).place(1600, 1200))
        assertEquals(1280 to 725, Picture(1920, 1080).place(1280, 725))      // hardly different: no black edge
        assertEquals(1920 to 1080, Picture(1920, 1080).pixels(2169, 1220))
    }
    @Test fun fillsTheScreenAtThePcsHeight() {
        assertEquals(2712 to 1220, Picture(0, 1080).place(2712, 1220))
        assertEquals(2401 to 1080, Picture(0, 1080).pixels(2712, 1220))
    }
    @Test fun leavesOtherRoutesAlone() {
        assertEquals(2712 to 1220, Picture(0, 0).place(2712, 1220))
        assertEquals(2712 to 1220, Picture(0, 0).pixels(2712, 1220))
    }
    @Test fun findsTheSizeOnAPc() {
        val size = mapOf("defaultScreenWidth" to 1600, "defaultScreenHeight" to 900)
        assertEquals(1600 to 900, GameSettings.screen(size + mapOf("fullscreenMode" to 3, "defaultIsNativeResolution" to true)))
        assertEquals(1920 to 1080, GameSettings.screen(size + mapOf("fullscreenMode" to 1, "defaultIsNativeResolution" to true)))
        assertEquals(1600 to 900, GameSettings.screen(size + mapOf("fullscreenMode" to 1, "defaultIsNativeResolution" to false)))
        assertEquals(1600 to 900, GameSettings.screen(size + mapOf("defaultIsFullScreen" to false, "defaultIsNativeResolution" to true)))   // up to 2018.0
        assertEquals(1920 to 1080, GameSettings.screen(size + mapOf("defaultIsFullScreen" to true, "defaultIsNativeResolution" to true)))
        assertEquals(2560 to 1440, GameSettings.screen(mapOf("defaultScreenWidth" to 3840, "defaultScreenHeight" to 2160, "fullscreenMode" to 3)))
        assertEquals(1920 to 1080, GameSettings.screen(mapOf("defaultScreenWidth" to 0, "defaultScreenHeight" to 0, "fullscreenMode" to 3)))
        assertEquals(1920 to 1080, GameSettings.screen(emptyMap()))
    }
}
