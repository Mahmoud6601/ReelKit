package com.reelkit.app

import android.app.Notification
import android.content.pm.ProviderInfo
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.reelkit.app.data.prefs.UserPreferences
import com.reelkit.app.data.prefs.UserPreferencesRepository
import com.reelkit.app.data.prefs.createPreferencesCorruptionHandler
import com.reelkit.app.data.prefs.hasVaultEncryptedFiles
import com.reelkit.app.provider.WhatsAppStickerContentProvider
import com.reelkit.app.whatsapp.status.StatusListing
import com.reelkit.app.whatsapp.status.StatusSource
import com.reelkit.app.whatsapp.status.WhatsAppStatusRepository
import java.io.FileNotFoundException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowContentProvider
import android.app.NotificationManager
import com.reelkit.app.links.CookieOriginTag
import com.reelkit.app.links.CookieRedirectGuardInterceptor
import com.reelkit.app.links.InMemoryCookieJar
import com.reelkit.app.links.SnifferCandidatePicker
import com.reelkit.app.links.hasRescuableSnifferCandidate
import com.reelkit.app.links.shouldForwardCookieOnRedirect
import com.reelkit.app.service.MediaProcessingService
import com.reelkit.app.service.handleTimeoutWith
import com.reelkit.app.ui.screens.wipeVaultStorageAndCaches
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
class Pass7HardeningTest {
    @Test
    fun redirectCookiesUseRegistrableDomainsAndNarrowMetaAllowlist() {
        assertTrue(shouldForwardCookieOnRedirect(" Example.COM. ", "example.com"))
        assertTrue(shouldForwardCookieOnRedirect("video.example.com", "cdn.example.com"))
        assertTrue(shouldForwardCookieOnRedirect("news.bbc.co.uk", "media.bbc.co.uk"))
        assertFalse(shouldForwardCookieOnRedirect("a.co.uk", "b.co.uk"))
        assertFalse(shouldForwardCookieOnRedirect("bbc.co.uk", "evil.co.uk"))
        assertTrue(shouldForwardCookieOnRedirect("www.instagram.com", "video.cdninstagram.com"))
        assertTrue(shouldForwardCookieOnRedirect("www.instagram.com", "video.fbcdn.net"))
        assertTrue(shouldForwardCookieOnRedirect("video.cdninstagram.com", "video.fbcdn.net"))
        assertFalse(shouldForwardCookieOnRedirect("www.instagram.com", "unrelated-cdn.com"))
        assertFalse(shouldForwardCookieOnRedirect("video.fbcdn.net", "www.instagram.com"))
        assertFalse(shouldForwardCookieOnRedirect(null, "example.com"))
        assertFalse(shouldForwardCookieOnRedirect("example.com", " "))
    }

    @Test
    fun redirectGuardStripsUntrustedAndDowngradedCookiesOnEachHop() {
        fun forwardedCookie(url: String, origin: CookieOriginTag): String? {
            val request = Request.Builder().url(url)
                .header("Cookie", "session=secret")
                .tag(CookieOriginTag::class.java, origin)
                .build()
            val chain = RecordingChain(request)
            CookieRedirectGuardInterceptor.intercept(chain).close()
            assertEquals(1, chain.proceedCount)
            return chain.proceededRequest?.header("Cookie")
        }

        assertNull(forwardedCookie("https://unrelated.example.org/movie.mp4", CookieOriginTag("example.com")))
        assertNull(forwardedCookie("http://video.example.com/movie.mp4", CookieOriginTag("example.com")))
        assertEquals("session=secret", forwardedCookie("https://video.example.com/movie.mp4", CookieOriginTag("www.example.com")))
        assertEquals("session=secret", forwardedCookie("https://video.fbcdn.net/movie.mp4", CookieOriginTag("www.instagram.com")))
        assertEquals("session=secret", forwardedCookie("http://example.com/movie.mp4", CookieOriginTag("example.com", false)))
    }

