package com.reelkit.app

import com.reelkit.app.links.MediaMagicValidator
import com.reelkit.app.links.SnifferCandidatePicker
import com.reelkit.app.whatsapp.stickers.AnimatedWebPEncoder
import com.reelkit.app.whatsapp.stickers.StickerWebPValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class G4LinksAndStickersTest {
    @Test
    fun snifferFiltersAdsAndPrefersLargestOrVideoCandidate() {
        assertTrue(SnifferCandidatePicker.isAdOrTrackerUrl("https://cdn.example.org/ads/promo.mp4"))
        assertTrue(SnifferCandidatePicker.isAdOrTrackerUrl("https://stats.doubleclick.net/pixel.mp4"))
        assertFalse(SnifferCandidatePicker.isMediaCandidate("https://example.org/ads/clip.mp4", "video/mp4"))
        assertFalse(SnifferCandidatePicker.isMediaCandidate("https://cdn.example.org/master.m3u8?token=1", "application/vnd.apple.mpegurl"))
        assertTrue(SnifferCandidatePicker.isMediaCandidate("https://cdn.example.org/video.mp4?token=1", "video/mp4"))

        val chosenByLength = SnifferCandidatePicker.pickBest(
            listOf(
                SnifferCandidatePicker.MediaCandidate("https://cdn.example.org/ads/banner.mp4", "video/mp4", 9_000_000L),
                SnifferCandidatePicker.MediaCandidate("https://cdn.example.org/preview.mp4", "video/mp4", 120_000L),
                SnifferCandidatePicker.MediaCandidate("https://cdn.example.org/main_hd.mp4", "video/mp4", 4_500_000L),
            ),
        )
        assertEquals("https://cdn.example.org/main_hd.mp4", chosenByLength)

        val chosenByType = SnifferCandidatePicker.pickBest(
            listOf(
                SnifferCandidatePicker.MediaCandidate("https://cdn.example.org/track.m4a", "audio/mp4"),
                SnifferCandidatePicker.MediaCandidate("https://cdn.example.org/stream.mp4", "video/mp4"),
            ),
        )
        assertEquals("https://cdn.example.org/stream.mp4", chosenByType)

        assertTrue(SnifferCandidatePicker.isMediaCandidate("https://v16-webapp-prime.tiktok.com/video/tos/alisg/abc/?a=1988&mime_type=video_mp4", "*/*"))
        assertFalse(SnifferCandidatePicker.isMediaCandidate("https://video.fbcdn.net/v/chunk.mp4?bytestart=0&byteend=65535", "video/mp4"))
    }

    @Test
    fun magicValidatorAcceptsMediaContainersAndRejectsHtmlOrJson() {
        val mp4Header = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte())
        val webmHeader = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte(), 0x42)
        val mp3Header = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0)
        val jpegHeader = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val gifHeader = "GIF89a...".toByteArray()
        val svgHeader = "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".toByteArray()
        val htmlHeader = "<!DOCTYPE html><html>".toByteArray()
        val jsonHeader = "{\"error\":\"not found\"}".toByteArray()

        assertTrue(MediaMagicValidator.isRecognizableMedia(mp4Header, "application/octet-stream"))
        assertTrue(MediaMagicValidator.isRecognizableMedia(webmHeader, "application/octet-stream"))
        assertTrue(MediaMagicValidator.isRecognizableMedia(mp3Header, "audio/mpeg"))
        assertTrue(MediaMagicValidator.isRecognizableMedia(jpegHeader, "image/jpeg"))
        assertTrue(MediaMagicValidator.isRecognizableMedia(pngHeader, "application/octet-stream"))
        assertTrue(MediaMagicValidator.isRecognizableMedia(gifHeader, "application/octet-stream"))
        assertFalse(MediaMagicValidator.isRecognizableMedia(svgHeader, "image/svg+xml"))
        assertFalse(MediaMagicValidator.isRecognizableMedia(htmlHeader, "video/mp4"))
        assertFalse(MediaMagicValidator.isRecognizableMedia(jsonHeader, "video/mp4"))
        assertTrue(MediaMagicValidator.isRecognizableMedia(byteArrayOf(1, 2, 3, 4, 5, 6), "image/webp"))
        assertFalse(MediaMagicValidator.isRecognizableMedia(byteArrayOf(1, 2, 3, 4, 5, 6), "image/svg+xml"))
        assertTrue(MediaMagicValidator.isRecognizableMedia(byteArrayOf(1, 2, 3, 4, 5, 6), "video/mp4"))
        assertFalse(MediaMagicValidator.isRecognizableMedia(byteArrayOf(1, 2, 3, 4, 5, 6), "text/plain"))
        assertFalse(MediaMagicValidator.isRecognizableMedia("GET / HTTP/1.1\r\nHost: x".toByteArray(), "application/octet-stream"))
        assertFalse(MediaMagicValidator.isRecognizableMedia("Gateway Timeout".toByteArray(), "application/octet-stream"))

        val tsValid = ByteArray(192).apply {
            this[0] = 0x47
            this[188] = 0x47
        }
        assertTrue(MediaMagicValidator.isRecognizableMedia(tsValid, "video/mp2t"))
    }

    @Test
    fun stickerWebPValidatorChecksAnimatedDimensionsAndSizeLimit() {
        val animated = AnimatedWebPEncoder.muxForTest(
            frames = listOf(listOf("VP8L" to byteArrayOf(0x2F, 0, 0, 0, 0x10))),
            frameMs = 200,
        )
        assertTrue(StickerWebPValidator.isAnimatedWebP(animated))
        assertEquals(512 to 512, StickerWebPValidator.parseDimensions(animated))
        assertNull(StickerWebPValidator.validate(animated))

        val oversized = ByteArray(StickerWebPValidator.MAX_STICKER_BYTES + 1)
        assertNotNull(StickerWebPValidator.validate(oversized))
        assertNotNull(StickerWebPValidator.validate("not-webp".toByteArray()))

        // Build a 100x100 static VP8X WebP and assert both non-animated & non-512x512 rejection
        val vp8xPayload = ByteArray(10).also {
            it[4] = 99
            it[7] = 99
        }
        val static100 = ByteBuffer.allocate(12 + 8 + 10).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(4 + 8 + 10)
            put("WEBP".toByteArray())
            put("VP8X".toByteArray())
            putInt(10)
            put(vp8xPayload)
        }.array()
        assertFalse(StickerWebPValidator.isAnimatedWebP(static100))
        assertEquals(100 to 100, StickerWebPValidator.parseDimensions(static100))
        assertNotNull(StickerWebPValidator.validate(static100))
    }
}
