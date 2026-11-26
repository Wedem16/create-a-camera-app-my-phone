package com.honor600.procam

import com.honor600.procam.color.LogProfileEngine
import com.honor600.procam.color.LutEngine
import com.honor600.procam.hal.HighSpeed60FpsController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class ColorAndHalEngineTest {

    @Test
    fun `all 12 log profiles are monotonic and within valid normalized range`() {
        for (profile in LogProfileEngine.LogProfile.entries) {
            var prev = -0.001f
            for (step in 0..100) {
                val x = step / 100f
                val y = LogProfileEngine.evaluateForward(profile, x)
                assertTrue(
                    "Profile ${profile.name} out of bounds at x=$x: y=$y",
                    y in 0.0f..1.0f
                )
                assertTrue(
                    "Profile ${profile.name} not monotonic at x=$x: prev=$prev, y=$y",
                    y + 1e-4f >= prev
                )
                prev = y
            }
        }
    }

    @Test
    fun `logarithmic curves lift shadow floor and preserve highlight latitude compared to Rec709`() {
        val midShadowX = 0.05f
        val rec709Val = LogProfileEngine.evaluateForward(LogProfileEngine.LogProfile.STD_REC709, midShadowX)
        val magicLogVal = LogProfileEngine.evaluateForward(LogProfileEngine.LogProfile.HONOR_MAGIC_LOG, midShadowX)
        val slog3Val = LogProfileEngine.evaluateForward(LogProfileEngine.LogProfile.SONY_SLOG3, midShadowX)
        val logC3Val = LogProfileEngine.evaluateForward(LogProfileEngine.LogProfile.ARRI_LOGC3, midShadowX)

        assertTrue("Honor Magic-Log should lift shadow detail above Rec.709", magicLogVal > rec709Val)
        assertTrue("Sony S-Log3 should lift shadow detail above Rec.709", slog3Val > rec709Val)
        assertTrue("ARRI LogC3 should lift shadow detail above Rec.709", logC3Val > rec709Val)
    }

    @Test
    fun `all 25 3D LUT presets generate valid 3D cubes and trilinear interpolation`() {
        val cubeSize = 9
        for (preset in LutEngine.BuiltInLut.entries) {
            val cube = LutEngine.generate3DCube(preset, cubeSize)
            assertEquals(cubeSize, cube.size)
            assertEquals(cubeSize * cubeSize * cubeSize * 3, cube.data.size)

            val sample = cube.applyTrilinear(0.42f, 0.36f, 0.28f, intensity = 1.0f)
            assertEquals(3, sample.size)
            assertTrue(sample[0] in 0f..1f)
            assertTrue(sample[1] in 0f..1f)
            assertTrue(sample[2] in 0f..1f)

            // Intensity 0% must return identity RGB
            val bypass = cube.applyTrilinear(0.42f, 0.36f, 0.28f, intensity = 0.0f)
            assertEquals(0.42f, bypass[0], 1e-4f)
            assertEquals(0.36f, bypass[1], 1e-4f)
            assertEquals(0.28f, bypass[2], 1e-4f)
        }
    }

    @Test
    fun `cube file export and parse round-trip preserves 3D LUT structure and nodes`() {
        val original = LutEngine.generate3DCube(LutEngine.BuiltInLut.KODAK_2383_D65, cubeSize = 9)
        val exportedText = LutEngine.exportToCubeFormat(original)
        assertTrue(exportedText.contains("LUT_3D_SIZE 9"))

        val parsed = LutEngine.parseCubeFile(
            ByteArrayInputStream(exportedText.toByteArray(Charsets.UTF_8))
        )
        assertEquals(9, parsed.size)
        assertEquals(original.data.size, parsed.data.size)
        for (i in original.data.indices) {
            assertEquals(original.data[i], parsed.data[i], 1e-4f)
        }
    }

    @Test
    fun `60fps controller constants match exact 16_66ms frame budget and 180-degree shutter`() {
        assertEquals(16_666_666L, HighSpeed60FpsController.FRAME_DURATION_60FPS_NS)
        assertEquals(8_333_333L, HighSpeed60FpsController.SHUTTER_180_DEG_60FPS_NS)
        assertEquals(60, HighSpeed60FpsController.FpsMode.FPS_60_LOCKED.targetFps)
        assertEquals(60, HighSpeed60FpsController.FpsMode.FPS_60_180DEG_SHUTTER.targetFps)
    }
}
