package com.reelkit.app

import com.reelkit.app.service.ProcessingJobManager
import com.reelkit.app.service.ProcessingJobState
import com.reelkit.app.tools.Jump3rPcmEncoder
import com.reelkit.app.tools.VideoCompressorEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
