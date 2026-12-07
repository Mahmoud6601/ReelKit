package com.reelkit.app

import android.content.pm.ServiceInfo
import android.net.Uri
import android.webkit.WebView
import android.widget.FrameLayout
import com.reelkit.app.links.detachAndDestroyDeadWebView
import com.reelkit.app.media.requiresLegacyStatusReadPermission
import com.reelkit.app.service.tryPromoteServiceToForeground
import com.reelkit.app.whatsapp.status.StatusListing
import com.reelkit.app.whatsapp.status.listLegacyStatusDirectories
import java.io.File
import java.nio.file.Files
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.w3c.dom.Document
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
class Pass6HardeningTest {
    @Test
    fun deadWebViewIsDetachedAndCleanupCanBeRepeated() {
        val context = RuntimeEnvironment.getApplication()
        val container = FrameLayout(context)
        val webView = WebView(context)
        container.addView(webView)
        assertSame(container, webView.parent)

        detachAndDestroyDeadWebView(webView)

        assertEquals(0, container.childCount)
        assertNull(webView.parent)
        detachAndDestroyDeadWebView(webView)
        detachAndDestroyDeadWebView(null)
        assertEquals(0, container.childCount)
        assertNull(webView.parent)
    }

    @Test
    fun foregroundPromotionUsesTheSupportedCallbackAndServiceType() {
        for (sdk in listOf(26, 28, 29, 34, 35, 37)) {
            var legacyCalls = 0
            val typedCalls = mutableListOf<Int>()
            val promoted = tryPromoteServiceToForeground(
                sdkInt = sdk,
                startWithType = { typedCalls += it },
                startLegacy = { legacyCalls++ },
            )

            assertTrue("SDK $sdk", promoted)
            assertEquals("SDK $sdk", if (sdk < 29) 1 else 0, legacyCalls)
            val expectedTypes = when {
                sdk >= 35 -> listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
                sdk >= 29 -> listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else -> emptyList()
            }
            assertEquals("SDK $sdk", expectedTypes, typedCalls)
        }
    }

    @Test
    fun foregroundPromotionResolvesTypesOnlyForTypedCalls() {
        for (sdk in listOf(26, 28, 29, 34, 35, 37)) {
            val resolvedSdks = mutableListOf<Int>()
            val typedCalls = mutableListOf<Int>()
            assertTrue(
                tryPromoteServiceToForeground(
                    sdkInt = sdk,
                    typeResolver = { resolvedSdks += it; 123 },
                    startWithType = { typedCalls += it },
                    startLegacy = {},
                ),
            )
            assertEquals(if (sdk >= 29) listOf(sdk) else emptyList(), resolvedSdks)
            assertEquals(if (sdk >= 29) listOf(123) else emptyList(), typedCalls)
        }
    }

    @Test
    fun foregroundPromotionCatchesSecurityAndStateRejectionsWithoutRetrying() {
        for (sdk in listOf(26, 28, 29, 34, 35, 37)) {
            for (failure in listOf(SecurityException("permission denied"), IllegalStateException("FGS rejected"))) {
                var calls = 0
                assertFalse(
                    "SDK $sdk: ${failure.javaClass.simpleName}",
                    tryPromoteServiceToForeground(
                        sdkInt = sdk,
                        startWithType = { calls++; throw failure },
                        startLegacy = { calls++; throw failure },
                    ),
                )
                assertEquals(1, calls)
            }
        }
    }

    @Test
    fun foregroundPromotionCatchesTypeResolutionFailure() {
        var typedCalls = 0
        var legacyCalls = 0
        assertFalse(
            tryPromoteServiceToForeground(
                sdkInt = 37,
                typeResolver = { throw IllegalStateException("type unavailable") },
                startWithType = { typedCalls++ },
                startLegacy = { legacyCalls++ },
            ),
        )
        assertEquals(0, typedCalls)
        assertEquals(0, legacyCalls)
    }