    @Test
    fun cookieJarNeverFallsBackToUnrelatedPageCookies() {
        val jar = InMemoryCookieJar()
        val page = "https://www.instagram.com/".toHttpUrl()
        jar.saveFromResponse(page, listOf(Cookie.Builder().name("sessionid").value("secret").domain("instagram.com").secure().build()))
        jar.saveFromResponse("https://news.bbc.co.uk/".toHttpUrl(), listOf(Cookie.Builder().name("news").value("private").domain("bbc.co.uk").build()))

        assertNull(jar.cookieHeaderFor("https://unrelated-cdn.com/movie.mp4", page.toString()))
        assertNull(jar.cookieHeaderFor("https://evil.co.uk/movie.mp4", "https://news.bbc.co.uk/"))
        assertNull(jar.cookieHeaderFor("http://video.cdninstagram.com/movie.mp4", page.toString()))
        assertNull(jar.cookieHeaderFor("http://www.instagram.com/", page.toString()))
        assertNull(jar.cookieHeaderFor("https://video.fbcdn.net/movie.mp4", "https://unrelated.example.org/"))
        assertEquals("sessionid=secret", jar.cookieHeaderFor("https://video.cdninstagram.com/movie.mp4", page.toString()))
        assertEquals("sessionid=secret", jar.cookieHeaderFor("https://video.fbcdn.net/movie.mp4", page.toString()))
        assertEquals("news=private", jar.cookieHeaderFor("https://media.bbc.co.uk/movie.mp4", "https://news.bbc.co.uk/"))
        assertNull(jar.cookieHeaderFor("invalid url", page.toString()))
    }

    @Test
    fun metaBridgeRequiresInstagramCookieResponseProvenance() {
        val jar = InMemoryCookieJar()
        jar.saveFromResponse("https://unrelated.example.org/".toHttpUrl(), listOf(
            Cookie.Builder().name("forged").value("secret").domain("instagram.com").secure().build(),
            Cookie.Builder().name("unrelated").value("private").domain("example.org").build(),
        ))
        assertNull(jar.cookieHeaderFor("https://video.fbcdn.net/movie.mp4", "https://www.instagram.com/"))
    }

