package com.reelkit.app.whatsapp.stickers

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.core.graphics.withTranslation
import com.reelkit.app.BuildConfig
import com.reelkit.app.R
import com.reelkit.app.data.db.ReelKitDatabase
import com.reelkit.app.data.db.StickerItemEntity
import com.reelkit.app.data.db.StickerPackEntity
import kotlinx.coroutines.flow.first
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun exifTransformMatrix(orientation: Int): Matrix = Matrix().apply {
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
    }
}

object AnimatedWebPEncoder {
    data class Result(val sticker: File, val tray: File, val width: Int = 512, val height: Int = 512, val fps: Int, val quality: Int)
    private data class Chunk(val type: String, val bytes: ByteArray)

    fun encode(context: Context, uri: Uri, output: File, tray: File, startMs: Long, endMs: Long, fit: Boolean = false, caption: String = ""): Result {
        require(endMs - startMs in 1_000L..5_000L) { "Choose a clip between 1 and 5 seconds" }
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(context, uri)
        val duration = (endMs - startMs).toInt()
        try {
            for (fps in listOf(10, 8, 6)) for (quality in listOf(70, 55, 40, 28)) {
                val frames = mutableListOf<List<Chunk>>()
                var first: Bitmap? = null
                val count = (duration * fps / 1000).coerceIn(1, 50)
                for (i in 0 until count) {
                    val source = retriever.getFrameAtTime((startMs + i * 1000L / fps) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
                    // MediaMetadataRetriever already returns frames upright; do not re-apply VIDEO_ROTATION.
                    val fixed = render(source, fit, caption)
                    source.recycle()
                    if (first == null) first = fixed.copy(Bitmap.Config.ARGB_8888, false)
                    val encoded = ByteArrayOutputStream().also { fixed.compress(webpFormat(), quality, it) }.toByteArray()
                    fixed.recycle()
                    frames += parseChunks(encoded)
                }
                val poster = first ?: error("Could not decode video frame")
                try {
                    encodeTrayPng(poster, tray)
                } finally {
                    poster.recycle()
                }
                val animation = mux(frames, 1000 / fps)
                if (animation.size <= 512_000) {
                    output.writeBytes(animation)
                    return Result(output, tray, fps = fps, quality = quality)
                }
            }
            error("This clip cannot fit under 500 KB. Trim it shorter and retry.")
        } finally {
            retriever.release()
        }
    }

    fun encodeImage(context: Context, uri: Uri, output: File, tray: File, fit: Boolean = false, caption: String = ""): Result {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Could not decode image" }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
        val bitmap = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: error("Could not decode image")
        val orientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
        val matrix = exifTransformMatrix(orientation)
        val upright = if (matrix.isIdentity) bitmap else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        val rendered = try { render(upright, fit, caption) } finally {
            if (upright !== bitmap) upright.recycle()
            bitmap.recycle()
        }
        try {
            encodeTrayPng(rendered, tray)
            for (quality in listOf(80, 65, 50, 35)) {
                val encoded = ByteArrayOutputStream().also { rendered.compress(webpFormat(), quality, it) }.toByteArray()
                val chunks = parseChunks(encoded)
                val bytes = mux(listOf(chunks, chunks), 500)
                if (bytes.size <= 512_000) {
                    output.writeBytes(bytes)
                    return Result(output, tray, fps = 2, quality = quality)
                }
            }
            error("This image cannot fit under 500 KB")
        } finally { rendered.recycle() }
    }

    /** Encodes a 96x96 PNG tray icon strictly <= 50 KB as required by WhatsApp. */
    fun encodeTrayPng(poster: Bitmap, tray: File) {
        tray.parentFile?.mkdirs()
        for (size in listOf(96, 80, 64)) {
            val scaled = poster.scale(size, size, true)
            val canvas96 = if (size == 96) scaled else createBitmap(96, 96).also { out ->
                val c = Canvas(out)
                val off = (96f - size) * 0.5f
                c.drawBitmap(scaled, off, off, Paint(Paint.ANTI_ALIAS_FLAG))
                scaled.recycle()
            }
            val bytes = ByteArrayOutputStream().also { canvas96.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            canvas96.recycle()
            if (bytes.size <= 50 * 1024) {
                tray.writeBytes(bytes)
                return
            }
        }
        error("Unable to fit PNG tray icon under 50 KB")
    }

    /** Generates a tiny valid 512x512 animated WebP for starter padding in animated packs. */
    internal fun createStarterAnimatedWebP(output: File, color: Int) {
        val colors = listOf(color, (color and 0x00FFFFFF) or 0xCC000000.toInt())
        val frames = colors.map { c ->
            val bitmap = createBitmap(512, 512).apply { eraseColor(c) }
            val encoded = ByteArrayOutputStream().also { bitmap.compress(webpFormat(), 75, it) }.toByteArray()
            bitmap.recycle()
            parseChunks(encoded)
        }
        output.parentFile?.mkdirs()
        output.writeBytes(mux(frames, 500))
    }

    private fun render(source: Bitmap, fit: Boolean, caption: String): Bitmap {
        val out = createBitmap(512, 512)
        val canvas = Canvas(out)
        canvas.drawColor(android.graphics.Color.TRANSPARENT)
        val scale = if (fit) minOf(512f / source.width, 512f / source.height) else maxOf(512f / source.width, 512f / source.height)
        val w = source.width * scale
        val h = source.height * scale
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, null, RectF((512 - w) / 2, (512 - h) / 2, (512 + w) / 2, (512 + h) / 2), paint)
        if (caption.isNotBlank()) {
            val text = android.text.StaticLayout.Builder.obtain(
                caption,
                0,
                caption.length,
                android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = 38f
                    color = -1
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                },
                456,
            ).setAlignment(android.text.Layout.Alignment.ALIGN_CENTER).setMaxLines(2).build()
            val top = (512 - text.height - 24).coerceAtLeast(0)
            val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xBB000000.toInt() }
            canvas.drawRoundRect(16f, top.toFloat(), 496f, (top + text.height + 16).toFloat(), 24f, 24f, pill)
            canvas.withTranslation(28f, (top + 8).toFloat()) {
                text.draw(this)
            }
        }
        return out
    }

    private fun parseChunks(data: ByteArray): List<Chunk> {
        require(data.size >= 12 && String(data, 0, 4) == "RIFF" && String(data, 8, 4) == "WEBP")
        val chunks = mutableListOf<Chunk>()
        var pos = 12
        while (pos + 8 <= data.size) {
            val type = String(data, pos, 4)
            val n = ByteBuffer.wrap(data, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            require(n >= 0 && pos + 8 + n <= data.size)
            chunks += Chunk(type, data.copyOfRange(pos + 8, pos + 8 + n))
            pos += 8 + n + (n and 1)
        }
        require(chunks.any { it.type.startsWith("VP8") })
        return chunks
    }

    /** Pure container entry point for JVM verification; payloads are encoded WebP chunks. */
    internal fun muxForTest(frames: List<List<Pair<String, ByteArray>>>, frameMs: Int): ByteArray =
        mux(frames.map { frame -> frame.map { (type, bytes) -> Chunk(type, bytes) } }, frameMs)

    private fun mux(frames: List<List<Chunk>>, frameMs: Int): ByteArray {
        require(frames.isNotEmpty())
        val imageChunks = frames.map { list -> list.filter { it.type in setOf("VP8 ", "VP8L", "ALPH") } }
        val alpha = imageChunks.any { chunks ->
            chunks.any { it.type == "ALPH" } || chunks.any { it.type == "VP8L" && (it.bytes.getOrNull(4)?.toInt()?.and(0x10) ?: 0) != 0 }
        }
        val body = ByteArrayOutputStream()
        val flags = 0x02 or if (alpha) 0x10 else 0
        val vp8x = byteArrayOf(flags.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0).also {
            val w = 511
            val h = 511
            it[4] = w.toByte(); it[5] = (w ushr 8).toByte(); it[6] = (w ushr 16).toByte()
            it[7] = h.toByte(); it[8] = (h ushr 8).toByte(); it[9] = (h ushr 16).toByte()
        }
        chunk(body, "VP8X", vp8x)
        chunk(body, "ANIM", byteArrayOf(0, 0, 0, 0, 0, 0))
        imageChunks.forEach { chunks ->
            val payload = ByteArrayOutputStream()
            chunks.forEach { chunk(payload, it.type, it.bytes) }
            val header = byteArrayOf(
                0, 0, 0, 0, 0, 0,
                255.toByte(), 1, 0,
                255.toByte(), 1, 0,
                frameMs.toByte(), (frameMs ushr 8).toByte(), (frameMs ushr 16).toByte(),
                0,
            )
            chunk(body, "ANMF", header + payload.toByteArray())
        }
        val contents = body.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray())
        writeInt(out, contents.size + 4)
        out.write("WEBP".toByteArray())
        out.write(contents)
        return out.toByteArray()
    }

    private fun chunk(out: ByteArrayOutputStream, type: String, bytes: ByteArray) {
        out.write(type.toByteArray())
        writeInt(out, bytes.size)
        out.write(bytes)
        if (bytes.size and 1 == 1) out.write(0)
    }

    private fun writeInt(out: ByteArrayOutputStream, n: Int) {
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array())
    }

    private fun webpFormat() = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
}

