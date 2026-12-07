package com.reelkit.app

import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.reelkit.app.ads.TimedActionGate
import com.reelkit.app.links.InitialUrlConsumer
import com.reelkit.app.links.LinkSaverViewModel
import com.reelkit.app.tools.Media3StallWatchdog
import com.reelkit.app.tools.replaceOutputPreservingPassOne
import com.reelkit.app.tools.resolveJobStartNullOutcome
import com.reelkit.app.ui.components.PreviewPlayerHandle
import com.reelkit.app.ui.navigation.SharedMediaKind
import com.reelkit.app.ui.navigation.StagedSharedItem
import com.reelkit.app.ui.navigation.canOpenSharedToolRoute
import com.reelkit.app.ui.navigation.classifySharedItemKind
import com.reelkit.app.ui.navigation.isAllAudioSharedBatch
import com.reelkit.app.vault.VaultCrypto
import com.reelkit.app.vault.moveFileAtomically
import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
class Pass8ArchitectureTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private fun file(name: String, bytes: ByteArray = byteArrayOf(1, 2, 3)): File =
        File(temporaryFolder.root, name).apply { writeBytes(bytes) }

    private fun sourceFile(relativePath: String): File =
        listOf(File("src/main/$relativePath"), File("app/src/main/$relativePath"))
            .firstOrNull { it.isFile } ?: error("Cannot locate source: $relativePath")

    @Test fun initialUrlConsumerIgnoresBlankAndPreviouslyHandledUrls() {
        val consumer = InitialUrlConsumer()
        val probed = mutableListOf<String>()
        assertFalse(consumer.consumeInitialUrlIfNeeded(null, probed::add))
        assertFalse(consumer.consumeInitialUrlIfNeeded("  ", probed::add))
        assertTrue(consumer.consumeInitialUrlIfNeeded("https://example.com/a", probed::add))
        assertFalse(consumer.consumeInitialUrlIfNeeded("https://example.com/a", probed::add))
        assertTrue(consumer.consumeInitialUrlIfNeeded("https://example.com/b", probed::add))
        assertFalse(consumer.consumeInitialUrlIfNeeded("https://example.com/a", probed::add))
        assertEquals(listOf("https://example.com/a", "https://example.com/b"), probed)
    }

    @Test fun recreatedScreenRetainsDownloadAndDoesNotReprobeInitialUrl() {
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                LinkSaverViewModel(RuntimeEnvironment.getApplication()) as T
        }
        try {
            val first = ViewModelProvider(store, factory)[LinkSaverViewModel::class.java]
            var probes = 0
            first.initialUrlConsumer.consumeInitialUrlIfNeeded("https://example.com/large.mp4") { probes++ }
            val download = first.viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { awaitCancellation() }
            first.job = download
            first.busy = true
            first.url = "https://example.com/large.mp4"
            first.fallbackUrl = "https://example.com/public-page"

            val recreated = ViewModelProvider(store, factory)[LinkSaverViewModel::class.java]
            assertSame(first, recreated)
            assertFalse(recreated.initialUrlConsumer.consumeInitialUrlIfNeeded(first.url) {
                recreated.job?.cancel()
                probes++
            })
            assertEquals(1, probes)
            assertSame(download, recreated.job)
            assertTrue(download.isActive)
            assertTrue(recreated.busy)
            assertEquals("https://example.com/public-page", recreated.fallbackUrl)
            store.clear()
            assertFalse(download.isActive)
        } finally {
            store.clear()
        }
    }

    @Test fun itemMimeTakesPriorityOverConflictingNamesAndUriExtensions() {
        assertEquals(SharedMediaKind.VIDEO, classifySharedItemKind("video/mp4", "voice.mp3", "content://share/photo.jpg"))
        assertEquals(SharedMediaKind.AUDIO, classifySharedItemKind("audio/ogg", "clip.mp4", "content://share/image.png"))
        assertEquals(SharedMediaKind.IMAGE, classifySharedItemKind("image/webp", "voice.m4a", "content://share/clip.mov"))
    }

    @Test fun displayNameRecognizesCommonVideoExtensions() {
        listOf("mp4", "mov", "mkv", "webm").forEach { extension ->
            assertEquals(extension, SharedMediaKind.VIDEO, classifySharedItemKind("application/octet-stream", "clip.${extension.uppercase()}", "content://share/123"))
        }
    }

    @Test fun displayNameRecognizesCommonAudioExtensions() {
        listOf("mp3", "m4a", "aac", "wav", "ogg", "opus").forEach { extension ->
            assertEquals(extension, SharedMediaKind.AUDIO, classifySharedItemKind(null, "recording.${extension.uppercase()}", "content://share/123"))
        }
    }

    @Test fun displayNameRecognizesCommonImageExtensions() {
        listOf("jpg", "jpeg", "png", "webp", "gif").forEach { extension ->
            assertEquals(extension, SharedMediaKind.IMAGE, classifySharedItemKind("*/*", "photo.${extension.uppercase()}", "content://share/123"))
        }
    }

    @Test fun uriExtensionWorksWithoutProviderMetadataAndIgnoresQueryAndFragment() {
        assertEquals(SharedMediaKind.AUDIO, classifySharedItemKind(null, null, "content://share/voice.OPUS?token=x#preview"))
        assertEquals(SharedMediaKind.IMAGE, classifySharedItemKind(null, null, "file:///share/picture.JPEG#preview"))
        assertEquals(SharedMediaKind.VIDEO, classifySharedItemKind(null, null, "content://share/video.MOV?download=true"))
        assertEquals(SharedMediaKind.AUDIO, classifySharedItemKind(null, null, "content://share/12345", intentMimeType = "audio/*"))
        assertEquals(SharedMediaKind.IMAGE, classifySharedItemKind("*/*", "opaque", "content://share/12345", intentMimeType = "image/*"))
        assertEquals(SharedMediaKind.VIDEO, classifySharedItemKind(null, "clip.mp4", "content://share/12345", intentMimeType = "image/*"))
        assertEquals(SharedMediaKind.VIDEO, classifySharedItemKind(null, null, "content://share/12345"))
    }

    @Test fun audioMergeRequiresAtLeastTwoIndividuallyClassifiedAudioItems() {
        fun item(name: String) = StagedSharedItem("content://share/$name", classifySharedItemKind(null, name, "content://share/$name"))
        val audio = listOf(item("one.mp3"), item("two.opus"))
        assertTrue(isAllAudioSharedBatch(audio))
        assertFalse(isAllAudioSharedBatch(emptyList()))
        assertFalse(isAllAudioSharedBatch(audio.take(1)))
        assertFalse(isAllAudioSharedBatch(audio + item("clip.mp4")))
        assertFalse(isAllAudioSharedBatch(listOf(item("photo.jpg"), item("clip.mp4"))))
    }

    @Test fun sharedNavigationProtectsActiveJobsForBothSameAndDifferentTools() {
        assertFalse(canOpenSharedToolRoute(hasActiveJob = true, currentRouteIsSameTool = true))
        assertFalse(canOpenSharedToolRoute(hasActiveJob = true, currentRouteIsSameTool = false))
        assertTrue(canOpenSharedToolRoute(hasActiveJob = false, currentRouteIsSameTool = true))
        assertTrue(canOpenSharedToolRoute(hasActiveJob = false, currentRouteIsSameTool = false))
    }

    @Test fun nullJobStartDistinguishesBusyStateFromSynchronousServiceFailure() {
        assertTrue(resolveJobStartNullOutcome(hadActiveJob = true, activeJobIdAfterNull = "existing"))
        assertTrue(resolveJobStartNullOutcome(hadActiveJob = false, activeJobIdAfterNull = "racing-job"))
        assertTrue(resolveJobStartNullOutcome(hadActiveJob = true, activeJobIdAfterNull = null))
        assertFalse(resolveJobStartNullOutcome(hadActiveJob = false, activeJobIdAfterNull = null))
    }

    @Test fun previewReleaseIsSynchronousOrderedAndIdempotentOnMainThread() {
        val operations = mutableListOf<String>()
        val callbackLoopers = mutableListOf<Looper?>()
        fun record(operation: String) { operations += operation; callbackLoopers += Looper.myLooper() }
        val handle = PreviewPlayerHandle({ record("stop") }, { record("clear") }, { record("release") })
        handle.releaseNow()
        assertEquals(listOf("stop", "clear", "release"), operations)
        assertTrue(callbackLoopers.all { it == Looper.getMainLooper() })
        handle.releaseNow()
        handle.releaseNow()
        assertEquals(3, operations.size)
    }

    @Test fun previewReleaseStillFreesCodecIfStopOrSurfaceClearingFails() {
        var releases = 0
        var clears = 0
        val handle = PreviewPlayerHandle(
            stop = { throw IllegalStateException("already stopped") },
            clearVideoSurface = { clears++; throw IllegalStateException("surface lost") },
            release = { releases++ },
        )
        handle.releaseNow()
        handle.releaseNow()
        assertEquals(1, clears)
        assertEquals(1, releases)
    }

    @Test fun absentEmptyEqualAndLargerSecondPassPreserveFirstPassExactly() {
        val passOneBytes = ByteArray(100) { (it * 7).toByte() }
        val first = file("first.mp4", passOneBytes)
        val candidates = listOf(null, File(temporaryFolder.root, "missing.mp4"), file("empty.mp4", byteArrayOf()), file("equal.mp4", ByteArray(100)), file("larger.mp4", ByteArray(101)))
        candidates.forEachIndexed { index, candidate ->
            val output = file("output_$index.mp4", byteArrayOf(99))
            assertFalse(replaceOutputPreservingPassOne(first, candidate, output))
            assertArrayEquals(passOneBytes, output.readBytes())
            assertArrayEquals(passOneBytes, first.readBytes())
        }
    }

    @Test fun strictlySmallerSecondPassReplacesOutputAndPreservesPassOne() {
        val first = file("first.mp4", ByteArray(100) { 7 })
        val candidate = file("second.mp4", ByteArray(99) { 8 })
        val output = file("output.mp4", byteArrayOf(9))
        assertTrue(replaceOutputPreservingPassOne(first, candidate, output))
        assertArrayEquals(candidate.readBytes(), output.readBytes())
        assertArrayEquals(ByteArray(100) { 7 }, first.readBytes())
        assertTrue(temporaryFolder.root.listFiles()!!.none { it.extension == "tmp" })
    }

    @Test fun firstPassCanAlreadyBeTheOutputAndStillSurvivesUnusableCandidate() {
        val output = file("first.mp4", ByteArray(100) { 7 })
        assertFalse(replaceOutputPreservingPassOne(output, null, output))
        assertArrayEquals(ByteArray(100) { 7 }, output.readBytes())
        val candidate = file("second.mp4", byteArrayOf(1))
        assertTrue(replaceOutputPreservingPassOne(output, candidate, output))
        assertArrayEquals(byteArrayOf(1), output.readBytes())
    }

    @Test fun failedSecondPassReplacementKeepsFirstPassAndRemovesStagingFile() {
        val first = file("first.mp4", ByteArray(100) { 7 })
        val candidate = file("second.mp4", byteArrayOf(1))
        val output = temporaryFolder.newFolder("blocked-output")
        val sentinel = File(output, "keep.txt").apply { writeText("keep") }
        assertThrows(IOException::class.java) { replaceOutputPreservingPassOne(first, candidate, output) }
        assertArrayEquals(ByteArray(100) { 7 }, first.readBytes())
        assertEquals("keep", sentinel.readText())
        assertTrue(temporaryFolder.root.listFiles()!!.none { it.extension == "tmp" })
    }

    @Test fun media3WatchdogTimesOutEvenWithoutAvailableProgress() {
        var now = 0L
        val watchdog = Media3StallWatchdog(stallTimeoutMs = 100L, hardCapMs = 1_000L, clock = { now })
        assertFalse(watchdog.isTimedOut(null))
        now = 99L
        assertFalse(watchdog.isTimedOut(null))
        now = 100L
        assertTrue(watchdog.isTimedOut(null))
    }

    @Test fun media3WatchdogOnlyExtendsStallDeadlineWhenProgressMovesForward() {
        var now = 0L
        val watchdog = Media3StallWatchdog(stallTimeoutMs = 100L, hardCapMs = 1_000L, clock = { now })
        now = 40L
        assertFalse(watchdog.isTimedOut(60))
        now = 80L
        assertFalse(watchdog.isTimedOut(20))
        now = 139L
        assertFalse(watchdog.isTimedOut(60))
        now = 140L
        assertTrue(watchdog.isTimedOut(60))
    }

    @Test fun media3WatchdogAllowsAdvancingProgressButEnforcesHardCap() {
        var now = 0L
        val watchdog = Media3StallWatchdog(stallTimeoutMs = 100L, hardCapMs = 200L, clock = { now })
        listOf(40L, 80L, 120L, 160L, 199L).forEachIndexed { index, time ->
            now = time
            assertFalse(watchdog.isTimedOut(index + 1))
        }
        now = 200L
        assertTrue(watchdog.isTimedOut(99))
    }

    @Test fun anchoredAdaptiveBannerSlotHasMinimumHeightWithoutFixedClipping() {
        val source = sourceFile("java/com/reelkit/app/ui/components/StudioComponents.kt").readText()
        val slot = source.substringAfter("fun FixedHeightAdBannerSlot(").substringBefore("@Composable")
        assertTrue(slot.contains(".heightIn(min = 60.dp)"))
        assertFalse(slot.contains(".height(60.dp)"))
    }

    @Test fun timedGateRejectsConcurrentAcquisitionUntilMatchingTokenIsReleased() {
        val gate = TimedActionGate(staleTimeoutMs = 100L, clock = { 0L })
        val token = gate.tryAcquire()!!
        assertNull(gate.tryAcquire())
        gate.release(token + 1L)
        assertNull(gate.tryAcquire())
        gate.release(token)
        val next = gate.tryAcquire()
        assertNotNull(next)
        assertNotEquals(token, next)
    }

    @Test fun timedGateRecoversAtStaleDeadlineAndIgnoresLateReleaseOfOldToken() {
        var now = 0L
        val gate = TimedActionGate(staleTimeoutMs = 100L, clock = { now })
        val old = gate.tryAcquire()!!
        now = 99L
        assertNull(gate.tryAcquire())
        now = 100L
        val recovered = gate.tryAcquire()!!
        assertNotEquals(old, recovered)
        gate.release(old)
        gate.release(old)
        assertNull(gate.tryAcquire())
        gate.release(recovered)
        assertNotNull(gate.tryAcquire())
    }

    @Test fun timedGateDoubleReleaseCannotUnlockSubsequentAction() {
        val gate = TimedActionGate(clock = { 0L })
        val first = gate.tryAcquire()!!
        gate.release(first)
        gate.release(first)
        val second = gate.tryAcquire()!!
        gate.release(first)
        assertNull(gate.tryAcquire())
        gate.release(second)
        assertNotNull(gate.tryAcquire())
    }

    @Test fun timedGateHasOnlyOneWinnerAcrossCompetingThreads() {
        val gate = TimedActionGate(clock = { 0L })
        val executor = Executors.newFixedThreadPool(4)
        try {
            val winners = executor.invokeAll(List(16) { Callable { gate.tryAcquire() } }).mapNotNull { it.get() }
            assertEquals(1, winners.size)
            gate.release(winners.single())
            assertNotNull(gate.tryAcquire())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun atomicMoveReplacesTargetExactlyAndConsumesSource() {
        val source = file("upgrade.v2tmp", ByteArray(64) { it.toByte() })
        val target = file("encrypted.rkv", ByteArray(100) { 99 })
        val expected = source.readBytes()
        moveFileAtomically(source, target)
        assertArrayEquals(expected, target.readBytes())
        assertFalse(source.exists())
    }

    @Test fun failedAtomicMoveDoesNotTruncateExistingTarget() {
        val target = file("encrypted.rkv", byteArrayOf(4, 5, 6))
        assertThrows(IOException::class.java) { moveFileAtomically(File(temporaryFolder.root, "missing.v2tmp"), target) }
        assertArrayEquals(byteArrayOf(4, 5, 6), target.readBytes())
    }

    @Test fun vaultSweepDeletesOnlyOldUntrackedVaultFilesAndUpgradeTemps() {
        val now = 2_000_000L
        val minAge = 600_000L
        fun oldFile(name: String) = file(name).apply { assertTrue(setLastModified(now - minAge - 1L)) }
        val orphan = oldFile("orphan.rkv")
        val orphanTemp = oldFile("orphan.rkv.v2tmp")
        val tracked = oldFile("tracked.rkv")
        val freshTemp = file("fresh.v2tmp").apply { assertTrue(setLastModified(now - minAge + 1L)) }
        val future = file("future.rkv").apply { assertTrue(setLastModified(now + 1L)) }
        val unrelated = oldFile("keep.txt")
        val nestedDirectory = temporaryFolder.newFolder("nested.rkv")
        val nestedFile = File(nestedDirectory, "nested.rkv").apply { writeBytes(byteArrayOf(7)); setLastModified(now - minAge - 1L) }

        assertEquals(2, VaultCrypto.sweepOrphanedVaultFiles(temporaryFolder.root, setOf(tracked.absolutePath), minAge, now))
        assertFalse(orphan.exists())
        assertFalse(orphanTemp.exists())
        listOf(tracked, freshTemp, future, unrelated, nestedFile).forEach { assertTrue(it.name, it.isFile) }
        assertEquals(0, VaultCrypto.sweepOrphanedVaultFiles(temporaryFolder.root, setOf(tracked.absolutePath), minAge, now))
    }

    @Test fun vaultSweepRecognizesNormalizedTrackedPathsAndSkipsMissingDirectory() {
        val now = 2_000_000L
        val tracked = file("tracked.rkv").apply { setLastModified(1L) }
        val nonCanonicalPath = File(temporaryFolder.root, ".${File.separator}tracked.rkv").path
        assertEquals(0, VaultCrypto.sweepOrphanedVaultFiles(temporaryFolder.root, setOf(nonCanonicalPath), nowMs = now))
        assertTrue(tracked.exists())
        assertEquals(0, VaultCrypto.sweepOrphanedVaultFiles(File(temporaryFolder.root, "absent"), emptySet(), nowMs = now))
    }
}
