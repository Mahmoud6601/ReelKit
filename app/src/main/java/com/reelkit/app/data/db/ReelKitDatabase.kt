package com.reelkit.app.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

class ReelKitConverters {
    @TypeConverter fun mediaTypeToString(value: MediaType): String = value.name
    @TypeConverter fun stringToMediaType(value: String): MediaType =
        runCatching { MediaType.valueOf(value) }.getOrDefault(MediaType.VIDEO)
}

@Database(
    entities = [MediaItemEntity::class, CollectionEntity::class, TagEntity::class, MediaTagCrossRef::class, StickerPackEntity::class, StickerItemEntity::class],
    version = 1,
    exportSchema = true,
)
@TypeConverters(ReelKitConverters::class)
abstract class ReelKitDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao
    abstract fun collectionDao(): CollectionDao
    abstract fun tagDao(): TagDao
    abstract fun stickerDao(): StickerDao

    companion object {
        val starterCollections = listOf(
            CollectionEntity(name = "Favorites", iconName = "favorite", colorHex = "#FF4D6D", isSystem = true),
            CollectionEntity(name = "Recipes", iconName = "restaurant", colorHex = "#F59E0B", isSystem = true),
            CollectionEntity(name = "Workouts", iconName = "fitness", colorHex = "#10B981", isSystem = true),
            CollectionEntity(name = "Work", iconName = "work", colorHex = "#7B61FF", isSystem = true),
            CollectionEntity(name = "Memes", iconName = "mood", colorHex = "#22D3EE", isSystem = true),
        )
    }
}