object StickerWebPValidator {
    const val MAX_STICKER_BYTES = 512_000

    fun isAnimatedWebP(bytes: ByteArray): Boolean {
        if (bytes.size < 12 || String(bytes, 0, 4) != "RIFF" || String(bytes, 8, 4) != "WEBP") return false
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val type = String(bytes, pos, 4)
            val size = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (size < 0 || pos + 8 + size > bytes.size) break
            if (type == "ANIM") return true
            if (type == "VP8X" && size >= 1 && (bytes[pos + 8].toInt() and 0x02) != 0) return true
            pos += 8 + size + (size and 1)
        }
        return false
    }

    fun parseDimensions(bytes: ByteArray): Pair<Int, Int>? {
        if (bytes.size < 12 || String(bytes, 0, 4) != "RIFF" || String(bytes, 8, 4) != "WEBP") return null
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val type = String(bytes, pos, 4)
            val size = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (size < 0 || pos + 8 + size > bytes.size) break
            val p = pos + 8
            if (type == "VP8X" && size >= 10) {
                val w = 1 + ((bytes[p + 4].toInt() and 0xFF) or ((bytes[p + 5].toInt() and 0xFF) shl 8) or ((bytes[p + 6].toInt() and 0xFF) shl 16))
                val h = 1 + ((bytes[p + 7].toInt() and 0xFF) or ((bytes[p + 8].toInt() and 0xFF) shl 8) or ((bytes[p + 9].toInt() and 0xFF) shl 16))
                return w to h
            } else if (type == "VP8 " && size >= 10 && (bytes[p + 3].toInt() and 0xFF) == 0x9D &&
                (bytes[p + 4].toInt() and 0xFF) == 0x01 && (bytes[p + 5].toInt() and 0xFF) == 0x2A
            ) {
                val w = ((bytes[p + 6].toInt() and 0xFF) or ((bytes[p + 7].toInt() and 0x3F) shl 8))
                val h = ((bytes[p + 8].toInt() and 0xFF) or ((bytes[p + 9].toInt() and 0x3F) shl 8))
                return w to h
            } else if (type == "VP8L" && size >= 5 && (bytes[p].toInt() and 0xFF) == 0x2F) {
                val bits = (bytes[p + 1].toInt() and 0xFF) or
                    ((bytes[p + 2].toInt() and 0xFF) shl 8) or
                    ((bytes[p + 3].toInt() and 0xFF) shl 16) or
                    ((bytes[p + 4].toInt() and 0xFF) shl 24)
                val w = (bits and 0x3FFF) + 1
                val h = ((bits ushr 14) and 0x3FFF) + 1
                return w to h
            }
            pos += 8 + size + (size and 1)
        }
        return null
    }

    fun validate(bytes: ByteArray): String? {
        if (bytes.size > MAX_STICKER_BYTES) return "Sticker exceeds 500 KB WhatsApp limit (${bytes.size} bytes)"
        val dims = parseDimensions(bytes) ?: return "File is not a valid WebP sticker"
        if (dims.first != 512 || dims.second != 512) return "Sticker must be 512x512 (got ${dims.first}x${dims.second})"
        return null
    }
}

