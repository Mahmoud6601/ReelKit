package com.reelkit.app.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

class ReelKitConverters {
    @TypeConverter fun mediaTypeToString(value: MediaType): String = value.name
    @TypeConverter fun stringToMediaType(value: String): MediaType =
        runCatching { MediaType.valueOf(value) }.getOrDefault(MediaType.VIDEO)
}

@Database(
    entities = [MediaItemEntity::class, CollectionEntity::class, TagEntity::class, MediaTagCrossRef::class, StickerPackEntity::class, StickerItemEntity::class],
    version = 2,
    exportSchema = true,
)
@TypeConverters(ReelKitConverters::class)
abstract class ReelKitDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao
    abstract fun collectionDao(): CollectionDao
    abstract fun tagDao(): TagDao
    abstract fun stickerDao(): StickerDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Note: Room runs migrate() inside a transaction where SQLite treats PRAGMA foreign_keys as a no-op;
                // orphan-safe joins below guarantee FK integrity before the transaction commits.
                // 1. Deduplicate tags case-insensitively keeping lowest id and remap cross-refs
                    db.execSQL(
                        "CREATE TEMP TABLE `_tag_remap` AS " +
                            "SELECT t.`id` AS `old_id`, m.`keep_id` AS `new_id` " +
                            "FROM `tags` t " +
                            "JOIN (SELECT LOWER(`name`) AS `lname`, MIN(`id`) AS `keep_id` FROM `tags` GROUP BY LOWER(`name`)) m " +
                            "ON LOWER(t.`name`) = m.`lname`",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `tags_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL COLLATE NOCASE)",
                    )
                    db.execSQL(
                        "INSERT INTO `tags_new` (`id`, `name`) " +
                            "SELECT `id`, `name` FROM `tags` WHERE `id` IN (SELECT DISTINCT `new_id` FROM `_tag_remap`)",
                    )
                    db.execSQL("DROP TABLE `tags`")
                    db.execSQL("ALTER TABLE `tags_new` RENAME TO `tags`")
                    db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_tags_name` ON `tags` (`name`)")

                    // 2. Rebuild media_items with FK ON DELETE SET NULL -> collections(id), clearing orphaned collectionId
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `media_items_new` (" +
                            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                            "`title` TEXT NOT NULL, `uriString` TEXT NOT NULL, `filePath` TEXT, " +
                            "`mediaType` TEXT NOT NULL, `sourceTool` TEXT NOT NULL, `durationMs` INTEGER, " +
                            "`sizeBytes` INTEGER NOT NULL, `width` INTEGER, `height` INTEGER, " +
                            "`collectionId` INTEGER, `isInVault` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, " +
                            "FOREIGN KEY(`collectionId`) REFERENCES `collections`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL)",
                    )
                    db.execSQL(
                        "INSERT INTO `media_items_new` (`id`, `title`, `uriString`, `filePath`, `mediaType`, `sourceTool`, `durationMs`, `sizeBytes`, `width`, `height`, `collectionId`, `isInVault`, `createdAt`) " +
                            "SELECT m.`id`, m.`title`, m.`uriString`, m.`filePath`, m.`mediaType`, m.`sourceTool`, m.`durationMs`, m.`sizeBytes`, m.`width`, m.`height`, " +
                            "CASE WHEN EXISTS (SELECT 1 FROM `collections` c WHERE c.`id` = m.`collectionId`) THEN m.`collectionId` ELSE NULL END, " +
                            "m.`isInVault`, m.`createdAt` FROM `media_items` m",
                    )
                    db.execSQL("DROP TABLE `media_items`")
                    db.execSQL("ALTER TABLE `media_items_new` RENAME TO `media_items`")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_title` ON `media_items` (`title`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_collectionId` ON `media_items` (`collectionId`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_mediaType` ON `media_items` (`mediaType`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_createdAt` ON `media_items` (`createdAt`)")

                    // 3. Rebuild media_tag_cross_ref with CASCADE FKs and remapped tag IDs
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `media_tag_cross_ref_new` (" +
                            "`mediaId` INTEGER NOT NULL, `tagId` INTEGER NOT NULL, PRIMARY KEY(`mediaId`, `tagId`), " +
                            "FOREIGN KEY(`mediaId`) REFERENCES `media_items`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE, " +
                            "FOREIGN KEY(`tagId`) REFERENCES `tags`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)",
                    )
                    db.execSQL(
                        "INSERT OR IGNORE INTO `media_tag_cross_ref_new` (`mediaId`, `tagId`) " +
                            "SELECT x.`mediaId`, r.`new_id` " +
                            "FROM `media_tag_cross_ref` x " +
                            "JOIN `_tag_remap` r ON x.`tagId` = r.`old_id` " +
                            "JOIN `media_items` m ON m.`id` = x.`mediaId`",
                    )
                    db.execSQL("DROP TABLE `media_tag_cross_ref`")
                    db.execSQL("ALTER TABLE `media_tag_cross_ref_new` RENAME TO `media_tag_cross_ref`")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_tag_cross_ref_tagId` ON `media_tag_cross_ref` (`tagId`)")
                    db.execSQL("DROP TABLE `_tag_remap`")

                    // 4. Rebuild sticker_items with CASCADE FK -> sticker_packs(identifier)
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `sticker_items_new` (" +
                            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `packIdentifier` TEXT NOT NULL, `uriString` TEXT NOT NULL, `emoji` TEXT NOT NULL, " +
                            "FOREIGN KEY(`packIdentifier`) REFERENCES `sticker_packs`(`identifier`) ON UPDATE NO ACTION ON DELETE CASCADE)",
                    )
                    db.execSQL(
                        "INSERT INTO `sticker_items_new` (`id`, `packIdentifier`, `uriString`, `emoji`) " +
                            "SELECT s.`id`, s.`packIdentifier`, s.`uriString`, s.`emoji` " +
                            "FROM `sticker_items` s JOIN `sticker_packs` p ON p.`identifier` = s.`packIdentifier`",
                    )
                    db.execSQL("DROP TABLE `sticker_items`")
                    db.execSQL("ALTER TABLE `sticker_items_new` RENAME TO `sticker_items`")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_sticker_items_packIdentifier` ON `sticker_items` (`packIdentifier`)")
            }
        }

        val starterCollections = listOf(
            CollectionEntity(name = "Favorites", iconName = "favorite", colorHex = "#FF4D6D", isSystem = true),
            CollectionEntity(name = "Recipes", iconName = "restaurant", colorHex = "#F59E0B", isSystem = true),
            CollectionEntity(name = "Workouts", iconName = "fitness", colorHex = "#10B981", isSystem = true),
            CollectionEntity(name = "Work", iconName = "work", colorHex = "#7B61FF", isSystem = true),
            CollectionEntity(name = "Memes", iconName = "mood", colorHex = "#22D3EE", isSystem = true),
        )
    }
}
