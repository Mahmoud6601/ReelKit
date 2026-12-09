package com.reelkit.app

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.security.keystore.UserNotAuthenticatedException
import android.util.DisplayMetrics
import androidx.compose.ui.graphics.asImageBitmap
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.reelkit.app.tools.PitchPreservingSpeedAudioProcessor
import androidx.media3.effect.TimestampAdjustment
import androidx.media3.transformer.ExportException
import com.reelkit.app.di.AppContainer
import com.reelkit.app.links.ExtractedMediaKind
import com.reelkit.app.links.LinkPlatform
import com.reelkit.app.links.ProfileLinkTarget
import com.reelkit.app.links.ProfileMediaExtractor
import com.reelkit.app.links.PublicLinkExtractor
import com.reelkit.app.service.MediaProcessingService
import com.reelkit.app.service.ProcessingJobManager
import com.reelkit.app.service.ProcessingJobState
import com.reelkit.app.tools.ConstantSpeedProvider
import com.reelkit.app.tools.QuickEditEngine
import com.reelkit.app.ui.components.formatUserFacingError
import com.reelkit.app.ui.navigation.SharedMediaKind
import com.reelkit.app.ui.navigation.stageSharedItem
import com.reelkit.app.ui.navigation.stagedCachePathsForDeletion
import com.reelkit.app.ui.screens.wipeVaultStorageAndCaches
import com.reelkit.app.vault.VaultCrypto
import com.reelkit.app.vault.VaultKeyInvalidatedException
import com.reelkit.app.vault.VaultThumbnailCache
import com.reelkit.app.vault.VaultThumbnails
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.KeyGenerator
import javax.crypto.AEADBadTagException
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowService
import org.robolectric.util.ReflectionHelpers
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class Pass9QaFixesTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test
    fun configuredSpeedSurvivesAudioResetAndKeepsVideoInSync() {
        for (speed in listOf(0.5f, 1.5f, 2.0f)) {
            val provider = ConstantSpeedProvider(speed)
            assertEquals(speed, provider.getSpeed(0), 0f)
            assertEquals(speed, provider.getSpeed(30_000_000), 0f)
            assertEquals(C.TIME_UNSET, provider.getNextSpeedChangeTimeUs(0))

            val (audio, video) = QuickEditEngine.synchronizedSpeedEffects(speed)
            val processor = audio.single() as PitchPreservingSpeedAudioProcessor
            val effect = video.single() as TimestampAdjustment
            val durationUs = 3_000_000L
            val expectedDurationUs = (durationUs / speed).toLong()
            repeat(2) {
                assertEquals(expectedDurationUs, processor.getDurationAfterProcessorApplied(durationUs))
                assertEquals(expectedDurationUs, effect.getDurationAfterEffectApplied(durationUs))
                assertEquals(speed, effect.speedProvider.getSpeed(durationUs), 0f)
                processor.configure(AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT))
                processor.flush()
                // Reusing a processor after reset must apply the configured speed to PCM again.
                val pcm = ByteBuffer.allocateDirect(8_192).order(ByteOrder.nativeOrder())
                processor.queueInput(pcm)
                assertEquals(speed, processor.currentConfiguredSpeed(), 0f)
                processor.reset()
                assertEquals(1.0f, processor.currentConfiguredPitch(), 0f)
            }
            assertEquals(expectedDurationUs, processor.getDurationAfterProcessorApplied(durationUs))
        }
    }

    @Test
    @Config(shadows = [ForegroundOrderShadow::class])
    fun failedJobBeforeStartCommandStillPromotesBeforeStopping() = terminalJobBeforeStartCommand(fails = true)

    @Test
    @Config(shadows = [ForegroundOrderShadow::class])
    fun completedJobBeforeStartCommandStillPromotesBeforeStopping() = terminalJobBeforeStartCommand(fails = false)

    private fun terminalJobBeforeStartCommand(fails: Boolean) = runTest {
        val context = RuntimeEnvironment.getApplication()
        val jobs = ProcessingJobManager(
            context = context,
            dispatcher = StandardTestDispatcher(testScheduler),
            startServiceAction = { _, _ -> },
            stopServiceAction = { _ -> },
        )
        jobs.start("Immediate result") {
            if (fails) throw IllegalStateException("Immediate failure")
            "Finished"
        }
        advanceUntilIdle()
        if (fails) assertTrue(jobs.state.value is ProcessingJobState.Failed)
        else assertTrue(jobs.state.value is ProcessingJobState.Completed)

        // Keep the offline Application config; inject only the service's production job source.
        // Application.onCreate is deliberately not invoked, so no cache sweep or DB IO runs.
        val app = ReelKitApplication()
        val container = AppContainer(context)
        ReflectionHelpers.setField(container, "processingJobs", jobs)
        ReflectionHelpers.setField(app, "container", container)
        val controller = Robolectric.buildService(MediaProcessingService::class.java)
        val service = controller.get()
        ReflectionHelpers.setField(service, "mApplication", app)
        try {
            controller.create()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val shadow = Shadows.shadowOf(service) as ForegroundOrderShadow
            assertFalse(service.foregroundStarted)
            assertNull(shadow.lastForegroundNotification)
            assertFalse("Terminal state must wait for ACTION_START", shadow.isStoppedBySelf)
            assertTrue(shadow.events.isEmpty())

            service.onStartCommand(Intent(context, MediaProcessingService::class.java)
                .setAction(MediaProcessingService.ACTION_START), 0, 91)

            // stopForeground(REMOVE) clears Robolectric's lastForegroundNotification field.
            // Record successful promotions independently so cleanup does not erase the evidence.
            assertEquals(1, shadow.promotedNotifications.size)
            assertTrue(shadow.isStoppedBySelf)
            assertTrue(shadow.isForegroundStopped)
            assertEquals(91, shadow.stopSelfId)
            assertFalse(service.foregroundStarted)
            assertEquals(listOf("foreground", "stopSelf:91"), shadow.events)
        } finally {
            controller.destroy()
            container.database.close()
        }
    }

    @Test
    fun technicalErrorsAreFriendlyAndIntentionalDomainMessagesPassThrough() {
        val friendly = "Could not process this media. Please try another file."
        val silent = "This video has no audio. Choose a video with sound."
        val noSpace = "There is not enough free space to process this media."
        val context = contextWithStrings(mapOf(
            R.string.processing_failed_friendly to friendly,
            R.string.silent_video to silent,
            R.string.media_no_space to noSpace,
        ))
        for (raw in listOf(
            "ExportException: errorCode=3001", "Muxer failed: invalid track", "HTTP 400",
            "java.lang.IllegalStateException", "androidx.media3.transformer.Transformer",
            "at com.reelkit.app.tools.Engine.export(Engine.kt:42)",
        )) assertEquals(raw, friendly, formatUserFacingError(context, raw))
        val export = ExportException.createForUnexpected(IllegalStateException("Codec failed"))
        assertEquals(friendly, formatUserFacingError(context, export.message, export))
        val http = IllegalStateException("HTTP 400")
        assertEquals(friendly, formatUserFacingError(context, http.message, http))
        assertEquals(silent, formatUserFacingError(context, silent, export))
        assertEquals(noSpace, formatUserFacingError(context, noSpace))
    }

    @Test
    fun facebookNumericProfilesAreDistinctFromPostsAndShareReels() {
        val id = "100080376596424"
        val expected = ProfileLinkTarget(LinkPlatform.FACEBOOK, id, "https://www.facebook.com/profile.php?id=$id")
        assertEquals(expected, ProfileMediaExtractor.detectProfileTarget("https://www.facebook.com/profile.php?id=$id", LinkPlatform.FACEBOOK))
        assertEquals(expected, ProfileMediaExtractor.detectProfileTarget("https://www.facebook.com/people/Meta/$id/", LinkPlatform.FACEBOOK))
        for (path in listOf("share/r/abc", "share/v/abc", "share/p/abc", "reel/123", "watch/123", "story.php?id=123", "login")) {
            assertNull(path, ProfileMediaExtractor.detectProfileTarget("https://www.facebook.com/$path", LinkPlatform.FACEBOOK))
        }
        assertNull(ProfileMediaExtractor.detectProfileTarget("https://www.facebook.com/profile.php?id=notnumeric", LinkPlatform.FACEBOOK))
    }

    @Test
    fun tiktokConnectStateExtractsPublicPostsAndProfileMetadata() {
        val json = """
            {"source":{"data":{"profile":{"videoList":[
              {"id":"741234567890","authorUniqueId":"creator","coverUrl":"https://cdn.test/cover.jpg",
               "playAddr":"https://cdn.test/play.mp4","width":1080,"height":1920},
              {"id":"741234567891","originCoverUrl":"https://cdn.test/second.jpg","width":720,"height":1280}
            ],"userInfo":{"avatarLarger":"https://cdn.test/avatar.jpg","avatarUrl":"https://cdn.test/small.jpg","nickname":"Creator Name"}}}}}
        """.trimIndent()
        val html = """<html><script type="application/json" id="__FRONTITY_CONNECT_STATE__">$json</script></html>"""
        val (posts, profile) = ProfileMediaExtractor.parseTikTokEmbedConnectState(html, "fallback")
        assertEquals(2, posts.size)
        val first = posts.first()
        assertEquals("741234567890", first.id)
        assertEquals("https://www.tiktok.com/@creator/video/741234567890", first.postUrl)
        assertEquals("https://cdn.test/cover.jpg", first.thumbnailUrl)
        assertEquals("https://cdn.test/play.mp4", first.mediaUrl)
        assertEquals(ExtractedMediaKind.VIDEO, first.mediaKind)
        assertEquals(PublicLinkExtractor.qualityLabelFor(1080, 1920), first.qualityLabel)
        assertTrue(first.needsPostExtraction)
        assertEquals("https://www.tiktok.com/", first.referer)
        assertEquals(PublicLinkExtractor.DESKTOP_UA, first.userAgent)
        assertEquals("https://www.tiktok.com/@fallback/video/741234567891", posts[1].postUrl)
        assertEquals("https://cdn.test/second.jpg", posts[1].mediaUrl)
        assertEquals("https://cdn.test/avatar.jpg" to "Creator Name", profile)
        assertEquals(posts to profile, ProfileMediaExtractor.parseTikTokEmbedConnectState(json, "fallback"))
    }

    @Test
    fun instagramPrivateProfilesKeepHighestResolutionAvatarInJsonAndHtml() {
        val json = """{"data":{"user":{"id":"42","username":"alice","full_name":"Alice","is_private":true,
            "profile_pic_url":"https://cdn.test/s150x150/avatar.jpg","profile_pic_url_hd":"https://cdn.test/s320x320/avatar.jpg",
            "hd_profile_pic_url_info":{"url":"https://cdn.test/original.jpg"}}}}"""
        val (userId, profile) = ProfileMediaExtractor.parseInstagramAuthProfileJson(json, "alice", null)
        assertEquals("42", userId)
        assertNotNull(profile)
        assertTrue(profile!!.isPrivate)
        assertEquals("https://cdn.test/original.jpg", profile.avatarUrl)
        assertTrue(profile.posts.isEmpty())
        assertFalse(profile.isLoggedIn)

        val html = """<html><script>{"full_name":"Alice","is_private":true,
            "profile_pic_url_hd":"https://cdn.test/s320x320/avatar.jpg",
            "hd_profile_pic_url_info":{"url":"https://cdn.test/original.jpg"}}</script></html>"""
        val embedded = ProfileMediaExtractor.parseInstagramPublicEmbedProfile(html, "alice")
        assertNotNull(embedded)
        assertTrue(embedded!!.isPrivate)
        assertEquals("https://cdn.test/original.jpg", embedded.avatarUrl)
        assertTrue(embedded.posts.isEmpty())
    }

    @Test
    fun instagramAnonymousApiRequestsOmitEmptyCookiesAndCsrf() {
        val url = "https://www.instagram.com/api/v1/users/web_profile_info/?username=alice"
        for (cookies in listOf(null, "", " ", "csrftoken=; sessionid=abc")) {
            val request = ProfileMediaExtractor.igApiRequest(url, cookies, "https://www.instagram.com/alice/")
            if (cookies.isNullOrBlank()) assertNull(request.header("Cookie"))
            assertNull(request.header("X-CSRFToken"))
            assertEquals("129477", request.header("X-ASBD-ID"))
            assertEquals("0", request.header("X-IG-WWW-Claim"))
            assertEquals("empty", request.header("Sec-Fetch-Dest"))
            assertEquals("cors", request.header("Sec-Fetch-Mode"))
            assertEquals("same-origin", request.header("Sec-Fetch-Site"))
        }
        val authenticated = ProfileMediaExtractor.igApiRequest(url, "csrftoken=token; sessionid=abc", "https://www.instagram.com/")
        assertEquals("token", authenticated.header("X-CSRFToken"))
        assertEquals("csrftoken=token; sessionid=abc", authenticated.header("Cookie"))
    }

    @Test
    fun encryptedThumbnailsRoundTripInRamWithoutPlaintextFiles() {
        val filesDir = temporaryFolder.newFolder("files")
        val encryptedVaultFile = File(filesDir, "vault/photo.rkv")
        val thumbnail = VaultThumbnails.thumbFileFor(filesDir, encryptedVaultFile)
        val jpegBytes = byteArrayOf(0xff.toByte(), 0xd8.toByte()) + ByteArray(512) { (it % 251).toByte() } + byteArrayOf(0xff.toByte(), 0xd9.toByte())
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        VaultThumbnails.encryptThumbnailBytes(jpegBytes, thumbnail, key)

        assertEquals(File(filesDir, "vault_thumbs/photo.rkv.thumb.rkv"), thumbnail)
        assertTrue(File(thumbnail.parentFile, ".nomedia").isFile)
        assertFalse(thumbnail.readBytes().contentEquals(jpegBytes))
        assertArrayEquals(jpegBytes, VaultThumbnails.decryptThumbnailBytes(thumbnail, key))
        assertEquals(setOf("vault_thumbs/.nomedia", "vault_thumbs/photo.rkv.thumb.rkv"),
            filesDir.walkTopDown().filter(File::isFile).map { it.relativeTo(filesDir).invariantSeparatorsPath }.toSet())
        assertFalse("Thumbnail storage must never create files in vault/", File(filesDir, "vault").exists())
    }

    @Test
    fun thumbnailDecryptRejectsOversizedPayloadEvenWhenEncryptedByVaultCryptoDirectly() {
        val filesDir = temporaryFolder.newFolder("oversized_files")
        val thumbnail = VaultThumbnails.thumbFileFor(filesDir, File(filesDir, "vault/oversized.rkv"))
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        // Bypass the thumbnail writer to model an untrusted encrypted file just above the RAM cap.
        ByteArrayInputStream(ByteArray(2 * 1024 * 1024 + 1)).use { VaultCrypto.encrypt(it, thumbnail, key) }

        val error = assertThrows(IllegalArgumentException::class.java) {
            VaultThumbnails.decryptThumbnailBytes(thumbnail, key)
        }

        assertEquals("Thumbnail is too large", error.message)
        assertEquals(setOf("vault_thumbs/.nomedia", "vault_thumbs/oversized.rkv.thumb.rkv"),
            filesDir.walkTopDown().filter(File::isFile).map { it.relativeTo(filesDir).invariantSeparatorsPath }.toSet())
    }

    @Test
    fun thumbnailDecryptAuthenticatesCiphertextAndRejectsWrongKey() {
        val filesDir = temporaryFolder.newFolder("authenticated_files")
        val thumbnail = VaultThumbnails.thumbFileFor(filesDir, File(filesDir, "vault/authenticated.rkv"))
        fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val key = newKey()
        val bytes = ByteArray(128) { it.toByte() }
        VaultThumbnails.encryptThumbnailBytes(bytes, thumbnail, key)
        assertThrows(AEADBadTagException::class.java) {
            VaultThumbnails.decryptThumbnailBytes(thumbnail, newKey())
        }
        assertArrayEquals(bytes, VaultThumbnails.decryptThumbnailBytes(thumbnail, key))
        val tampered = thumbnail.readBytes().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        thumbnail.writeBytes(tampered)

        assertThrows(AEADBadTagException::class.java) { VaultThumbnails.decryptThumbnailBytes(thumbnail, key) }

        assertEquals(setOf("vault_thumbs/.nomedia", "vault_thumbs/authenticated.rkv.thumb.rkv"),
            filesDir.walkTopDown().filter(File::isFile).map { it.relativeTo(filesDir).invariantSeparatorsPath }.toSet())
    }

    @Test
    fun sharedGalleryItemRetainsOriginalDeleteUriAfterStagingCopy() = runTest {
        val base = RuntimeEnvironment.getApplication()
        val intakeCache = temporaryFolder.newFolder("intake_cache")
        val context = object : ContextWrapper(base) {
            override fun getCacheDir(): File = intakeCache
        }
        val original = Uri.parse("content://media/external/images/media/321")
        val bytes = byteArrayOf(1, 3, 5, 7, 9)
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(original) { ByteArrayInputStream(bytes) }

        val result = stageSharedItem(context, original, 0, "image/jpeg")

        assertNull(result.failure)
        assertNotNull(result.item)
        val item = requireNotNull(result.item)
        assertEquals(SharedMediaKind.IMAGE, item.kind)
        assertEquals(original.toString(), item.sourceMediaStoreDeleteUri)
        val intakeDirectory = File(intakeCache, "shared_intake")
        val staged = intakeDirectory.listFiles().orEmpty().single()
        // Android Uri.path assumes POSIX paths; compare the same API's URI on Windows hosts.
        assertEquals(Uri.fromFile(staged).toString(), item.uriString)
        assertEquals(intakeDirectory, staged.parentFile)
        assertArrayEquals(bytes, staged.readBytes())
        assertFalse(item.uriString == item.sourceMediaStoreDeleteUri)
    }

    @Test
    fun orphanThumbnailSweepRespectsTrackedNamesAndGracePeriod() {
        val thumbs = temporaryFolder.newFolder("vault_thumbs")
        val now = 1_700_000_000_000L
        val grace = 10 * 60_000L
        fun thumbnail(name: String, age: Long) = File(thumbs, name).apply {
            writeBytes(byteArrayOf(1, 2, 3))
            assertTrue(setLastModified(now - age))
        }
        val tracked = thumbnail("tracked.rkv.thumb.rkv", grace + 1)
        val oldOrphan = thumbnail("orphan.rkv.thumb.rkv", grace)
        val youngOrphan = thumbnail("recent.rkv.thumb.rkv", grace - 1)
        val marker = thumbnail(".nomedia", grace + 1)
        val unrelated = thumbnail("notes.txt", grace + 1)

        assertEquals(1, VaultThumbnails.sweepOrphanedThumbnails(thumbs, setOf("/different/root/vault/tracked.rkv"), grace, now))
        assertFalse(oldOrphan.exists())
        listOf(tracked, youngOrphan, marker, unrelated).forEach { assertTrue(it.name, it.exists()) }
        assertEquals(0, VaultThumbnails.sweepOrphanedThumbnails(thumbs, setOf("/different/root/vault/tracked.rkv"), grace, now))
    }

    @Test
    fun vaultResetCompletelyDeletesEncryptedThumbnailDirectory() {
        val filesDir = temporaryFolder.newFolder("reset_files")
        val cacheDir = temporaryFolder.newFolder("reset_cache")
        val thumbsDir = File(filesDir, "vault_thumbs")
        File(thumbsDir, "nested/photo.rkv.thumb.rkv").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1)) }
        File(thumbsDir, ".nomedia").writeText("")
        File(filesDir, "vault/item.rkv").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(2)) }
        val keep = File(cacheDir, "unrelated.txt").apply { writeText("keep") }

        wipeVaultStorageAndCaches(filesDir, cacheDir)

        assertFalse(thumbsDir.exists())
        assertFalse(File(filesDir, "vault").exists())
        assertEquals("keep", keep.readText())
        wipeVaultStorageAndCaches(filesDir, cacheDir)
        assertFalse(thumbsDir.exists())
    }

    @Test
    fun manifestConsolidatesShareFiltersAndBackupRulesExcludeThumbnails() {
        val namespace = "http://schemas.android.com/apk/res/android"
        val manifest = parseXml("AndroidManifest.xml")
        val activities = manifest.getElementsByTagName("activity")
        val main = (0 until activities.length).map { activities.item(it) as Element }
            .single { it.getAttributeNS(namespace, "name") == ".MainActivity" }
        assertEquals("singleTask", main.getAttributeNS(namespace, "launchMode"))
        val filters = main.getElementsByTagName("intent-filter")
        assertEquals(4, filters.length)
        val actionAndTypes = (0 until filters.length).map { index ->
            val filter = filters.item(index) as Element
            val action = (filter.getElementsByTagName("action").item(0) as Element).getAttributeNS(namespace, "name")
            val data = filter.getElementsByTagName("data")
            val types = (0 until data.length).map { (data.item(it) as Element).getAttributeNS(namespace, "mimeType") }.toSet()
            action to types
        }
        assertTrue("android.intent.action.SEND" to setOf("text/plain") in actionAndTypes)
        assertTrue("android.intent.action.SEND" to setOf("image/*", "video/*", "audio/*") in actionAndTypes)
        assertTrue("android.intent.action.SEND_MULTIPLE" to setOf("image/*", "video/*", "audio/*") in actionAndTypes)

        fun assertExcluded(parent: Element) {
            val excludes = parent.getElementsByTagName("exclude")
            assertEquals(1, (0 until excludes.length).map { excludes.item(it) as Element }.count {
                it.getAttribute("domain") == "file" && it.getAttribute("path") == "vault_thumbs"
            })
        }
        assertExcluded(parseXml("res/xml/backup_rules.xml").documentElement)
        val extraction = parseXml("res/xml/data_extraction_rules.xml")
        for (section in listOf("cloud-backup", "device-transfer")) {
            val nodes = extraction.getElementsByTagName(section)
            assertEquals(1, nodes.length)
            assertExcluded(nodes.item(0) as Element)
        }
    }

    @Test
    fun stagedCachePathsOnlyAllowSharedIntakeDeletesAndProtectExternalFiles() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val externalFile = fileFromTemp("external.jpg")
        val stagedFile = File(File(cacheDir, "shared_intake").apply { mkdirs() }, "staged_0.jpg").apply {
            writeBytes(byteArrayOf(1, 2, 3))
        }
        assertEquals(emptyList<String>(), stagedCachePathsForDeletion(cacheDir, Uri.fromFile(externalFile)))
        assertEquals(emptyList<String>(), stagedCachePathsForDeletion(cacheDir, Uri.parse("content://media/external/images/media/9")))
        assertEquals(listOf(stagedFile.path), stagedCachePathsForDeletion(cacheDir, Uri.fromFile(stagedFile)))
    }

    private fun fileFromTemp(name: String): File = File(temporaryFolder.root, name).apply { writeBytes(byteArrayOf(1)) }

    @Test
    fun thumbnailCacheEvictsLeastRecentlyUsedEntriesAndDetectsAuthFailures() {
        val cache = VaultThumbnailCache(maxEntries = 2)
        fun bmp() = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).asImageBitmap()
        val b1 = bmp(); val b2 = bmp(); val b3 = bmp()
        cache.put(1L, b1)
        cache.put(2L, b2)
        assertNotNull(cache[1L]) // Refresh id=1 so id=2 becomes LRU.
        cache.put(3L, b3)
        assertEquals(2, cache.size())
        assertNotNull(cache.peek(1L))
        assertNull(cache.peek(2L))
        assertNotNull(cache.peek(3L))
        cache.clear()
        assertEquals(0, cache.size())

        assertTrue(VaultThumbnails.isVaultAuthFailure(RuntimeException(UserNotAuthenticatedException())))
        assertTrue(VaultThumbnails.isVaultAuthFailure(VaultKeyInvalidatedException()))
        assertFalse(VaultThumbnails.isVaultAuthFailure(IllegalStateException("other error")))
    }

    private fun parseXml(path: String) = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(listOf(File("src/main/$path"), File("app/src/main/$path")).first { it.isFile })

    private fun contextWithStrings(strings: Map<Int, String>): Context {
        val base = RuntimeEnvironment.getApplication()
        val resources = object : Resources(base.assets, DisplayMetrics(), Configuration()) {
            override fun getText(id: Int): CharSequence = strings[id] ?: throw NotFoundException("Missing test string")
        }
        return object : ContextWrapper(base) {
            override fun getResources(): Resources = resources
        }
    }

    @Implements(Service::class)
    class ForegroundOrderShadow : ShadowService() {
        val events = mutableListOf<String>()
        val promotedNotifications = mutableListOf<Notification>()

        @Implementation
        override fun startForeground(id: Int, notification: Notification) {
            events += "foreground"
            super.startForeground(id, notification)
            promotedNotifications += notification
        }

        @Implementation
        override fun stopSelf(id: Int) {
            events += "stopSelf:$id"
            super.stopSelf(id)
        }

        @Implementation
        override fun stopSelf() {
            events += "stopSelf"
            super.stopSelf()
        }
    }
}