class StickerPackRepository(private val context: Context, private val db: ReelKitDatabase) {
    val packs get() = db.stickerDao().packs()
    fun items(id: String) = db.stickerDao().items(id)

    suspend fun create(name: String, publisher: String): StickerPackEntity {
        val id = "reelkit_${System.currentTimeMillis()}"
        val folder = File(context.filesDir, "stickers/$id").apply { mkdirs() }
        val tray = File(folder, "tray.png")
        val bitmap = createBitmap(96, 96).apply { eraseColor(0xFF6C5CE7.toInt()) }
        try {
            AnimatedWebPEncoder.encodeTrayPng(bitmap, tray)
        } finally {
            bitmap.recycle()
        }
        return StickerPackEntity(id, name, publisher, tray.absolutePath).also { db.stickerDao().savePack(it) }
    }

    suspend fun add(id: String, source: File, emoji: String = "😀", trayImage: File? = null) {
        require(db.stickerDao().items(id).first().size < 30) { "Sticker packs can contain at most 30 stickers" }
        require(source.isFile && source.extension.equals("webp", true)) { "Invalid sticker file" }
        val bytes = source.readBytes()
        StickerWebPValidator.validate(bytes)?.let { throw IllegalArgumentException(it) }
        val folder = File(context.filesDir, "stickers/$id").canonicalFile
        folder.mkdirs()
        val uniqueName = "sticker_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.webp"
        val target = File(folder, uniqueName).canonicalFile
        require(target.parentFile == folder)
        target.writeBytes(bytes)
        if (trayImage != null && trayImage.isFile) {
            val packTray = File(folder, "tray.png")
            trayImage.copyTo(packTray, true)
            db.stickerDao().pack(id)?.let { existing ->
                if (existing.trayImageUri != packTray.absolutePath) {
                    db.stickerDao().savePack(existing.copy(trayImageUri = packTray.absolutePath))
                }
            }
        }
        db.stickerDao().addSticker(StickerItemEntity(packIdentifier = id, uriString = target.absolutePath, emoji = emoji))
    }

