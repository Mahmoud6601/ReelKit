package com.reelkit.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

fun escapeLikeQuery(raw: String): String =
    raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

@Dao
interface MediaDao {
    @Query("SELECT * FROM media_items WHERE isInVault = 0 ORDER BY createdAt DESC")
    fun observeRecent(): Flow<List<MediaItemEntity>>

    @Query("SELECT DISTINCT m.* FROM media_items m LEFT JOIN media_tag_cross_ref x ON x.mediaId=m.id LEFT JOIN tags t ON t.id=x.tagId WHERE m.isInVault=0 AND (:query = '' OR m.title LIKE '%' || :query || '%' ESCAPE '\\' OR t.name LIKE '%' || :query || '%' ESCAPE '\\') AND (:collectionId IS NULL OR m.collectionId=:collectionId) AND (:type IS NULL OR m.mediaType=:type) AND (:tag IS NULL OR EXISTS (SELECT 1 FROM media_tag_cross_ref tx JOIN tags tt ON tt.id=tx.tagId WHERE tx.mediaId=m.id AND tt.name=:tag)) ORDER BY m.createdAt DESC")
    fun filtered(query: String, collectionId: Long?, type: MediaType?, tag: String?): Flow<List<MediaItemEntity>>

    @Query("UPDATE media_items SET collectionId=NULL WHERE collectionId=:collectionId")
    suspend fun clearCollection(collectionId: Long)

    @Query("SELECT DISTINCT m.* FROM media_items m LEFT JOIN media_tag_cross_ref x ON x.mediaId=m.id LEFT JOIN tags t ON t.id=x.tagId WHERE m.isInVault=0 AND (m.title LIKE '%' || :query || '%' ESCAPE '\\' OR t.name LIKE '%' || :query || '%' ESCAPE '\\') ORDER BY m.createdAt DESC")
    fun search(query: String): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE collectionId = :collectionId AND isInVault = 0 ORDER BY createdAt DESC")
    fun byCollection(collectionId: Long): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE mediaType = :type AND isInVault = 0 ORDER BY createdAt DESC")
    fun byType(type: MediaType): Flow<List<MediaItemEntity>>

    @Query("SELECT DISTINCT m.* FROM media_items m INNER JOIN media_tag_cross_ref x ON x.mediaId = m.id INNER JOIN tags t ON t.id = x.tagId WHERE t.name = :tag AND m.isInVault = 0 ORDER BY m.createdAt DESC")
    fun byTag(tag: String): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE isInVault = 1 ORDER BY createdAt DESC")
    fun observeVault(): Flow<List<MediaItemEntity>>

    @Query("SELECT filePath FROM media_items WHERE isInVault = 1 AND filePath IS NOT NULL")
    suspend fun vaultFilePaths(): List<String>

    @androidx.room.Upsert
    suspend fun upsert(item: MediaItemEntity): Long

    @Query("DELETE FROM media_items WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM media_items WHERE isInVault = 1")
    suspend fun deleteVaultItems()

    @Query("UPDATE media_items SET collectionId=:collectionId WHERE id=:id")
    suspend fun moveToCollection(id: Long, collectionId: Long?)

    @Query("DELETE FROM media_tag_cross_ref WHERE mediaId=:mediaId")
    suspend fun clearTags(mediaId: Long)

    @Query("SELECT t.* FROM tags t INNER JOIN media_tag_cross_ref x ON x.tagId=t.id WHERE x.mediaId=:mediaId ORDER BY t.name COLLATE NOCASE")
    fun tagsFor(mediaId: Long): Flow<List<TagEntity>>
}

@Dao
interface CollectionDao {
    @Query("SELECT * FROM collections ORDER BY isSystem DESC, name COLLATE NOCASE")
    fun observeAll(): Flow<List<CollectionEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertAll(collections: List<CollectionEntity>)

    @Insert
    suspend fun insert(collection: CollectionEntity): Long

    @Query("UPDATE collections SET name=:name, iconName=:icon, colorHex=:color WHERE id=:id AND isSystem=0")
    suspend fun update(id: Long, name: String, icon: String, color: String)

    @Query("DELETE FROM collections WHERE id=:id AND isSystem=0")
    suspend fun delete(id: Long)
}

@Dao
interface TagDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(tag: TagEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun link(crossRef: MediaTagCrossRef)

    @Query("SELECT * FROM tags ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<TagEntity>>

    @Query("SELECT id FROM tags WHERE name=:name COLLATE NOCASE LIMIT 1")
    suspend fun idFor(name: String): Long?

    @Query("DELETE FROM media_tag_cross_ref WHERE mediaId=:mediaId AND tagId=:tagId")
    suspend fun unlink(mediaId: Long, tagId: Long)
}

@Dao
interface StickerDao {
    @Query("DELETE FROM sticker_items WHERE id = :id")
    suspend fun deleteSticker(id: Long)

    @Query("DELETE FROM sticker_packs WHERE identifier = :identifier")
    suspend fun deletePack(identifier: String)

    @Query("SELECT * FROM sticker_packs ORDER BY createdAt DESC")
    fun packs(): Flow<List<StickerPackEntity>>

    @Query("SELECT * FROM sticker_packs ORDER BY createdAt DESC")
    fun packsSync(): List<StickerPackEntity>

    @Query("SELECT * FROM sticker_packs WHERE identifier = :identifier LIMIT 1")
    suspend fun pack(identifier: String): StickerPackEntity?

    @Query("SELECT * FROM sticker_packs WHERE identifier = :identifier LIMIT 1")
    fun packSync(identifier: String): StickerPackEntity?

    @Query("SELECT * FROM sticker_items WHERE packIdentifier = :packIdentifier")
    fun items(packIdentifier: String): Flow<List<StickerItemEntity>>

    @Query("SELECT * FROM sticker_items WHERE packIdentifier = :packIdentifier")
    fun itemsSync(packIdentifier: String): List<StickerItemEntity>

    @androidx.room.Upsert
    suspend fun savePack(pack: StickerPackEntity)

    @Insert
    suspend fun addSticker(item: StickerItemEntity): Long
}
