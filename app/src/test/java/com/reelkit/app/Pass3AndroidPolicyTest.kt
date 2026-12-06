package com.reelkit.app

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.Matrix
import com.reelkit.app.ads.AdManager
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
            assertEquals(entries, Json.decodeFromString<VaultIntakeManifest>(Json.encodeToString(VaultIntakeManifest(entries))).items)
        } finally { file.delete() }
    }
}
