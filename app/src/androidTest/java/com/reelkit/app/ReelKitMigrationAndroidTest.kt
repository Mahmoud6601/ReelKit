package com.reelkit.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.reelkit.app.data.db.MediaItemEntity
import com.reelkit.app.data.db.MediaType
import com.reelkit.app.data.db.ReelKitDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ReelKitMigrationAndroidTest {
    private lateinit var context: Context
    private lateinit var dbName: String

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        dbName = "migration_test_${UUID.randomUUID()}.db"
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    @Test
    fun migrate1To2DeduplicatesTagsAndEnforcesForeignKeys() = runBlocking {
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { v1 ->
            v1.execSQL("CREATE TABLE IF NOT EXISTS `media_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `uriString` TEXT NOT NULL, `filePath` TEXT, `mediaType` TEXT NOT NULL, `sourceTool` TEXT NOT NULL, `durationMs` INTEGER, `sizeBytes` INTEGER NOT NULL, `width` INTEGER, `height` INTEGER, `collectionId` INTEGER, `isInVault` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_title` ON `media_items` (`title`)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_collectionId` ON `media_items` (`collectionId`)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_mediaType` ON `media_items` (`mediaType`)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_createdAt` ON `media_items` (`createdAt`)")
            v1.execSQL("CREATE TABLE IF NOT EXISTS `collections` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `iconName` TEXT NOT NULL, `colorHex` TEXT NOT NULL, `isSystem` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)")
            v1.execSQL("CREATE TABLE IF NOT EXISTS `tags` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL)")
            v1.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_tags_name` ON `tags` (`name`)")
            v1.execSQL("CREATE TABLE IF NOT EXISTS `media_tag_cross_ref` (`mediaId` INTEGER NOT NULL, `tagId` INTEGER NOT NULL, PRIMARY KEY(`mediaId`, `tagId`))")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_media_tag_cross_ref_tagId` ON `media_tag_cross_ref` (`tagId`)")
            v1.execSQL("CREATE TABLE IF NOT EXISTS `sticker_packs` (`identifier` TEXT NOT NULL, `name` TEXT NOT NULL, `publisher` TEXT NOT NULL, `trayImageUri` TEXT NOT NULL, `isWhatsAppPack` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`identifier`))")
            v1.execSQL("CREATE TABLE IF NOT EXISTS `sticker_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `packIdentifier` TEXT NOT NULL, `uriString` TEXT NOT NULL, `emoji` TEXT NOT NULL)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_sticker_items_packIdentifier` ON `sticker_items` (`packIdentifier`)")

            v1.execSQL("INSERT INTO `collections` (`id`, `name`, `iconName`, `colorHex`, `isSystem`, `createdAt`) VALUES (1, 'Custom', 'folder', '#FFFFFF', 0, 1000)")
            v1.execSQL("INSERT INTO `media_items` (`id`, `title`, `uriString`, `filePath`, `mediaType`, `sourceTool`, `durationMs`, `sizeBytes`, `width`, `height`, `collectionId`, `isInVault`, `createdAt`) VALUES (10, 'Clip', 'content://test/10', NULL, 'VIDEO', 'test', 5000, 1024, 640, 360, 1, 0, 1000)")
            v1.execSQL("INSERT INTO `media_items` (`id`, `title`, `uriString`, `filePath`, `mediaType`, `sourceTool`, `durationMs`, `sizeBytes`, `width`, `height`, `collectionId`, `isInVault`, `createdAt`) VALUES (11, 'Orphaned', 'content://test/11', NULL, 'VIDEO', 'test', 5000, 1024, 640, 360, 999, 0, 1001)")
            v1.execSQL("INSERT INTO `tags` (`id`, `name`) VALUES (1, 'Work'), (2, 'work')")
            v1.execSQL("INSERT INTO `media_tag_cross_ref` (`mediaId`, `tagId`) VALUES (10, 2)")
            v1.execSQL("INSERT INTO `sticker_packs` (`identifier`, `name`, `publisher`, `trayImageUri`, `isWhatsAppPack`, `createdAt`) VALUES ('p1', 'Pack 1', 'ReelKit', '/tmp/t.png', 0, 1000)")
            v1.execSQL("INSERT INTO `sticker_items` (`id`, `packIdentifier`, `uriString`, `emoji`) VALUES (1, 'p1', '/tmp/s.webp', '😀')")
            v1.version = 1
        }

        val room = Room.databaseBuilder(context, ReelKitDatabase::class.java, dbName)
            .addMigrations(ReelKitDatabase.MIGRATION_1_2)
            .build()
        try {
            // 1. Trigger open & verify tags deduped keeping lowest id = 1 and cross-ref remapped to tagId = 1
            val allTags = room.tagDao().observeAll().first()
            assertEquals(1, allTags.size)
            assertEquals(1L, allTags.single().id)
            val tagsFor10 = room.mediaDao().tagsFor(10L).first()
            assertEquals(listOf(1L), tagsFor10.map { it.id })

            // 2. Orphaned collectionId 999 was sanitized to NULL during migration
            val itemsBefore = room.mediaDao().observeRecent().first().associateBy { it.id }
            assertEquals(1L, itemsBefore[10L]?.collectionId)
            assertNull(itemsBefore[11L]?.collectionId)

            // 3. Upsert on existing item preserves media_tag_cross_ref
            room.mediaDao().upsert(itemsBefore[10L]!!.copy(title = "Clip Renamed"))
            assertEquals(listOf(1L), room.mediaDao().tagsFor(10L).first().map { it.id })

            // 4. Deleting collection sets collectionId = NULL via ON DELETE SET NULL
            room.collectionDao().delete(1L)
            val afterColDelete = room.mediaDao().observeRecent().first().first { it.id == 10L }
            assertNull(afterColDelete.collectionId)

            // 5. Updating sticker pack via savePack (@Upsert) must NOT cascade-delete sticker_items
            val existingPack = room.stickerDao().packSync("p1")!!
            room.stickerDao().savePack(existingPack.copy(trayImageUri = "/tmp/tray_updated.png"))
            assertEquals(1, room.stickerDao().itemsSync("p1").size)

            // 6. Deleting media item cascades media_tag_cross_ref
            room.mediaDao().delete(10L)
            assertTrue(room.mediaDao().tagsFor(10L).first().isEmpty())

            // 7. Deleting sticker pack cascades sticker_items
            room.openHelper.writableDatabase.execSQL("DELETE FROM sticker_packs WHERE identifier = 'p1'")
            assertTrue(room.stickerDao().itemsSync("p1").isEmpty())
        } finally {
            room.close()
        }
    }
}
