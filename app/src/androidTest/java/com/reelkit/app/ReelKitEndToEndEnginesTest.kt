package com.reelkit.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.reelkit.app.data.db.*
import com.reelkit.app.media.*
import com.reelkit.app.tools.*
import com.reelkit.app.vault.VaultCrypto
import com.reelkit.app.whatsapp.stickers.*
import com.reelkit.app.whatsapp.voice.*
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/** Run against a real API 26+ device, including API 35 x86_64 MuMu. No network or mocks. */
@RunWith(AndroidJUnit4::class)
class ReelKitEndToEndEnginesTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(240)
    private lateinit var outputs: File

    @Before fun prepareOutputs() { outputs = File(root, UUID.randomUUID().toString()).apply { mkdirs() } }
    @After fun cleanOutputs() { outputs.deleteRecursively() }
    private fun output(name: String) = File(outputs, name)
    private fun uri(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    private fun inspect(file: File): MediaMetadataInfo {
        assertTrue("Missing/empty media: $file", file.isFile && file.length() > 0)
        val result = MediaValidator.inspect(context, uri(file))
        assertTrue("Invalid media $file: $result", result is MediaValidationResult.Valid)
        return (result as MediaValidationResult.Valid).info
    }
    private fun playable(file: File): MediaMetadataInfo {
        val info = inspect(file)
        assertTrue(info.hasVideo)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri(file))
            val bitmap = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            assertNotNull("Cannot decode video: $file", bitmap)
            bitmap?.recycle()
        } finally { retriever.release() }
        return info
    }
    private fun engine(block: suspend CoroutineScope.() -> Unit) = runBlocking {
        withTimeout(210_000, block)
    }

    @Test fun mediaValidatorInspectsVideoAudioAndSilentTracks() {
        for (targetUri in listOf(uri(fixtures.landscape), Uri.fromFile(fixtures.landscape))) {
            val info = MediaValidator.inspect(context, targetUri)
            assertTrue("Expected valid metadata for $targetUri", info is MediaValidationResult.Valid)
            val meta = (info as MediaValidationResult.Valid).info
            assertTrue(meta.hasAudio)
            assertEquals(640, meta.width)
            assertEquals(360, meta.height)
            assertTrue(meta.durationMs >= 5_000)
        }
        val silent = playable(fixtures.silent)
        assertFalse(silent.hasAudio)
        assertTrue(silent.durationMs in 2_800..3_300)
    }

    @Test fun statusSplitterCreatesTwoPlayableSegments() = engine {
        val ranges = StatusSplitPlanner.planSegments(6_000, 3_000)
        assertEquals(2, ranges.size)
        ranges.forEachIndexed { i, range ->
            val file = StatusSplitterEngine.fastSplit(context, uri(fixtures.landscape), range, output("split_$i.mp4"))
            val info = playable(file)
            assertTrue(info.hasAudio)
            assertTrue("Segment duration ${info.durationMs}", info.durationMs in 2_000..3_500)
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                val midFrame = retriever.getFrameAtTime((info.durationMs / 2L) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                assertNotNull("Missing mid-frame in part $i", midFrame)
                midFrame?.recycle()
            } finally {
                retriever.release()
            }
        }
    }

    @Test fun videoCompressorExportsValidLandscapeAndPortraitMp4() = engine {
        val source = inspect(fixtures.landscape)
        val plan = CompressionCalculator.calculate(source.durationMs, source.sizeBytes, source.width, source.height, CompressionPreset.SPACE_SAVER, 2f)
        val file = VideoCompressorEngine.compress(context, uri(fixtures.landscape), output("compressed.mp4"), plan, source.width, source.height, source.sizeBytes)
        val outInfo = playable(file)
        assertTrue(outInfo.hasVideo)
        assertTrue(outInfo.width > outInfo.height)

        val portrait = Media3Export.export(context, uri(fixtures.landscape), output("src_portrait.mp4"), effects = VerticalBlurEngine.verticalEffect(720))
        val portraitMeta = inspect(portrait)
        val pPlan = CompressionCalculator.calculate(portraitMeta.durationMs, portraitMeta.sizeBytes, portraitMeta.width, portraitMeta.height, CompressionPreset.SPACE_SAVER, 2f)
        val compressedPortrait = VideoCompressorEngine.compress(context, uri(portrait), output("compressed_portrait.mp4"), pPlan, portraitMeta.width, portraitMeta.height, portraitMeta.sizeBytes)
        val cpInfo = playable(compressedPortrait)
        assertTrue("Portrait compression flipped orientation: ${cpInfo.width}x${cpInfo.height}", cpInfo.height > cpInfo.width)
        assertTrue(cpInfo.width % 2 == 0 && cpInfo.height % 2 == 0)
        assertTrue("Expected compressed portrait (${compressedPortrait.length()}) < source (${portraitMeta.sizeBytes})", compressedPortrait.length() < portraitMeta.sizeBytes)
    }

    @Test fun audioExtractorProducesAacAndRealJump3rMp3AndRejectsSilentInput() = engine {
        val aac = AudioExtractorEngine.extract(context, uri(fixtures.landscape), output("extracted.m4a"), 0, 6_000)
        val aacInfo = inspect(aac)
        assertTrue(aacInfo.hasAudio)
        assertFalse(aacInfo.hasVideo)
        assertEquals("audio/mp4a-latm", aacInfo.audioMimeType)
        val mp3 = AudioExtractorEngine.extract(context, uri(fixtures.landscape), output("extracted.mp3"), 0, 6_000, preferMp3 = true)
        assertEquals("Jump3r must succeed rather than silently use AAC fallback", "mp3", mp3.extension)
        assertEquals("audio/mpeg", inspect(mp3).audioMimeType)
        assertFalse(inspect(fixtures.silent).hasAudio)
        for (preferMp3 in listOf(false, true)) {
            val error = try {
                AudioExtractorEngine.extract(context, uri(fixtures.silent), output("silent_$preferMp3.${if (preferMp3) "mp3" else "m4a"}"), 0, 3_000, preferMp3)
                null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { failure }
            assertNotNull("Silent video extraction must fail cleanly", error)
        }
        assertTrue(playable(fixtures.landscape).hasAudio)
    }

    @Test fun verticalBlurExports720By1280Portrait() = engine {
        val effects = VerticalBlurEngine.verticalEffect(720, VerticalBackgroundStyle.BLURRED_VIDEO)
        assertTrue(effects.single() is BlurBackground9x16GlEffect)
        val file = Media3Export.export(context, uri(fixtures.landscape), output("portrait.mp4"), effects = effects)
        val info = playable(file)
        assertEquals(720, info.width)
        assertEquals(1280, info.height)
        assertTrue(info.height > info.width)
    }

    @Test fun quickEditMutesAndDoublesAudioAndVideoSpeed() = engine {
        val muted = Media3Export.export(context, uri(fixtures.landscape), output("muted.mp4"), removeAudio = true)
        assertFalse(playable(muted).hasAudio)
        val sped = Media3Export.export(context, uri(fixtures.landscape), output("speed.mp4"), effects = QuickEditEngine.speedEffect(2f), audioProcessors = QuickEditEngine.speedAudioProcessor(2f))
        val info = playable(sped)
        assertTrue(info.hasAudio)
        assertTrue("Expected ~3s, got ${info.durationMs}", info.durationMs in 2_500..3_600)
    }

    @Test fun frameGrabberDecodesPngAndJpegAt1500ms() {
        listOf(true, false).forEach { png ->
            val file = FrameGrabberEngine.capture(context, uri(fixtures.landscape), 1_500, png)
            try {
                assertEquals(if (png) "png" else "jpg", file.extension)
                val bitmap = BitmapFactory.decodeFile(file.absolutePath)
                assertNotNull(bitmap)
                try { assertEquals(640, bitmap.width); assertEquals(360, bitmap.height) }
                finally { bitmap.recycle() }
            } finally { file.delete() }
        }
    }

    @Test fun stickerMakerProducesBoundedAnimatedWebPAndPngTray() = engine {
        val result = AnimatedWebPEncoder.encode(context, uri(fixtures.landscape), output("sticker.webp"), output("tray.png"), 0, 2_000, caption = "ReelKit")
        assertTrue(result.sticker.length() in 1..512_000)
        assertTrue(result.tray.length() in 1..51_200)
        assertEquals(512, result.width)
        assertEquals(512, result.height)
        val trayBytes = result.tray.readBytes()
        assertEquals(0x89.toByte(), trayBytes[0])
        assertEquals('P'.code.toByte(), trayBytes[1])
        assertEquals('N'.code.toByte(), trayBytes[2])
        assertEquals('G'.code.toByte(), trayBytes[3])
        val bytes = result.sticker.readBytes()
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WEBPVP8X", String(bytes, 8, 8, Charsets.US_ASCII))
        var offset = 12
        val chunks = mutableListOf<String>()
        while (offset < bytes.size) {
            assertTrue(offset + 8 <= bytes.size)
            chunks += String(bytes, offset, 4, Charsets.US_ASCII)
            val size = java.nio.ByteBuffer.wrap(bytes, offset + 4, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
            assertTrue(size >= 0 && size <= bytes.size - offset - 8)
            offset += 8 + size + (size and 1)
        }
        assertEquals(bytes.size, offset)
        assertTrue(chunks.contains("ANIM"))
        assertEquals(2 * result.fps, chunks.count { it == "ANMF" })
        val tray = BitmapFactory.decodeFile(result.tray.absolutePath)
        assertNotNull(tray)
        assertEquals(96, tray.width)
        assertEquals(96, tray.height)
        tray.recycle()
        val db = Room.inMemoryDatabaseBuilder(context, ReelKitDatabase::class.java).build()
        val id = "test_${UUID.randomUUID().toString().replace("-", "")}"
        try {
            val repo = StickerPackRepository(context, db)
            db.stickerDao().savePack(StickerPackEntity(id, "Test", "ReelKit", result.tray.absolutePath))
            StickerMakerEngine(repo).generate(id, result)
            repo.padToThree(id)
            val all = db.stickerDao().items(id).first()
            assertEquals(3, all.size)
            all.forEach { item ->
                val itemBytes = File(item.uriString).readBytes()
                assertEquals("WEBPVP8X", String(itemBytes, 8, 8, Charsets.US_ASCII))
            }
            assertArrayEquals(bytes, File(all.first().uriString).readBytes())
        } finally { db.close(); File(context.filesDir, "stickers/$id").deleteRecursively() }
    }

    @Test fun voiceMergeAndAudiogramHaveRealAudioAndBothAspectRatios() = engine {
        val merged = VoiceToolsEngine.merge(context, fixtures.audio.map(::uri), output("merged.m4a"))
        val audio = inspect(merged)
        assertTrue(audio.hasAudio)
        assertFalse(audio.hasVideo)
        assertTrue("Merged duration ${audio.durationMs}", audio.durationMs in 3_700..4_400)
        val portraitMovie = AudiogramRenderer.render(context, uri(merged), output("audiogram_916.mp4"), square = false, title = "ReelKit")
        val pInfo = playable(portraitMovie)
        assertTrue(pInfo.hasAudio)
        assertEquals(720, pInfo.width)
        assertEquals(1280, pInfo.height)
        val squareMovie = AudiogramRenderer.render(context, uri(merged), output("audiogram_11.mp4"), square = true, theme = 2, title = "Square")
        val sInfo = playable(squareMovie)
        assertTrue(sInfo.hasAudio)
        assertEquals(720, sInfo.width)
        assertEquals(720, sInfo.height)
    }

    @Test fun androidKeystoreVaultPreservesEveryByte() {
        val encrypted = output("landscape.rkv")
        val restored = output("restored.mp4")
        VaultCrypto.encrypt(fixtures.landscape, encrypted)
        assertTrue(encrypted.length() > fixtures.landscape.length())
        VaultCrypto.decrypt(encrypted, restored)
        assertEquals(fixtures.landscape.length(), restored.length())
        fun sha(file: File): ByteArray {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input -> val buffer = ByteArray(64 * 1024); while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) } }
            return digest.digest()
        }
        assertArrayEquals(sha(fixtures.landscape), sha(restored))
        assertTrue(playable(restored).hasAudio)
    }

    @Test fun roomCrudSearchCollectionsAndTags() = engine {
        val db = Room.inMemoryDatabaseBuilder(context, ReelKitDatabase::class.java).build()
        try {
            val collections = db.collectionDao()
            val media = db.mediaDao()
            val tags = db.tagDao()
            val collection = collections.insert(CollectionEntity(name = "E2E", iconName = "movie", colorHex = "#123456"))
            val tag = tags.insert(TagEntity(name = "fixture"))
            val entity = MediaItemEntity(title = "Landscape", uriString = uri(fixtures.landscape).toString(), mediaType = MediaType.VIDEO, sourceTool = "e2e", collectionId = collection)
            val id = media.upsert(entity)
            tags.link(MediaTagCrossRef(id, tag))
            assertEquals(id, media.search("Landscape").first().single().id)
            assertEquals(id, media.search("fixture").first().single().id)
            assertEquals(id, media.filtered("", collection, MediaType.VIDEO, "fixture").first().single().id)
            assertEquals(tag, media.tagsFor(id).first().single().id)
            media.upsert(entity.copy(id = id, title = "Updated"))
            assertEquals("Updated", media.observeRecent().first().single().title)
            collections.update(collection, "Renamed", "favorite", "#FFFFFF")
            assertEquals("Renamed", collections.observeAll().first().single().name)
            tags.unlink(id, tag)
            assertTrue(media.byTag("fixture").first().isEmpty())
            media.clearCollection(collection)
            assertNull(media.observeRecent().first().single().collectionId)
            collections.delete(collection)
            assertTrue(collections.observeAll().first().isEmpty())
            media.delete(id)
            assertTrue(media.observeRecent().first().isEmpty())
        } finally { db.close() }
    }

    @Test fun stickerProviderQueriesMetadataStickersAndAssetBytes() = engine {
        val db = (context.applicationContext as ReelKitApplication).container.database
        val id = "e2e_${UUID.randomUUID().toString().replace("-", "")}"
        val folder = File(context.filesDir, "stickers/$id").apply { mkdirs() }
        val tray = File(folder, "tray.webp")
        val sticker = File(folder, "sticker.webp")
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(android.graphics.Color.MAGENTA)
            tray.outputStream().use { bitmap.compress(Bitmap.CompressFormat.WEBP, 80, it) }
        } finally { bitmap.recycle() }
        tray.copyTo(sticker)
        try {
            db.stickerDao().savePack(StickerPackEntity(id, "E2E Pack", "ReelKit", tray.absolutePath))
            db.stickerDao().addSticker(StickerItemEntity(packIdentifier = id, uriString = sticker.absolutePath, emoji = "test"))
            val base = "content://${context.packageName}.stickercontentprovider"
            context.contentResolver.query(Uri.parse("$base/metadata"), null, null, null, null).use { cursor ->
                assertNotNull(cursor)
                val c = checkNotNull(cursor)
                assertTrue(c.getColumnIndex("sticker_pack_publisher_email") >= 0)
                assertTrue(c.getColumnIndex("sticker_pack_privacy_policy_website") >= 0)
                val column = c.getColumnIndexOrThrow("sticker_pack_identifier")
                val versionCol = c.getColumnIndexOrThrow("image_data_version")
                var found = false
                while (c.moveToNext()) if (c.getString(column) == id) {
                    found = true
                    assertTrue(c.getString(versionCol).startsWith("1_"))
                }
                assertTrue("Inserted pack absent from metadata", found)
            }
            context.contentResolver.query(Uri.parse("$base/stickers/$id"), null, null, null, null).use { cursor ->
                val c = checkNotNull(cursor)
                assertEquals(1, c.count)
                assertTrue(c.moveToFirst())
                assertEquals(sticker.name, c.getString(c.getColumnIndexOrThrow("sticker_file_name")))
                assertEquals("test", c.getString(c.getColumnIndexOrThrow("sticker_accessibility_text")))
            }
            for (file in listOf(sticker, tray)) {
                context.contentResolver.openAssetFileDescriptor(Uri.parse("$base/stickers_asset/$id/${file.name}"), "r").use { descriptor ->
                    val asset = checkNotNull(descriptor)
                    asset.createInputStream().use { assertArrayEquals(file.readBytes(), it.readBytes()) }
                }
            }
        } finally {
            // Remove only this test's rows from the provider's real application database.
            db.openHelper.writableDatabase.execSQL("DELETE FROM sticker_items WHERE packIdentifier = ?", arrayOf<Any>(id))
            db.openHelper.writableDatabase.execSQL("DELETE FROM sticker_packs WHERE identifier = ?", arrayOf<Any>(id))
            folder.deleteRecursively()
        }
    }

    companion object {
        private lateinit var context: Context
        private lateinit var root: File
        private lateinit var fixtures: TestMediaSynthesizer.Fixtures
        @JvmStatic @BeforeClass fun synthesize() {
            context = InstrumentationRegistry.getInstrumentation().targetContext
            root = File(context.cacheDir, "share/reelkit_e2e_${UUID.randomUUID()}").apply { mkdirs() }
            try { fixtures = TestMediaSynthesizer.create(context, File(root, "fixtures")) }
            catch (failure: Throwable) { root.deleteRecursively(); throw failure }
        }
        @JvmStatic @AfterClass fun cleanFixtures() { if (::root.isInitialized) root.deleteRecursively() }
    }
}
