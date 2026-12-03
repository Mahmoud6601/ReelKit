package com.reelkit.app

import com.reelkit.app.tools.*
import org.junit.Assert.*
import org.junit.Test

class CompressionCalculatorTest {
    private val mb = 1024L * 1024
    private fun plan(preset: CompressionPreset, size: Long = 200 * mb, duration: Long = 60_000, width: Int = 1920, height: Int = 1080, custom: Float = 10f): CompressionPlan {
        val p = CompressionCalculator.calculate(duration, size, width, height, preset, custom)
        assertTrue(p.videoBitrate >= 200_000)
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
        assertEquals(200_000, plan(CompressionPreset.WHATSAPP_OPTIMAL, mb, 1_200_000).videoBitrate)
    }
}
