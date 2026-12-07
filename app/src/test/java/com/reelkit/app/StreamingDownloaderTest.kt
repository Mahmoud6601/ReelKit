package com.reelkit.app

import com.reelkit.app.links.StreamingDownloader
import com.reelkit.app.links.FastMp4Muxer
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class StreamingDownloaderTest {
    @Test fun muxBufferHasTwoMiBFloorAndThirtyTwoMiBCeiling() {
        val mib = 1024 * 1024
        listOf(0 to 0, -1 to -100, 1024 to 64_000).forEach { (v, a) ->
            assertEquals(2 * mib, FastMp4Muxer.computeMuxBufferSize(v, a))
        }
        assertEquals(8 * mib, FastMp4Muxer.computeMuxBufferSize(8 * mib, 2 * mib))
        assertEquals(12 * mib, FastMp4Muxer.computeMuxBufferSize(4 * mib, 12 * mib))
        assertEquals(32 * mib, FastMp4Muxer.computeMuxBufferSize(Int.MAX_VALUE, 0))
        assertEquals(32 * mib, FastMp4Muxer.computeMuxBufferSize(0, Int.MAX_VALUE))
    }

    @Test fun ptsOffsetsRebaseSharedTimelinePreservingLipSync() {
        assertEquals(0L to 0L, FastMp4Muxer.computePtsOffsets(0L, 0L))
        assertEquals(10_000_000L to 10_000_000L, FastMp4Muxer.computePtsOffsets(10_000_000L, 10_080_000L))
        assertEquals(10_000_000L to 10_000_000L, FastMp4Muxer.computePtsOffsets(10_080_000L, 10_000_000L))
        assertEquals(100L to 100L, FastMp4Muxer.computePtsOffsets(100L, 5_000_100L))
    }

    @Test fun ptsOffsetsPreserveNegativeEditListAndOpenGopTimelines() {
        assertEquals(-33_333L to -33_333L, FastMp4Muxer.computePtsOffsets(-33_333L, 0L))
        assertEquals(-100L to -100L, FastMp4Muxer.computePtsOffsets(-100L, 200L))
        assertEquals(-100L to -100L, FastMp4Muxer.computePtsOffsets(200L, -100L))
        assertEquals(-5_000_000L to -5_000_000L, FastMp4Muxer.computePtsOffsets(-5_000_000L, 0L))
    }

    @Test fun ptsOffsetsRebaseDisjointTimelinesIndependently() {
        assertEquals(100L to 5_000_101L, FastMp4Muxer.computePtsOffsets(100L, 5_000_101L))
        assertEquals(99_000_000L to 10L, FastMp4Muxer.computePtsOffsets(99_000_000L, 10L))
        assertEquals(Long.MIN_VALUE to -1L, FastMp4Muxer.computePtsOffsets(Long.MIN_VALUE, -1L))
        assertEquals(-1L to Long.MIN_VALUE, FastMp4Muxer.computePtsOffsets(-1L, Long.MIN_VALUE))
        assertEquals(Long.MAX_VALUE to -1L, FastMp4Muxer.computePtsOffsets(Long.MAX_VALUE, -1L))
        assertEquals(-1L to Long.MAX_VALUE, FastMp4Muxer.computePtsOffsets(-1L, Long.MAX_VALUE))
        assertEquals(Long.MIN_VALUE to Long.MAX_VALUE, FastMp4Muxer.computePtsOffsets(Long.MIN_VALUE, Long.MAX_VALUE))
    }

    @Test fun ptsOffsetsHandleSyncWindowAtLongBoundsWithoutOverflow() {
        assertEquals(Long.MIN_VALUE to Long.MIN_VALUE, FastMp4Muxer.computePtsOffsets(Long.MIN_VALUE, Long.MIN_VALUE + 5_000_000L))
        assertEquals(Long.MIN_VALUE to Long.MIN_VALUE + 5_000_001L, FastMp4Muxer.computePtsOffsets(Long.MIN_VALUE, Long.MIN_VALUE + 5_000_001L))
        assertEquals(Long.MAX_VALUE - 5_000_000L to Long.MAX_VALUE - 5_000_000L, FastMp4Muxer.computePtsOffsets(Long.MAX_VALUE, Long.MAX_VALUE - 5_000_000L))
        assertEquals(Long.MAX_VALUE - 1L to Long.MAX_VALUE - 1L, FastMp4Muxer.computePtsOffsets(Long.MAX_VALUE - 1L, Long.MAX_VALUE))
    }

    @Test fun muxAllowsVideoBFramesButRejectsInvalidAndNonIncreasingAudioSamples() {
        assertTrue(FastMp4Muxer.shouldWriteSample(100, 10L, 20L, true))
        assertFalse(FastMp4Muxer.shouldWriteSample(100, 10L, 20L, false))
        assertFalse(FastMp4Muxer.shouldWriteSample(100, 20L, 20L, false))
        assertTrue(FastMp4Muxer.shouldWriteSample(100, 21L, 20L, false))
        assertFalse(FastMp4Muxer.shouldWriteSample(0, 10L, -1L, true))
        assertFalse(FastMp4Muxer.shouldWriteSample(-1, 10L, -1L, false))
        assertFalse(FastMp4Muxer.shouldWriteSample(100, -1L, -2L, true))
    }

    @Test fun replaceAtomicallyReplacesExistingAndPreservesContent() {
        val dir = kotlin.io.path.createTempDirectory("dl_atomic_").toFile()
        try {
            val output = File(dir, "video.mp4").apply { writeBytes("old-bytes".toByteArray()) }
            val part = File(dir, "video.mp4.part").apply { writeBytes("new-media-bytes".toByteArray()) }
            StreamingDownloader.replaceAtomically(part, output)
            assertFalse(part.exists())
            assertEquals("new-media-bytes", output.readText())
            assertFalse(File(dir, "video.mp4.bak").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun replaceAtomicallyRestoresBackupIfSourcePartMissing() {
        val dir = kotlin.io.path.createTempDirectory("dl_restore_").toFile()
        try {
            val output = File(dir, "video.mp4").apply { writeBytes("existing-good".toByteArray()) }
            val missingPart = File(dir, "video.mp4.part")
            assertThrows(NoSuchFileException::class.java) {
                StreamingDownloader.replaceAtomically(missingPart, output)
            }
            assertEquals("existing-good", output.readText())
            assertFalse(File(dir, "video.mp4.bak").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun hasSpaceForDownloadEnforcesReserveHeadroom() {
        assertFalse(StreamingDownloader.hasSpaceForDownload(usableBytes = 20L * 1024 * 1024, expectedBytes = 15L * 1024 * 1024))
        assertTrue(StreamingDownloader.hasSpaceForDownload(usableBytes = 25L * 1024 * 1024, expectedBytes = 15L * 1024 * 1024))
        assertFalse(StreamingDownloader.hasSpaceForDownload(usableBytes = 20L * 1024 * 1024, expectedBytes = 0L))
        assertTrue(StreamingDownloader.hasSpaceForDownload(usableBytes = 40L * 1024 * 1024, expectedBytes = 0L))
    }
}