    @Test
    fun progressUpdatesPromoteForegroundOnceAndNotifyThereafter() {
        val controller = Robolectric.buildService(MediaProcessingService::class.java).create()
        val service = controller.get()
        val serviceShadow = Shadows.shadowOf(service)
        val notifications = Shadows.shadowOf(service.getSystemService(NotificationManager::class.java))
        try {
            service.show(0.1f, "Starting")
            val firstForegroundNotification = serviceShadow.lastForegroundNotification
            assertNotNull(firstForegroundNotification)
            assertTrue(service.foregroundStarted)

            repeat(5) { service.show((it + 2) / 10f, "Progress $it") }

            assertSame(firstForegroundNotification, serviceShadow.lastForegroundNotification)
            val latest = notifications.getNotification(serviceShadow.lastForegroundNotificationId)
            assertNotNull(latest)
            assertEquals("Progress 4", latest.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertEquals(60, latest.extras.getInt(Notification.EXTRA_PROGRESS))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun timeoutStopsServiceSynchronouslyBeforeSchedulingCancellation() {
        val events = mutableListOf<String>()
        handleTimeoutWith(
            startId = 73,
            stopNow = { id -> events += "stop:$id" },
            cancelAsync = {
                assertEquals(listOf("stop:73"), events)
                events += "cancel scheduled"
            },
        )
        assertEquals(listOf("stop:73", "cancel scheduled"), events)

        val controller = Robolectric.buildService(MediaProcessingService::class.java).create()
        val service = controller.get()
        try {
            service.show(0.1f, "Starting")
            service.handleTimeout(73)
            val serviceShadow = Shadows.shadowOf(service)
            assertTrue(serviceShadow.isStoppedBySelf)
            assertTrue(serviceShadow.isForegroundStopped)
            assertEquals(73, serviceShadow.stopSelfId)
            assertFalse(service.foregroundStarted)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun snifferRescueRequiresCandidateThatSurvivesAdFiltering() {
        assertFalse(hasRescuableSnifferCandidate(emptyList()))
        assertFalse(hasRescuableSnifferCandidate(listOf(
            SnifferCandidatePicker.MediaCandidate("https://doubleclick.net/ads/video.mp4", "video/mp4"),
            SnifferCandidatePicker.MediaCandidate("https://analytics.example.org/pixel.gif", "image/gif"),
        )))
        assertTrue(hasRescuableSnifferCandidate(listOf(
            SnifferCandidatePicker.MediaCandidate("https://cdn.example.org/movie.mp4", "video/mp4"),
        )))
    }

    @Test
    fun vaultResetWipesEncryptedAndDecryptedArtifactsButPreservesOtherCaches() {
        val root = Files.createTempDirectory("reelkit-pass7-vault-").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val vault = File(filesDir, "vault").apply { mkdirs() }
            File(vault, "encrypted.rkv").writeText("encrypted")
            val directories = listOf("vault_play", "vault_intake", "vault_restore", "restore", "vault_source_123", "vault_lib_123")
            directories.forEach { name ->
                File(cacheDir, "$name/nested").apply { mkdirs() }
                    .let { File(it, "private.mp4").writeText("private") }
            }
            File(cacheDir, "vault_source_file.mp4").writeText("private")
            File(cacheDir, "vault_lib_file.mp4").writeText("private")
            val unrelated = File(cacheDir, "unrelated.txt").apply { writeText("keep me") }
            val unrelatedFiles = File(filesDir, "library.mp4").apply { writeText("keep media") }

            wipeVaultStorageAndCaches(filesDir, cacheDir)

            assertFalse(vault.exists())
            directories.forEach { assertFalse(it, File(cacheDir, it).exists()) }
            assertFalse(File(cacheDir, "vault_source_file.mp4").exists())
            assertFalse(File(cacheDir, "vault_lib_file.mp4").exists())
            assertEquals("keep me", unrelated.readText())
            assertEquals("keep media", unrelatedFiles.readText())
            wipeVaultStorageAndCaches(filesDir, cacheDir)
            assertTrue(unrelated.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    private class RecordingChain(private val original: Request) : Interceptor.Chain {
        var proceededRequest: Request? = null
        var proceedCount = 0

        override fun request(): Request = original
        override fun proceed(request: Request): Response {
            proceededRequest = request
            proceedCount++
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("".toResponseBody()).build()
        }
        override fun connection(): Connection? = null
        override fun call(): Call = error("No network call is needed")
        override fun connectTimeoutMillis(): Int = 1_000
        override fun readTimeoutMillis(): Int = 1_000
        override fun writeTimeoutMillis(): Int = 1_000
        override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
    }
    @Test
    fun stickerProviderRejectsMissingContextMissingCallerAndUnauthorizedCaller() {
        val metadata = Uri.parse("content://com.reelkit.test.stickers/metadata")
        val asset = Uri.parse("content://com.reelkit.test.stickers/stickers_asset/pack/tray.webp")
        val detached = WhatsAppStickerContentProvider()
        assertThrows(SecurityException::class.java) { detached.query(metadata, null, null, null, null) }
        assertThrows(SecurityException::class.java) { detached.openFile(asset, "r") }

        val provider = WhatsAppStickerContentProvider().apply {
            attachInfo(RuntimeEnvironment.getApplication(), ProviderInfo().apply { authority = "com.reelkit.test.stickers" })
        }
        val shadow = Shadow.extract<ShadowContentProvider>(provider)
        shadow.setCallingPackage(null)
        assertThrows(SecurityException::class.java) { provider.query(metadata, null, null, null, null) }
        assertThrows(SecurityException::class.java) { provider.openFile(asset, "r") }
        shadow.setCallingPackage("com.untrusted.caller")
        assertThrows(SecurityException::class.java) { provider.query(metadata, null, null, null, null) }
        assertThrows(SecurityException::class.java) { provider.openFile(asset, "r") }
    }

    @Test
    fun authorizedStickerProviderReturnsEmptyCursorAndFileNotFoundWithoutInitializedContainer() {
        val root = Files.createTempDirectory("reelkit-pass7-provider-").toFile()
        try {
            val context = object : android.content.ContextWrapper(RuntimeEnvironment.getApplication()) {
                override fun getFilesDir(): File = root
            }
            File(root, "stickers/pack").mkdirs()
            val provider = WhatsAppStickerContentProvider().apply {
                attachInfo(context, ProviderInfo().apply { authority = "com.reelkit.test.stickers" })
            }
            Shadow.extract<ShadowContentProvider>(provider).setCallingPackage("com.whatsapp")
            for ((path, columns) in listOf(
                "metadata" to WhatsAppStickerContentProvider.METADATA_COLUMNS,
                "stickers/pack" to WhatsAppStickerContentProvider.STICKER_COLUMNS,
            )) {
                provider.query(Uri.parse("content://com.reelkit.test.stickers/$path"), null, null, null, null).use { cursor ->
                    assertTrue(cursor is android.database.MatrixCursor)
                    assertEquals(0, cursor.count)
                    assertEquals(columns.toList(), cursor.columnNames.toList())
                }
            }
            val asset = Uri.parse("content://com.reelkit.test.stickers/stickers_asset/pack/tray.webp")
            assertThrows(FileNotFoundException::class.java) { provider.openFile(asset, "r") }
            assertThrows(FileNotFoundException::class.java) { provider.openFile(asset, "w") }
            assertThrows(FileNotFoundException::class.java) {
                provider.openFile(Uri.parse("content://com.reelkit.test.stickers/stickers_asset"), "r")
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun acceptingStatusTreeReleasesOnlyReplacedUnsharedPermissions() = runBlocking {
        for (source in StatusSource.entries) {
            withPass7Preferences { prefs ->
                val old = Uri.parse("content://status/tree/old")
                val replacement = Uri.parse("content://status/tree/new")
                val events = mutableListOf<String>()
                setPass7SavedTree(prefs, source, old.toString())
                val repository = WhatsAppStatusRepository(
                    context = RuntimeEnvironment.getApplication(),
                    prefs = prefs,
                    takePersistablePermission = { events += "take:$it" },
                    releasePersistablePermission = { events += "release:$it" },
                )
                repository.acceptTree(source, replacement)
                assertEquals(listOf("take:$replacement", "release:$old"), events)
                assertEquals(replacement.toString(), pass7SavedTree(prefs.preferences.first(), source))
            }
            withPass7Preferences { prefs ->
                val shared = Uri.parse("content://status/tree/shared")
                val replacement = Uri.parse("content://status/tree/new")
                val other = StatusSource.entries.first { it != source }
                val released = mutableListOf<Uri>()
                setPass7SavedTree(prefs, source, shared.toString())
                setPass7SavedTree(prefs, other, shared.toString())
                val repository = WhatsAppStatusRepository(
                    context = RuntimeEnvironment.getApplication(),
                    prefs = prefs,
                    takePersistablePermission = {},
                    releasePersistablePermission = { released += it },
                )
                repository.acceptTree(source, replacement)
                assertTrue(released.isEmpty())
                assertEquals(shared.toString(), pass7SavedTree(prefs.preferences.first(), other))
                assertEquals(replacement.toString(), pass7SavedTree(prefs.preferences.first(), source))
            }
        }
    }

    @Test
    fun statusListingFailureClearsOnlyFailedSourceAndReleasesOnlyUnsharedPermission() = runBlocking {
        for (source in StatusSource.entries) {
            for (isShared in listOf(false, true)) {
                withPass7Preferences { prefs ->
                    val saved = Uri.parse("content://status/tree/unavailable")
                    val other = StatusSource.entries.first { it != source }
                    setPass7SavedTree(prefs, source, saved.toString())
                    if (isShared) setPass7SavedTree(prefs, other, saved.toString())
                    val released = mutableListOf<Uri>()
                    val repository = WhatsAppStatusRepository(
                        context = RuntimeEnvironment.getApplication(),
                        prefs = prefs,
                        takePersistablePermission = {},
                        releasePersistablePermission = { released += it },
                        treeListingProvider = { throw IllegalStateException("Document provider unavailable") },
                    )
                    assertSame(StatusListing.PermissionRequired, repository.list(source))
                    assertNull(pass7SavedTree(prefs.preferences.first(), source))
                    assertEquals(if (isShared) emptyList<Uri>() else listOf(saved), released)
                    if (isShared) assertEquals(saved.toString(), pass7SavedTree(prefs.preferences.first(), other))
                }
            }
        }
    }

    @Test
    fun statusListingCancellationPreservesSavedUriAndPermission() = runBlocking {
        withPass7Preferences { prefs ->
            val saved = Uri.parse("content://status/tree/cancelled")
            prefs.setCustomStatusTree(saved.toString())
            val released = mutableListOf<Uri>()
            val failure = kotlinx.coroutines.CancellationException("Listing cancelled")
            val repository = WhatsAppStatusRepository(
                context = RuntimeEnvironment.getApplication(),
                prefs = prefs,
                takePersistablePermission = {},
                releasePersistablePermission = { released += it },
                treeListingProvider = { throw failure },
            )
            try {
                repository.list(StatusSource.CUSTOM)
                fail("Cancellation must propagate")
            } catch (e: kotlinx.coroutines.CancellationException) {
                assertSame(failure, e)
            }
            assertTrue(released.isEmpty())
            assertEquals(saved.toString(), prefs.preferences.first().customStatusTreeUri)
        }
    }

    @Test
    fun corruptedPreferencesFileRecoversToDefaultsAndRemainsWritable() = runBlocking {
        withPass7Preferences(corrupted = true) { prefs ->
            assertEquals(UserPreferences(), prefs.preferences.first())
            prefs.setDisclaimerAccepted(true)
            assertTrue(prefs.preferences.first().disclaimerAccepted)
        }
    }

    @Test
    fun corruptedPreferencesWithExistingVaultFilesPreservesVaultCorruptedLock() = runBlocking {
        val vaultRoot = Files.createTempDirectory("reelkit-pass7-vault-lock-").toFile()
        try {
            val vaultDir = File(vaultRoot, "vault").apply { mkdirs() }
            File(vaultDir, ".nomedia").writeText("")
            assertFalse(hasVaultEncryptedFiles(vaultRoot))
            File(vaultDir, "existing.rkv").writeText("encrypted-media")
            assertTrue(hasVaultEncryptedFiles(vaultRoot))

            withPass7Preferences(
                corrupted = true,
                hasOrphanedVaultData = { hasVaultEncryptedFiles(vaultRoot) },
            ) { prefs ->
                val recovered = prefs.preferences.first()
                assertNull(recovered.vaultPinHash)
                assertTrue(recovered.vaultCorrupted)
            }
        } finally {
            vaultRoot.deleteRecursively()
        }
    }

    private suspend fun withPass7Preferences(
        corrupted: Boolean = false,
        hasOrphanedVaultData: () -> Boolean = { false },
        block: suspend (UserPreferencesRepository) -> Unit,
    ) {
        val root = Files.createTempDirectory("reelkit-pass7-prefs-").toFile()
        val file = File(root, "settings.preferences_pb")
        if (corrupted) file.writeBytes(byteArrayOf(0x7f, 0x00, 0xff.toByte(), 0x42))
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val dataStore = PreferenceDataStoreFactory.create(
                corruptionHandler = createPreferencesCorruptionHandler(),
                scope = scope,
                produceFile = { file },
            )
            block(UserPreferencesRepository(dataStore, hasOrphanedVaultData))
        } finally {
            job.cancelAndJoin()
            root.deleteRecursively()
        }
    }

    private suspend fun setPass7SavedTree(prefs: UserPreferencesRepository, source: StatusSource, uri: String?) {
        when (source) {
            StatusSource.WHATSAPP -> prefs.setWhatsAppTree(uri)
            StatusSource.BUSINESS -> prefs.setWhatsAppBusinessTree(uri)
            StatusSource.CUSTOM -> prefs.setCustomStatusTree(uri)
        }
    }

    private fun pass7SavedTree(prefs: UserPreferences, source: StatusSource): String? = when (source) {
        StatusSource.WHATSAPP -> prefs.whatsappTreeUri
        StatusSource.BUSINESS -> prefs.whatsappBusinessTreeUri
        StatusSource.CUSTOM -> prefs.customStatusTreeUri
    }
}
