package com.reelkit.app

import com.reelkit.app.whatsapp.stickers.AnimatedWebPEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class AnimatedWebPEncoderTest {
    private data class Chunk(val type: String, val bytes: ByteArray)
    private fun int(bytes: ByteArray, offset: Int) = ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int
    private fun chunks(bytes: ByteArray, start: Int): List<Chunk> {
        val result = mutableListOf<Chunk>()
        var offset = start
        while (offset < bytes.size) {
            assertEquals(0, offset % 2)
            assertTrue(offset + 8 <= bytes.size)
            val size = int(bytes, offset + 4)
            assertTrue(size >= 0 && offset + 8 + size <= bytes.size)
            result += Chunk(String(bytes, offset, 4, Charsets.US_ASCII), bytes.copyOfRange(offset + 8, offset + 8 + size))
            if (size % 2 == 1) assertEquals(0, bytes[offset + 8 + size].toInt())
            offset += 8 + size + size % 2
        }
        assertEquals(bytes.size, offset)
        return result
    }
    private fun verify(frames: List<List<Pair<String, ByteArray>>>, alpha: Boolean) {
        val bytes = AnimatedWebPEncoder.muxForTest(frames, 100)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals(bytes.size - 8, int(bytes, 4))
        assertEquals("WEBP", String(bytes, 8, 4, Charsets.US_ASCII))
        val outer = chunks(bytes, 12)
        assertEquals(listOf("VP8X", "ANIM") + List(frames.size) { "ANMF" }, outer.map { it.type })
        assertEquals(if (alpha) 0x12 else 0x02, outer.first().bytes[0].toInt())
        assertEquals(10, outer.first().bytes.size)
        assertEquals(6, outer[1].bytes.size)
        outer.drop(2).zip(frames).forEach { (frame, expected) ->
            assertEquals(100, frame.bytes[12].toInt())
            val inner = chunks(frame.bytes, 16)
            assertEquals(expected.map { it.first }, inner.map { it.type })
            inner.zip(expected).forEach { (actual, original) -> assertArrayEquals(original.second, actual.bytes) }
        }
    }
    @Test fun lossyOddAndEvenPayloadPadding() = verify(listOf(listOf("VP8 " to byteArrayOf(1, 2, 3)), listOf("VP8 " to byteArrayOf(4, 5))), false)
    @Test fun explicitAlphaAndLosslessFrames() = verify(listOf(listOf("ALPH" to byteArrayOf(1, 2, 3), "VP8 " to byteArrayOf(5)), listOf("VP8L" to byteArrayOf(0x2f, 0, 0, 0, 0))), true)
    @Test fun losslessAlphaFlag() = verify(listOf(listOf("VP8L" to byteArrayOf(0x2f, 0, 0, 0, 0x10))), true)
    @Test fun losslessOpaqueFlag() = verify(listOf(listOf("VP8L" to byteArrayOf(0x2f, 0, 0, 0, 0))), false)
    @Test fun emptyAnimationRejected() { assertThrows(IllegalArgumentException::class.java) { AnimatedWebPEncoder.muxForTest(emptyList(), 100) } }
}
