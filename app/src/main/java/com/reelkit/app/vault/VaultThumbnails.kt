package com.reelkit.app.vault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.security.keystore.UserNotAuthenticatedException
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import javax.crypto.SecretKey
import kotlin.math.roundToInt

/** Visual previews are compressed in RAM and only their encrypted representation reaches disk. */
object VaultThumbnails {
    private const val MAX_EDGE = 360
    private const val MAX_THUMB_BYTES = 2 * 1024 * 1024
    private const val SUFFIX = ".thumb.rkv"

    fun thumbFileFor(filesDir: File, encryptedVaultFile: File): File =
        File(File(filesDir, "vault_thumbs").apply {
            mkdirs()
            File(this, ".nomedia").createNewFile()
        }, "${encryptedVaultFile.name}$SUFFIX")

    fun encryptThumbnailBytes(bytes: ByteArray, thumbFile: File, key: SecretKey): File {
        require(bytes.size <= MAX_THUMB_BYTES) { "Thumbnail is too large" }
        ByteArrayInputStream(bytes).use { VaultCrypto.encrypt(it, thumbFile, key) }
        return thumbFile
    }

    fun encryptThumbnailBytes(context: Context, bytes: ByteArray, thumbFile: File): File {
        require(bytes.size <= MAX_THUMB_BYTES) { "Thumbnail is too large" }
        ByteArrayInputStream(bytes).use { VaultCrypto.encrypt(it, thumbFile, context = context) }
        return thumbFile
    }

    fun decryptThumbnailBytes(thumbFile: File, key: SecretKey): ByteArray =
        thumbnailBuffer().use { output ->
            thumbFile.inputStream().use { VaultCrypto.decrypt(it, output, key) }
            output.toByteArray()
        }

    fun decryptThumbnailBytes(context: Context, thumbFile: File): ByteArray =
        thumbnailBuffer().use { output ->
            VaultCrypto.decrypt(thumbFile, output, context)
            output.toByteArray()
        }

    fun decryptThumbnailBitmap(context: Context, thumbFile: File): ImageBitmap? = runCatching {
        decryptThumbnailBitmapOrThrow(context, thumbFile)
    }.getOrNull()

    fun decryptThumbnailBitmapOrThrow(context: Context, thumbFile: File): ImageBitmap? {
        val bytes = decryptThumbnailBytes(context, thumbFile)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }

    internal fun isVaultAuthFailure(error: Throwable): Boolean {
        var current: Throwable? = error
        var hops = 0
        while (current != null && hops < 8) {
            if (current is UserNotAuthenticatedException || VaultCrypto.isKeyInvalidated(current)) return true
            current = current.cause
            hops++
        }
        return false
    }

    fun generateThumbnail(context: Context, source: File, encryptedVaultFile: File, isVideo: Boolean): File? =
        generateThumbnail(context, Uri.fromFile(source), encryptedVaultFile, isVideo)

    fun generateThumbnail(context: Context, source: Uri, encryptedVaultFile: File, isVideo: Boolean): File? = runCatching {
        val bitmap = if (isVideo) {
            MediaMetadataRetriever().useCompat { retriever ->
                if (source.scheme == "file") retriever.setDataSource(requireNotNull(source.path))
                else retriever.setDataSource(context, source)
                if (Build.VERSION.SDK_INT >= 27) {
                    runCatching {
                        retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, MAX_EDGE, MAX_EDGE)
                    }.getOrNull() ?: retriever.getFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } else retriever.getFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } else {
            decodeSampledImage { context.contentResolver.openInputStream(source) }
        } ?: return@runCatching null
        val bytes = try { jpegBytes(bitmap) } finally { bitmap.recycle() }
        encryptThumbnailBytes(context, bytes, thumbFileFor(context.filesDir, encryptedVaultFile))
    }.getOrNull()

    private fun decodeSampledImage(open: () -> InputStream?): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE) sample *= 2
        return open()?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
    }

    private fun jpegBytes(bitmap: Bitmap): ByteArray {
        val scale = (MAX_EDGE.toFloat() / maxOf(bitmap.width, bitmap.height)).coerceAtMost(1f)
        val scaled = if (scale < 1f) Bitmap.createScaledBitmap(
            bitmap, (bitmap.width * scale).roundToInt().coerceAtLeast(1),
            (bitmap.height * scale).roundToInt().coerceAtLeast(1), true,
        ) else bitmap
        return try {
            thumbnailBuffer().use { output ->
                check(scaled.compress(Bitmap.CompressFormat.JPEG, 80, output))
                output.toByteArray()
            }
        } finally { if (scaled !== bitmap) scaled.recycle() }
    }

    private fun thumbnailBuffer(): ByteArrayOutputStream = object : ByteArrayOutputStream() {
        override fun write(value: Int) {
            require(count < MAX_THUMB_BYTES) { "Thumbnail is too large" }
            super.write(value)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            require(length <= MAX_THUMB_BYTES - count) { "Thumbnail is too large" }
            super.write(bytes, offset, length)
        }
    }

    fun sweepOrphanedThumbnails(
        thumbsDir: File,
        trackedVaultPaths: Set<String>,
        minAgeMs: Long = 10 * 60_000L,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        require(minAgeMs >= 0L)
        if (!thumbsDir.isDirectory || Files.isSymbolicLink(thumbsDir.toPath())) return 0
        val trackedNames = trackedVaultPaths.map { File(it).name }.toSet()
        return thumbsDir.listFiles().orEmpty().count { file ->
            file.name.endsWith(SUFFIX) &&
                Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                file.name.removeSuffix(SUFFIX) !in trackedNames &&
                file.lastModified() <= nowMs && nowMs - file.lastModified() >= minAgeMs && file.delete()
        }
    }

    private inline fun <T> MediaMetadataRetriever.useCompat(block: (MediaMetadataRetriever) -> T): T =
        try { block(this) } finally { runCatching { release() } }
}

/** Bounded LRU memory cache for unlocked encrypted vault grid thumbnails. */
internal class VaultThumbnailCache(val maxEntries: Int = 36) {
    private val lock = Any()
    private val entries = object : LinkedHashMap<Long, ImageBitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ImageBitmap>?): Boolean =
            size > maxEntries
    }
    var revision by mutableIntStateOf(0)
        private set

    init { require(maxEntries > 0) }

    operator fun get(id: Long): ImageBitmap? {
        revision
        return peek(id)
    }

    fun peek(id: Long): ImageBitmap? = synchronized(lock) { entries[id] }

    fun put(id: Long, bitmap: ImageBitmap) {
        synchronized(lock) { entries[id] = bitmap }
        revision++
    }

    fun remove(id: Long) {
        val removed = synchronized(lock) { entries.remove(id) != null }
        if (removed) revision++
    }

    fun clear() {
        val hadEntries = synchronized(lock) {
            entries.isNotEmpty().also { entries.clear() }
        }
        if (hadEntries) revision++
    }

    fun size(): Int = synchronized(lock) { entries.size }
}
