package com.reelkit.app

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.Matrix
import androidx.fragment.app.FragmentActivity
import com.reelkit.app.ads.AdManager
import com.reelkit.app.ads.canFallbackToAdsOnUmpError
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import com.reelkit.app.service.MediaProcessingService
import com.reelkit.app.ads.findActivity
import com.reelkit.app.vault.*
import com.reelkit.app.whatsapp.stickers.exifTransformMatrix
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
class Pass3AndroidPolicyTest {
    @Test fun activityUnwrappingHandlesNestedAndNonActivityContexts() {
        val activity = Robolectric.buildActivity(Activity::class.java).get()
        assertSame(activity, ContextWrapper(ContextWrapper(activity)).findActivity())
        assertSame(activity, activity.findActivity())
        assertNull(ContextWrapper(RuntimeEnvironment.getApplication()).findActivity())
        val cycle = object : ContextWrapper(null) { override fun getBaseContext() = this }
        assertNull(cycle.findActivity())
        val fragmentActivity = Robolectric.buildActivity(FragmentActivity::class.java).get()
        assertSame(fragmentActivity, ContextWrapper(ContextWrapper(fragmentActivity)).findActivity() as? FragmentActivity)
        assertNull(ContextWrapper(ContextWrapper(activity)).findActivity() as? FragmentActivity)
    }

    @Test fun cooldownStartsAtDismissalAfterLongAd() {
        val dismissed = 120_000L
        assertFalse(AdManager.shouldShowInterstitial(dismissed + 4_999L, dismissed, 5_000L, true, true))
        assertTrue(AdManager.shouldShowInterstitial(dismissed + 5_000L, dismissed, 5_000L, true, true))
    }

    @Test fun everyExifOrientationMapsAsExpected() {
        val expected = listOf(
            floatArrayOf(2f, 3f), floatArrayOf(-2f, 3f), floatArrayOf(-2f, -3f),
            floatArrayOf(2f, -3f), floatArrayOf(3f, 2f), floatArrayOf(-3f, 2f),
            floatArrayOf(-3f, -2f), floatArrayOf(3f, -2f),
        )
        expected.forEachIndexed { index, point ->
            val actual = floatArrayOf(2f, 3f)
            exifTransformMatrix(index + 1).mapPoints(actual)
            assertArrayEquals("orientation ${index + 1}", point, actual, 0.001f)
        }
        assertTrue(exifTransformMatrix(0).isIdentity)
    }

    @Test fun intakeManifestPreservesCleanupAndLibraryMetadata() {
        val entries = listOf(VaultIntakeItem("file:///source.mp4", listOf("/source.mp4"), 42L, "content://media/external/video/media/42"), VaultIntakeItem("content://picked/2"))
        val file = writeVaultIntakeManifest(RuntimeEnvironment.getApplication(), entries)
        try {
            assertEquals("vault_intake", file.parentFile?.name)
            assertEquals(entries, Json.decodeFromString<VaultIntakeManifest>(file.readText()).items)
            assertFalse(java.io.File(file.parentFile, "${file.name}.tmp").exists())
            assertEquals(entries, Json.decodeFromString<VaultIntakeManifest>(Json.encodeToString(VaultIntakeManifest(entries))).items)
        } finally { file.delete() }
    }

    @Test fun duplicateOnboardingManifestReusesSamePathsButKeepsDifferentBatches() {
        val context = RuntimeEnvironment.getApplication()
        val items = listOf(VaultIntakeItem("file:///pass4_a.mp4", listOf("/pass4_a.mp4")), VaultIntakeItem("file:///pass4_b.mp4"))
        val first = writeVaultIntakeManifest(context, items)
        val duplicate = writeVaultIntakeManifest(context, items.reversed())
        val different = writeVaultIntakeManifest(context, items.take(1))
        try {
            assertEquals(first.canonicalPath, duplicate.canonicalPath)
            assertNotEquals(first.canonicalPath, different.canonicalPath)
            assertEquals(items, Json.decodeFromString<VaultIntakeManifest>(first.readText()).items)
        } finally { first.delete(); different.delete() }
    }

    @Test fun mixedProductionBannerCannotBypassConsentFailure() {
        val test = "ca-app-pub-3940256099942544/123"
        assertFalse(canFallbackToAdsOnUmpError(false, "ca-app-pub-production/banner", test, test, false))
    }

    @Test fun bothServiceTimeoutOverloadsAreDeclared() {
        assertNotNull(MediaProcessingService::class.java.getDeclaredMethod("onTimeout", Int::class.javaPrimitiveType))
        assertNotNull(MediaProcessingService::class.java.getDeclaredMethod("onTimeout", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun interstitialGateRejectsConcurrentAttemptAndReleasesOnEarlyReturn() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val activity = Robolectric.buildActivity(Activity::class.java).get()
            AdManager.showingInterstitial.set(true)
            assertFalse(AdManager.maybeShowInterstitial(activity))
            assertTrue(AdManager.showingInterstitial.get())
            AdManager.showingInterstitial.set(false)
            assertFalse(AdManager.maybeShowInterstitial(activity))
            assertFalse(AdManager.showingInterstitial.get())
        } finally {
            AdManager.showingInterstitial.set(false)
            Dispatchers.resetMain()
        }
    }

    @Test fun actionGateRejectsReentrantLaunchAndRecoversAfterThrownAction() {
        val context = RuntimeEnvironment.getApplication()
        var calls = 0
        runBlocking {
            AdManager.showInterstitialBeforeAction(context) {
                calls++
                runBlocking { AdManager.showInterstitialBeforeAction(context) { calls++ } }
            }
            assertEquals(1, calls)
            try {
                AdManager.showInterstitialBeforeAction(context) { throw IllegalStateException("share failed") }
                fail("expected action failure")
            } catch (_: IllegalStateException) { }
            AdManager.showInterstitialBeforeAction(context) { calls++ }
        }
        assertEquals(2, calls)
    }

    @Test fun preexistingDuplicateIntakesArePrunedWithoutTouchingOtherFiles() {
        val context = RuntimeEnvironment.getApplication()
        val items = listOf(VaultIntakeItem("file:///pass4_duplicate_prune.mp4"))
        val first = writeVaultIntakeManifest(context, items)
        val duplicate = java.io.File(first.parentFile, "zz_duplicate.rki").apply { writeText(first.readText()) }
        val malformed = java.io.File(first.parentFile, "malformed.rki").apply { writeText("not json") }
        try {
            assertEquals(first.canonicalPath, writeVaultIntakeManifest(context, items).canonicalPath)
            assertFalse(duplicate.exists())
            assertTrue(malformed.exists())
        } finally { first.delete(); duplicate.delete(); malformed.delete() }
    }

    @Test fun rawDurationFallsBackToTenMinutesWhenMetadataIsUnavailable() {
        assertEquals(600_000L, com.reelkit.app.links.readRawDurationMs(java.io.File(RuntimeEnvironment.getApplication().cacheDir, "missing_pass4.mp4")))
    }
}
