package com.reelkit.app

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.util.DisplayMetrics
import com.reelkit.app.service.ProcessingJobManager
import com.reelkit.app.service.ProcessingJobState
import com.reelkit.app.tools.ConstantSpeedProvider
import com.reelkit.app.ui.components.formatUserFacingError
import com.reelkit.app.vault.VaultKeyInvalidatedException
import java.io.IOException
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class Pass9HardeningTest {
    // Explicit resources keep these checks offline and independent of an Android resource manifest.
    private fun contextWithStrings(strings: Map<Int, String>): Context {
        val base = RuntimeEnvironment.getApplication()
        val resources = object : Resources(base.assets, DisplayMetrics(), Configuration()) {
            override fun getText(id: Int): CharSequence = strings[id] ?: throw NotFoundException("No test string")
        }
        return object : ContextWrapper(base) {
            override fun getResources(): Resources = resources
        }
    }

    @Test
    fun errorsMapNestedCausesAndPreserveLocalizedPolicyAndFormattedMessages() {
        val context = contextWithStrings(mapOf(
            R.string.processing_timeout_friendly to "timeout friendly",
            R.string.media_no_space to "storage friendly",
            R.string.storage_permission_required to "permission friendly",
            R.string.vault_key_invalidated to "vault friendly",
            R.string.youtube_policy_message to "localized YouTube policy",
            R.string.mp3_unsupported_format to "Use M4A instead (%1\$dch @ %2\$dHz).",
        ))
        assertEquals("timeout friendly", formatUserFacingError(context, "Export failed", IOException(TimeoutException())))
        assertEquals("storage friendly", formatUserFacingError(context, "Export failed", IOException(IOException("write: ENOSPC"))))
        assertEquals("permission friendly", formatUserFacingError(context, "denied", IOException(SecurityException())))
        assertEquals("vault friendly", formatUserFacingError(context, "decrypt failed", IOException(VaultKeyInvalidatedException())))
        assertEquals("localized YouTube policy", formatUserFacingError(context, "localized YouTube policy", SecurityException()))
        assertEquals("Use M4A instead (6ch @ 96000Hz).", formatUserFacingError(context, "Use M4A instead (6ch @ 96000Hz)."))
    }

    @Test
    fun technicalErrorsUseRequestedFallbackAndMissingResourcesAreSafe() {
        val context = contextWithStrings(mapOf(R.string.download_failed to "download friendly"))
        assertEquals("download friendly", formatUserFacingError(context, "HTTP 503 failed: java.io.IOException", fallbackRes = R.string.download_failed))
        assertEquals("Processing failed", formatUserFacingError(context, null))
        assertEquals("Please choose another clip", formatUserFacingError(context, "Please choose another clip"))
    }

    @Test
    fun managerRetainsFailureCauseAndRunsInjectedStopHook() = runTest {
        val failure = IllegalStateException("Codec failed: broken input")
        var stopped = false
        val manager = ProcessingJobManager(
            context = null,
            dispatcher = StandardTestDispatcher(testScheduler),
            startServiceAction = { _, _ -> },
            stopServiceAction = { _ -> stopped = true },
        )
        manager.start("quick failure") { throw failure }
        advanceUntilIdle()
        val state = manager.state.value
        assertTrue(state is ProcessingJobState.Failed)
        state as ProcessingJobState.Failed
        assertEquals(failure.message, state.errorMessage)
        assertSame(failure, state.cause)
        assertTrue(stopped)
    }

    @Test
    fun constantSpeedClampsAndNeverSchedulesAnotherChange() {
        assertEquals(0.5f, ConstantSpeedProvider(0.1f).getSpeed(0), 0f)
        assertEquals(2f, ConstantSpeedProvider(3f).getSpeed(1_000_000), 0f)
        val halfSpeed = ConstantSpeedProvider(0.5f)
        assertEquals(0.5f, halfSpeed.getSpeed(10_000_000), 0f)
        assertEquals(androidx.media3.common.C.TIME_UNSET, halfSpeed.getNextSpeedChangeTimeUs(0))
    }

    @Test
    fun previewLeaseDetachesViewBeforeReleaseExactlyOnceEvenWhenDetachFails() {
        val events = mutableListOf<String>()
        var viewAttached = true
        val lease = com.reelkit.app.ui.components.PreviewPlayerHandle.Lease(
            stop = { events += "stop" },
            clearVideoSurface = { events += "clear" },
            release = {
                assertTrue("PlayerView must detach before its player is released", !viewAttached)
                events += "release"
            },
        )
        lease.registerDetachCallback {
            viewAttached = false
            events += "detach"
            throw IllegalStateException("View is already detached")
        }
        lease.releaseNow()
        lease.releaseNow()
        assertEquals(listOf("stop", "clear", "detach", "release"), events)
        assertTrue(lease.released.get())

        // A view registering after release is detached immediately, without releasing twice.
        lease.registerDetachCallback { events += "late detach" }
        lease.releaseNow()
        assertEquals(listOf("stop", "clear", "detach", "release", "late detach"), events)
    }
}
