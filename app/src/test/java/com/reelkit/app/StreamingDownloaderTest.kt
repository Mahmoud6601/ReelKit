package com.reelkit.app

import com.reelkit.app.links.StreamingDownloader
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class StreamingDownloaderTest {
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
}
