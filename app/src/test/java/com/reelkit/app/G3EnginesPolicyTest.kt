package com.reelkit.app

import com.reelkit.app.service.JobArtifacts
import com.reelkit.app.service.ProcessingJobManager
import com.reelkit.app.service.ProcessingJobState
import com.reelkit.app.tools.AudioTranscoder
import com.reelkit.app.tools.CompressionPreset
import com.reelkit.app.tools.Jump3rPcmEncoder
import com.reelkit.app.tools.StatusSplitterEngine
import com.reelkit.app.tools.VideoCompressorEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.cancellation.CancellationException

@OptIn(ExperimentalCoroutinesApi::class)
class G3EnginesPolicyTest {
    @Test
    fun compressorPassTwoSkipsBorderlineWithinTenPercent() {
        val target = 10_000_000L
        assertFalse(VideoCompressorEngine.shouldRunPassTwo(actualBytes = 10_500_000L, targetBytes = target, originalBytes = 20_000_000L))
        assertFalse(VideoCompressorEngine.shouldRunPassTwo(actualBytes = 11_000_000L, targetBytes = target, originalBytes = 20_000_000L))
        assertTrue(VideoCompressorEngine.shouldRunPassTwo(actualBytes = 11_000_001L, targetBytes = target, originalBytes = 20_000_000L))
    }

    @Test
    fun compressorPassTwoUsesOriginalRatioWhenTargetUnset() {
        assertFalse(VideoCompressorEngine.shouldRunPassTwo(actualBytes = 8_500_000L, targetBytes = 0L, originalBytes = 10_000_000L))
        assertTrue(VideoCompressorEngine.shouldRunPassTwo(actualBytes = 9_200_000L, targetBytes = 0L, originalBytes = 10_000_000L))
    }

    @Test
    fun jump3rFormatAndBufferSizing() {
        assertTrue(Jump3rPcmEncoder.isSupportedFormat(44_100, 2))
        assertTrue(Jump3rPcmEncoder.isSupportedFormat(16_000, 1))
        assertFalse(Jump3rPcmEncoder.isSupportedFormat(44_100, 6))
        assertFalse(Jump3rPcmEncoder.isSupportedFormat(96_000, 2))
        assertTrue(Jump3rPcmEncoder.worstCaseBufferBytes(16_384) >= ((1.25 * 16_384) + 7_200).toInt())
    }

    @Test
    fun processingJobManagerCatchesThrowableAndIgnoresLateUpdates() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var cleaned = false
        var lateUpdater: ((Float, String) -> Unit)? = null
        val manager = ProcessingJobManager(
            context = null,
            dispatcher = dispatcher,
            startServiceAction = { _, _ -> },
            stopServiceAction = { _ -> },
        )

        val jobId = manager.start("oom-test", cleanupPartial = { cleaned = true }) { update ->
            lateUpdater = update
            throw AssertionError("Simulated fatal error")
        }
        assertTrue(jobId != null)
        advanceUntilIdle()
        val failed = manager.state.value
        assertTrue(failed is ProcessingJobState.Failed)
        assertTrue(cleaned)