    @Test
    fun legacyStatusPermissionMatchesEverySourceTreeAndPermissionPermutation() {
        for (sdk in 25..38) {
            for (isCustom in listOf(false, true)) {
                for (hasTree in listOf(false, true)) {
                    for (hasPermission in listOf(false, true)) {
                        assertEquals(
                            "SDK $sdk, custom=$isCustom, tree=$hasTree, permission=$hasPermission",
                            sdk in 26..28 && !isCustom && !hasTree && !hasPermission,
                            requiresLegacyStatusReadPermission(sdk, isCustom, hasTree, hasPermission),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun missingStatusDirectoryRequiresPermission() = withTemporaryStatusDirectory { root ->
        assertSame(StatusListing.PermissionRequired, listLegacyStatusDirectories(listOf(File(root, "missing"))))
        assertSame(StatusListing.PermissionRequired, listLegacyStatusDirectories(emptyList()))
        val regularFile = File(root, "not-a-directory").apply { writeText("") }
        assertSame(StatusListing.PermissionRequired, listLegacyStatusDirectories(listOf(regularFile)))
    }

    @Test
    fun readableEmptyStatusDirectoryIsEmpty() = withTemporaryStatusDirectory { root ->
        assertSame(StatusListing.Empty, listLegacyStatusDirectories(listOf(root)))
        assertSame(StatusListing.Empty, listLegacyStatusDirectories(listOf(File(root, "missing"), root)))
    }

    @Test
    fun readableStatusDirectoryWithOnlyNoMediaIsEmpty() = withTemporaryStatusDirectory { root ->
        File(root, ".nomedia").writeText("")
        File(root, ".NOMEDIA").writeText("")
        assertSame(StatusListing.Empty, listLegacyStatusDirectories(listOf(root)))
    }

    @Test
    fun statusDirectoryClassifiesMediaAndExcludesMarkersUnknownFilesAndFolders() = withTemporaryStatusDirectory { root ->
        val image = File(root, "photo.JPG").apply { writeText("") }
        val video = File(root, "clip.MP4").apply { writeText("") }
        File(root, ".nomedia").writeText("")
        File(root, "notes.txt").writeText("")
        assertTrue(File(root, "folder.png").mkdir())

        val listing = listLegacyStatusDirectories(listOf(root))

        assertTrue(listing is StatusListing.Ready)
        listing as StatusListing.Ready
        assertEquals(listOf(Uri.fromFile(image)), listing.images)
        assertEquals(listOf(Uri.fromFile(video)), listing.videos)
    }

    @Test
    fun emptyCandidateDoesNotHideMediaInLaterDirectory() = withTemporaryStatusDirectory { root ->
        val empty = File(root, "empty").apply { assertTrue(mkdir()) }
        val populated = File(root, "populated").apply { assertTrue(mkdir()) }
        val image = File(populated, "status.webp").apply { writeText("") }
        assertEquals(
            StatusListing.Ready(listOf(Uri.fromFile(image)), emptyList()),
            listLegacyStatusDirectories(listOf(File(root, "missing"), empty, populated)),
        )
        assertSame(StatusListing.Empty, listLegacyStatusDirectories(listOf(empty, File(root, "missing"))))
    }

    @Test
    fun englishAndArabicResourceKeysMatchAndIncludeWebViewRecoveryText() {
        val english = parseStrings("values")
        val arabic = parseStrings("values-ar")
        for (tag in listOf("string", "plurals")) {
            val englishElements = elements(english, tag)
            val arabicElements = elements(arabic, tag)
            val englishNames = englishElements.map { it.getAttribute("name") }
            val arabicNames = arabicElements.map { it.getAttribute("name") }
            assertEquals("Duplicate English $tag keys", englishNames.size, englishNames.toSet().size)
            assertEquals("Duplicate Arabic $tag keys", arabicNames.size, arabicNames.toSet().size)
            assertEquals("$tag key parity", englishNames.toSet(), arabicNames.toSet())
        }
        for (document in listOf(english, arabic)) {
            val message = elements(document, "string").single { it.getAttribute("name") == "webview_unavailable" }
            assertTrue(message.textContent.isNotBlank())
        }
    }

    private fun parseStrings(qualifier: String): Document {
        val candidates = listOf(
            File("app/src/main/res/$qualifier/strings.xml"),
            File("src/main/res/$qualifier/strings.xml"),
        )
        val file = candidates.firstOrNull { it.isFile }
        checkNotNull(file) { "Cannot find strings.xml in $candidates" }
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
    }

    private fun elements(document: Document, tag: String): List<Element> {
        val nodes = document.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun withTemporaryStatusDirectory(block: (File) -> Unit) {
        val directory = Files.createTempDirectory("reelkit-pass6-status-").toFile()
        try {
            block(directory)
        } finally {
            check(directory.deleteRecursively()) { "Could not remove test directory $directory" }
        }
    }
}
