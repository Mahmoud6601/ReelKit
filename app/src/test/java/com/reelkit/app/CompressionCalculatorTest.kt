package com.reelkit.app

import com.reelkit.app.tools.*
import org.junit.Assert.*
import org.junit.Test

class CompressionCalculatorTest {
    private val mb = 1024L * 1024
    private fun plan(preset: CompressionPreset, size: Long = 200 * mb, duration: Long = 60_000, width: Int = 1920, height: Int = 1080, custom: Float = 10f): CompressionPlan {
        val p = CompressionCalculator.calculate(duration, size, width, height, preset, custom)
        assertTrue(p.videoBitrate >= 80_000)
        assertTrue(p.targetHeight in 1..minOf(width.coerceAtLeast(1), height.coerceAtLeast(1)))
        assertTrue(p.savedPercent in 0..99)
        assertTrue(p.targetBytes <= size.coerceAtLeast(1))
        return p
    }
    @Test fun whatsappCapsAndNeverEnlarges() {
        assertEquals(15 * mb, plan(CompressionPreset.WHATSAPP_OPTIMAL).targetBytes)
        assertEquals(3 * mb, plan(CompressionPreset.WHATSAPP_OPTIMAL, 3 * mb).targetBytes)
        assertEquals(0, plan(CompressionPreset.WHATSAPP_OPTIMAL, 3 * mb).savedPercent)
    }
    @Test fun spaceSaverReducesSeventyPercent() {
        val p = plan(CompressionPreset.SPACE_SAVER)
        assertEquals(60 * mb, p.targetBytes)
        assertEquals(70, p.savedPercent)
    }
    @Test fun customClampsBothEndsAndRespectsOriginal() {
        assertEquals(2 * mb, plan(CompressionPreset.CUSTOM, custom = -10f).targetBytes)
        assertEquals(100 * mb, plan(CompressionPreset.CUSTOM, custom = 500f).targetBytes)
        assertEquals(12 * mb, plan(CompressionPreset.CUSTOM, custom = 12f).targetBytes)
        assertEquals(mb, plan(CompressionPreset.CUSTOM, size = mb, custom = 100f).targetBytes)
    }
    @Test fun shortLongAndUnknownDimensionsStayValid() {
        CompressionPreset.entries.forEach { preset ->
            plan(preset, duration = 3_000)
            plan(preset, duration = 1_200_000)
            plan(preset, width = 0, height = 0)
            plan(preset, size = 0, duration = 0)
            plan(preset, width = 360, height = 640)
        }
        assertEquals(80_000, plan(CompressionPreset.WHATSAPP_OPTIMAL, mb, 1_200_000).videoBitrate)
    }

    @Test fun lowBitrateSpaceSaverDropsAudioResAndFps() {
        val originalBytes = (4.4 * mb).toLong()
        val durationMs = 142_000L
        val originalTotalBps = (originalBytes * 8.0 / (durationMs / 1000.0)).toLong()
        val p = plan(CompressionPreset.SPACE_SAVER, size = originalBytes, duration = durationMs, width = 1272, height = 720)
        assertTrue("Expected total bitrate < original ($originalTotalBps)", (p.videoBitrate + p.audioBitrate) < originalTotalBps)
        assertTrue(p.audioBitrate <= 64_000)
        assertTrue(p.targetHeight <= 360)
        assertEquals(24, p.targetFps)
    }

    @Test fun outputDimensionsPreserveOrientationAndEvenSizes() {
        assertEquals(1280 to 720, CompressionCalculator.outputDimensions(1920, 1080, 720))
        val (pw, ph) = CompressionCalculator.outputDimensions(1080, 1920, 720)
        assertEquals(720, pw)
        assertEquals(1280, ph)
        assertTrue(pw % 2 == 0 && ph % 2 == 0)
        val (oddW, oddH) = CompressionCalculator.outputDimensions(719, 1281, 480)
        assertTrue(oddH > oddW && oddW % 2 == 0 && oddH % 2 == 0)
    }
}
