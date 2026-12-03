package com.reelkit.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MediaDao {
    @Query("SELECT * FROM media_items WHERE isInVault = 0 ORDER BY createdAt DESC") fun observeRecent(): Flow<List<MediaItemEntity>>
    @Query("SELECT * FROM media_items WHERE isInVault = 0 AND title LIKE '%' || :query || '%' ORDER BY createdAt DESC") fun search(query: String): Flow<List<MediaItemEntity>>
    @Query("SELECT * FROM media_items WHERE collectionId = :collectionId AND isInVault = 0 ORDER BY createdAt DESC") fun byCollection(collectionId: Long): Flow<List<MediaItemEntity>>
    @Query("SELECT * FROM media_items WHERE mediaType = :type AND isInVault = 0 ORDER BY createdAt DESC") fun byType(type: MediaType): Flow<List<MediaItemEntity>>
    @Query("SELECT DISTINCT m.* FROM media_items m INNER JOIN media_tag_cross_ref x ON x.mediaId = m.id INNER JOIN tags t ON t.id = x.tagId WHERE t.name LIKE '%' || :tag || '%' AND m.isInVault = 0 ORDER BY m.createdAt DESC") fun byTag(tag: String): Flow<List<MediaItemEntity>>
    @Query("SELECT * FROM media_items WHERE isInVault = 1 ORDER BY createdAt DESC") fun observeVault(): Flow<List<MediaItemEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(item: MediaItemEntity): Long
    @Query("DELETE FROM media_items WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface CollectionDao {
    @Query("SELECT * FROM collections ORDER BY isSystem DESC, name COLLATE NOCASE") fun observeAll(): Flow<List<CollectionEntity>>
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun insertAll(collections: List<CollectionEntity>)
    @Insert suspend fun insert(collection: CollectionEntity): Long
}

@Dao
interface TagDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(tag: TagEntity): Long
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun link(crossRef: MediaTagCrossRef)
}

@Dao
interface StickerDao {
    @Query("SELECT * FROM sticker_packs ORDER BY createdAt DESC") fun packs(): Flow<List<StickerPackEntity>>
    @Query("SELECT * FROM sticker_packs WHERE identifier = :identifier LIMIT 1") suspend fun pack(identifier: String): StickerPackEntity?
    @Query("SELECT * FROM sticker_items WHERE packIdentifier = :packIdentifier") fun items(packIdentifier: String): Flow<List<StickerItemEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun savePack(pack: StickerPackEntity)
    @Insert suspend fun addSticker(item: StickerItemEntity): Long
}