    suspend fun padToThree(id: String) {
        val current = db.stickerDao().items(id).first()
        var n = current.count()
        val starterColors = intArrayOf(0xFFFF6B6B.toInt(), 0xFF48DBFB.toInt(), 0xFF1DD1A1.toInt())
        while (n < 3) {
            val file = File(context.cacheDir, "starter_${System.currentTimeMillis()}_$n.webp")
            try {
                AnimatedWebPEncoder.createStarterAnimatedWebP(file, starterColors[n % starterColors.size])
                add(id, file)
            } finally {
                file.delete()
            }
            n++
        }
    }

    suspend fun removeSticker(item: StickerItemEntity) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        db.stickerDao().deleteSticker(item.id)
        File(item.uriString).delete()
        Unit
    }

    suspend fun deletePack(identifier: String) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        db.stickerDao().deletePack(identifier)
        File(context.filesDir, "stickers/$identifier").deleteRecursively()
        Unit
    }

    fun installedWhatsAppPackages(): List<String> = listOf("com.whatsapp", "com.whatsapp.w4b").filter {
            try {
                context.packageManager.getPackageInfo(it, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }
    fun buildWhatsAppIntent(pack: StickerPackEntity, targetPackage: String? = null): Pair<Intent?, String?> {
        val packages = installedWhatsAppPackages()
        if (packages.isEmpty()) return null to context.getString(R.string.whatsapp_missing)
        val intent = Intent("com.whatsapp.intent.action.ENABLE_STICKER_PACK")
            .setPackage(targetPackage?.takeIf { it in packages } ?: packages.first())
            .putExtra("sticker_pack_id", pack.identifier)
            .putExtra("sticker_pack_authority", "${BuildConfig.APPLICATION_ID}.stickercontentprovider")
            .putExtra("sticker_pack_name", pack.name)
        return intent to null
    }
}

class StickerMakerEngine(private val repository: StickerPackRepository) {
    suspend fun generate(id: String, result: AnimatedWebPEncoder.Result) = repository.add(id, result.sticker, trayImage = result.tray)
}