        lateUpdater?.invoke(0.99f, "zombie")
        assertEquals(failed, manager.state.value)
    }

    @Test
    fun processingJobManagerSurfacesForegroundServiceFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var cleaned = false
        val manager = ProcessingJobManager(
            context = null,
            dispatcher = dispatcher,
            startServiceAction = { _, _ -> throw SecurityException("FGS blocked") },
            stopServiceAction = { _ -> },
        )

        val id = manager.start("blocked-job", cleanupPartial = { cleaned = true }) { "never" }
        assertNull(id)
        assertTrue(cleaned)
        val state = manager.state.value
        assertTrue(state is ProcessingJobState.Failed && state.errorMessage.contains("FGS blocked"))
    }

    @Test
    fun processingJobManagerIgnoresLateEmissionAfterCompletion() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val manager = ProcessingJobManager(
            context = null,
            dispatcher = dispatcher,
            startServiceAction = { _, _ -> },
            stopServiceAction = { _ -> },
        )
        val leaked = CompletableDeferred<(Float, String) -> Unit>()
        val id = manager.start("complete-test") { update ->
            leaked.complete(update)
            "done"
        }
        assertTrue(id != null)
        advanceUntilIdle()
        assertTrue(manager.state.value is ProcessingJobState.Completed)
        leaked.await().invoke(0.5f, "late")
        assertTrue(manager.state.value is ProcessingJobState.Completed)
    }

    @Test
    fun processingJobManagerPublishesRunningBeforeStartingServiceAndPersistsArtifacts() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var stateDuringServiceStart: ProcessingJobState? = null
        lateinit var manager: ProcessingJobManager
        manager = ProcessingJobManager(
            context = null,
            dispatcher = dispatcher,
            startServiceAction = { _, _ -> stateDuringServiceStart = manager.state.value },
            stopServiceAction = { _ -> },
        )
        val id = manager.start("split", toolKey = "tool/status-splitter") { "done" }
        assertNotNull(id)
        assertTrue(stateDuringServiceStart is ProcessingJobState.Running)
        assertEquals(id, manager.activeJobIdForTool("tool/status-splitter"))
        advanceUntilIdle()
        assertNull(manager.activeJobIdForTool("tool/status-splitter"))

        val artifacts = JobArtifacts(id!!, "content://in/1", listOf("/tmp/out.mp4"), "VIDEO", note = "fallback")
        manager.saveArtifacts("tool/status-splitter", artifacts)
        assertEquals(artifacts, manager.getArtifacts("tool/status-splitter"))
        manager.clearArtifacts("tool/status-splitter")
        assertNull(manager.getArtifacts("tool/status-splitter"))
    }

    @Test
    fun splitterRejectsNonMonotonicPtsAndCompressorGuardsDirectCopyFrameDropAndRetry() {
        assertTrue(StatusSplitterEngine.isMonotonicVideoPts(Long.MIN_VALUE, 0L))
        assertTrue(StatusSplitterEngine.isMonotonicVideoPts(100_000L, 133_333L))
        assertFalse(StatusSplitterEngine.isMonotonicVideoPts(100_000L, 100_000L))
        assertFalse(StatusSplitterEngine.isMonotonicVideoPts(100_000L, 66_666L))

        assertTrue(VideoCompressorEngine.shouldApplyFrameDrop(24, 30f))
        assertFalse(VideoCompressorEngine.shouldApplyFrameDrop(30, 30f))
        assertTrue(VideoCompressorEngine.shouldApplyFrameDrop(30, 60f))

        assertTrue(VideoCompressorEngine.shouldRetryWithoutCbr(IllegalArgumentException("CBR unsupported")))
        assertFalse(VideoCompressorEngine.shouldRetryWithoutCbr(IOException("Disk full")))
        assertFalse(VideoCompressorEngine.shouldRetryWithoutCbr(CancellationException("cancelled")))

        assertTrue(
            VideoCompressorEngine.canDirectCopyForWhatsApp(
                CompressionPreset.WHATSAPP_OPTIMAL,
                10L * 1024 * 1024,
                "video/avc",
                "audio/mp4a-latm",
            ),
        )
        assertFalse(
            VideoCompressorEngine.canDirectCopyForWhatsApp(
                CompressionPreset.WHATSAPP_OPTIMAL,
                10L * 1024 * 1024,
                "video/hevc",
                "audio/mp4a-latm",
            ),
        )
        assertFalse(
            VideoCompressorEngine.canDirectCopyForWhatsApp(
                CompressionPreset.SPACE_SAVER,
                10L * 1024 * 1024,
                "video/avc",
                "audio/mp4a-latm",
            ),
        )
    }

    @Test
    fun audioTranscoderDownmixesMultiChannelPcmToStereo() {
        val frames = 10
        val input = ByteArray(frames * 6 * 2)
        val shorts = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        repeat(frames) { idx ->
            repeat(6) { ch -> shorts.put(((idx + 1) * (ch + 1) * 100).toShort()) }
        }
        val stereo = AudioTranscoder.downmixToStereo(input, 6)
        assertEquals(frames * 2 * 2, stereo.size)
        val outShorts = ByteBuffer.wrap(stereo).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val firstLeft = outShorts.get().toInt()
        val firstRight = outShorts.get().toInt()
        assertTrue(firstRight > firstLeft)
    }
}
