package com.reelkit.app

import com.reelkit.app.ads.canFallbackToAdsOnUmpError
import com.reelkit.app.links.buildInstagramRestoredCookieStrings
import com.reelkit.app.links.isNonInstagramWebHost
import com.reelkit.app.links.stagePostSlides
import com.reelkit.app.tools.requiredWorkingSpaceBytes
import com.reelkit.app.ui.navigation.ReelKitRoute
import com.reelkit.app.vault.*
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class Pass4PolicyTest {
    @Test fun restoredCookiesHaveDomainSecureLifetimeAndSensitiveHttpOnlyFlags() {
        val cookies = buildInstagramRestoredCookieStrings(" sessionid=abc== ; RUR=region; ds_user_id=42; ig_did=id; csrftoken=csrf; theme=dark ")
        assertEquals(6, cookies.size)
        cookies.forEach { assertTrue(it.contains("; Domain=.instagram.com; Path=/; Secure; Max-Age=31536000")) }
        cookies.take(4).forEach { assertTrue(it.endsWith("; HttpOnly")) }
        cookies.drop(4).forEach { assertFalse(it.contains("HttpOnly")) }
        assertTrue(cookies.first().startsWith("sessionid=abc==;"))
    }

    @Test fun restoredCookiesIgnoreBlankAndMalformedPairsAndAllowEmptyValues() {
        assertTrue(buildInstagramRestoredCookieStrings(" ; junk ; =value; ").isEmpty())
        assertEquals(listOf("empty=; Domain=.instagram.com; Path=/; Secure; Max-Age=31536000"), buildInstagramRestoredCookieStrings("empty="))
    }

    @Test fun instagramOnlyVisitsIncludeAuthAndCdnButRejectLookalikes() {
        listOf("https://www.instagram.com/a", "https://instagram.com", "https://s.cdninstagram.com/x", "https://cdninstagram.com", "https://a.fbcdn.net/x", "https://fbcdn.net", "https://WWW.INSTAGRAM.COM").forEach {
            assertFalse(it, isNonInstagramWebHost(it))
        }
        listOf("https://example.com", "http://example.org", "https://instagram.com.evil.com", "https://evilcdninstagram.com", "https://evilfbcdn.net", "http://facebook.com", "https://www.facebook.com/watch", "https://static.fbsbx.com").forEach {
            assertTrue(it, isNonInstagramWebHost(it))
        }
        listOf("about:blank", "data:text/plain,hello", "blob:https://example.com/42", "not a url").forEach { assertFalse(isNonInstagramWebHost(it)) }
    }

    @Test fun consentErrorRequiresAllThreeTestUnitsUnlessDebugOrConsentNotRequired() {
        val testId = "ca-app-pub-3940256099942544/123"
        val production = "ca-app-pub-123456789/123"
        for (mask in 0..7) {
            val ids = (0..2).map { if (mask and (1 shl it) == 0) testId else production }
            assertEquals(mask == 0, canFallbackToAdsOnUmpError(false, ids[0], ids[1], ids[2], false))
            assertTrue(canFallbackToAdsOnUmpError(true, ids[0], ids[1], ids[2], false))
            assertTrue(canFallbackToAdsOnUmpError(false, ids[0], ids[1], ids[2], true))
        }
        assertFalse(canFallbackToAdsOnUmpError(false, "", testId, testId, false))
    }

    @Test fun workingSpaceUsesRouteSpecificEstimates() {
        val mib = 1024L * 1024
        val large = 1200 * mib
        assertEquals(16 * mib + 100L, requiredWorkingSpaceBytes(ReelKitRoute.QuickEdit, 100L))
        assertEquals(32 * mib, requiredWorkingSpaceBytes(ReelKitRoute.AudioExtractor, large))
        assertEquals(100L, requiredWorkingSpaceBytes(ReelKitRoute.AudioExtractor, 100L))
        assertEquals(1L, requiredWorkingSpaceBytes(ReelKitRoute.AudioExtractor, -1L))
        assertEquals(31 * mib, requiredWorkingSpaceBytes(ReelKitRoute.VideoCompressor, large))
        assertEquals(21 * mib, requiredWorkingSpaceBytes(ReelKitRoute.VideoCompressor, large, -1))
        assertEquals(66 * mib, requiredWorkingSpaceBytes(ReelKitRoute.VideoCompressor, large, 50))
        listOf(ReelKitRoute.QuickEdit, ReelKitRoute.VerticalBlur, ReelKitRoute.StatusSplitter).forEach {
            assertEquals(1216 * mib, requiredWorkingSpaceBytes(it, large))
            assertEquals(16 * mib, requiredWorkingSpaceBytes(it, -1L))
        }
    }

    @Test fun intakeFailureCheckpointsOnlyCompletedItemsAndCanResume() = runTest {
        val dir = kotlin.io.path.createTempDirectory("intake").toFile()
        try {
            val items = (1..3).map { VaultIntakeItem("file:///source$it", listOf("/source$it"), it.toLong(), "content://media/$it") }
            val file = File(dir, "batch.rki").apply { writeText(Json.encodeToString(VaultIntakeManifest(items))) }
            val imported = mutableListOf<VaultIntakeItem>()
            try {
                consumeVaultIntake(items, file) {
                    if (it == items[1]) throw IOException("cleanup failed")
                    imported.add(it)
                }
                fail("expected failure")
            } catch (_: IOException) { }
            val pending = Json.decodeFromString<VaultIntakeManifest>(file.readText()).items
            assertEquals(items.drop(1), pending)
            consumeVaultIntake(pending, file) { imported.add(it) }
            assertEquals(items, imported)
            assertFalse(file.exists())
            assertEquals(emptyList<File>(), dir.listFiles()!!.toList())
        } finally { dir.deleteRecursively() }
    }

    @Test fun cancelledAuthenticationRetainsEntireManifestAndPlaintext() = runTest {
        val dir = kotlin.io.path.createTempDirectory("intake_cancel").toFile()
        try {
            val source = File(dir, "plain.mp4").apply { writeText("plaintext") }
            val items = listOf(VaultIntakeItem(source.toURI().toString(), listOf(source.absolutePath)))
            val file = File(dir, "batch.rki").apply { writeText(Json.encodeToString(VaultIntakeManifest(items))) }
            try {
                consumeVaultIntake(items, file) { throw CancellationException("auth cancelled") }
                fail("expected cancellation")
            } catch (_: CancellationException) { }
            assertEquals(items, Json.decodeFromString<VaultIntakeManifest>(file.readText()).items)
            assertEquals("plaintext", source.readText())
        } finally { dir.deleteRecursively() }
    }

    @Test fun successfulIntakeWithoutManifestProcessesEachEntry() = runTest {
        val items = listOf(VaultIntakeItem("content://a"), VaultIntakeItem("content://b"))
        val processed = mutableListOf<VaultIntakeItem>()
        consumeVaultIntake(items, null) { processed.add(it) }
        assertEquals(items, processed)
    }

    @Test fun carouselFailureOrCancellationDeletesOnlyItsStagedSlides() = runTest {
        val dir = kotlin.io.path.createTempDirectory("carousel").toFile()
        try {
            val previous = File(dir, "previous.jpg").apply { writeText("previous post") }
            for (cancelled in listOf(false, true)) {
                val staged = File(dir, "slide.jpg")
                try {
                    stagePostSlides(listOf(1, 2)) {
                        if (it == 2) {
                            if (cancelled) throw CancellationException("cancelled") else throw IOException("download failed")
                        }
                        staged.apply { writeText("slide") }
                    }
                    fail("expected download failure")
                } catch (t: Exception) { assertTrue(t is IOException || t is CancellationException) }
                assertFalse(staged.exists())
                assertTrue(previous.exists())
            }
            val completed = stagePostSlides(listOf(1, 2)) { File(dir, "$it.jpg").apply { writeText("slide$it") } }
            assertEquals(2, completed.size)
            assertTrue(completed.all { it.isFile })
        } finally { dir.deleteRecursively() }
    }

    @Test fun cancellationAfterSuccessfulItemRetainsOnlyTheRest() = runTest {
        val dir = kotlin.io.path.createTempDirectory("intake_partial_cancel").toFile()
        try {
            val items = listOf(VaultIntakeItem("file:///done"), VaultIntakeItem("file:///pending"))
            val file = File(dir, "batch.rki").apply { writeText(Json.encodeToString(VaultIntakeManifest(items))) }
            try {
                consumeVaultIntake(items, file) { if (it == items.last()) throw CancellationException("auth") }
                fail("expected cancellation")
            } catch (_: CancellationException) { }
            assertEquals(items.drop(1), Json.decodeFromString<VaultIntakeManifest>(file.readText()).items)
            assertEquals(listOf(file), dir.listFiles()!!.toList())
        } finally { dir.deleteRecursively() }
    }

    @Test fun emptyIntakeDeletesCompletedManifest() = runTest {
        val dir = kotlin.io.path.createTempDirectory("intake_empty").toFile()
        try {
            val file = File(dir, "batch.rki").apply { writeText(Json.encodeToString(VaultIntakeManifest(emptyList()))) }
            consumeVaultIntake(emptyList(), file) { fail("empty batch must not import") }
            assertFalse(file.exists())
        } finally { dir.deleteRecursively() }
    }
}
