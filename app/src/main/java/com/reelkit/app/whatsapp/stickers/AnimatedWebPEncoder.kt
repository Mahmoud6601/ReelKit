package com.reelkit.app.whatsapp.stickers

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.content.FileProvider
import com.reelkit.app.BuildConfig
import com.reelkit.app.data.db.ReelKitDatabase
import com.reelkit.app.data.db.StickerItemEntity
import com.reelkit.app.data.db.StickerPackEntity
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.first

object AnimatedWebPEncoder {
    data class Result(val sticker: File, val tray: File, val width: Int = 512, val height: Int = 512, val fps: Int, val quality: Int)
    private data class Chunk(val type: String, val bytes: ByteArray)

    fun encode(context: Context, uri: Uri, output: File, tray: File, startMs: Long, endMs: Long, fit: Boolean = false, caption: String = ""): Result {
        require(endMs - startMs in 1_000L..5_000L) { "Choose a clip between 1 and 5 seconds" }
        val retriever = MediaMetadataRetriever(); retriever.setDataSource(context, uri)
        val duration = (endMs - startMs).toInt(); val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        try {
            for (fps in listOf(10, 8, 6)) for (quality in listOf(70, 55, 40, 28)) {
                val frames = mutableListOf<List<Chunk>>(); var first: Bitmap? = null
                val count = (duration * fps / 1000).coerceIn(1, 50)
                for (i in 0 until count) {
                    val source = retriever.getFrameAtTime((startMs + i * 1000L / fps) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
                    val fixed = render(source, rotation, fit, caption); source.recycle(); if (first == null) first = fixed.copy(Bitmap.Config.ARGB_8888, false)
                    val encoded = ByteArrayOutputStream().also { fixed.compress(webpFormat(), quality, it) }.toByteArray(); fixed.recycle()
                    frames += parseChunks(encoded)
                }
                val poster = first ?: error("Could not decode video frame")
                val icon = Bitmap.createScaledBitmap(poster, 96, 96, true)
                poster.recycle()
                for (trayQuality in listOf(82, 68, 52, 38)) {
                    val bytes = ByteArrayOutputStream().also { icon.compress(webpFormat(), trayQuality, it) }.toByteArray()
                    if (bytes.size <= 50 * 1024) { tray.writeBytes(bytes); break }
                }
                icon.recycle()
                require(tray.isFile && tray.length() <= 50 * 1024) { "Unable to fit tray icon under 50 KB" }
                val animation = mux(frames, 1000 / fps)
                if (animation.size <= 512_000) { output.writeBytes(animation); return Result(output, tray, fps = fps, quality = quality) }
            }
            error("This clip cannot fit under 500 KB. Trim it shorter and retry.")
        } finally { retriever.release() }
    }

    private fun render(source: Bitmap, rotation: Int, fit: Boolean, caption: String): Bitmap {
        val oriented = if (rotation % 360 == 0) source else Bitmap.createBitmap(source, 0, 0, source.width, source.height, android.graphics.Matrix().apply { postRotate(rotation.toFloat()) }, true)
        val out = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888); val canvas = Canvas(out); canvas.drawColor(android.graphics.Color.TRANSPARENT)
        val scale = if (fit) minOf(512f / oriented.width, 512f / oriented.height) else maxOf(512f / oriented.width, 512f / oriented.height)
        val w = oriented.width * scale; val h = oriented.height * scale
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(oriented, null, RectF((512-w)/2, (512-h)/2, (512+w)/2, (512+h)/2), paint)
        if (caption.isNotBlank()) {
            val text = android.text.StaticLayout.Builder.obtain(caption, 0, caption.length, android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 38f; color = -1; typeface = Typeface.create("sans-serif", Typeface.BOLD) }, 456).setAlignment(android.text.Layout.Alignment.ALIGN_CENTER).setMaxLines(2).build()
            val top = (512 - text.height - 24).coerceAtLeast(0); val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xBB000000.toInt() }
            canvas.drawRoundRect(16f, top.toFloat(), 496f, (top + text.height + 16).toFloat(), 24f, 24f, pill); canvas.save(); canvas.translate(28f, (top + 8).toFloat()); text.draw(canvas); canvas.restore()
        }
        if (oriented !== source) oriented.recycle()
        return out
    }

    private fun parseChunks(data: ByteArray): List<Chunk> {
        require(data.size >= 12 && String(data, 0, 4) == "RIFF" && String(data, 8, 4) == "WEBP")
        val chunks = mutableListOf<Chunk>(); var pos = 12
        while (pos + 8 <= data.size) { val type = String(data, pos, 4); val n = ByteBuffer.wrap(data, pos+4, 4).order(ByteOrder.LITTLE_ENDIAN).int; require(n >= 0 && pos+8+n <= data.size); chunks += Chunk(type, data.copyOfRange(pos+8, pos+8+n)); pos += 8+n+(n and 1) }
        require(chunks.any { it.type.startsWith("VP8") }); return chunks
    }
    /** Pure container entry point for JVM verification; payloads are encoded WebP chunks. */
    internal fun muxForTest(frames: List<List<Pair<String, ByteArray>>>, frameMs: Int): ByteArray =
        mux(frames.map { frame -> frame.map { (type, bytes) -> Chunk(type, bytes) } }, frameMs)

    private fun mux(frames: List<List<Chunk>>, frameMs: Int): ByteArray {
        require(frames.isNotEmpty()); val imageChunks = frames.map { list -> list.filter { it.type in setOf("VP8 ", "VP8L", "ALPH") } }
        val alpha = imageChunks.any { chunks -> chunks.any { it.type == "ALPH" } || chunks.any { it.type == "VP8L" && (it.bytes.getOrNull(4)?.toInt()?.and(0x10) ?: 0) != 0 } }
        val body = ByteArrayOutputStream()
        val flags = 0x02 or if (alpha) 0x10 else 0
        val vp8x = byteArrayOf(flags.toByte(),0,0,0,0,0,0,0,0,0).also {
            val w = 511; val h = 511
            it[4] = w.toByte(); it[5] = (w ushr 8).toByte(); it[6] = (w ushr 16).toByte()
            it[7] = h.toByte(); it[8] = (h ushr 8).toByte(); it[9] = (h ushr 16).toByte()
        }
        chunk(body,"VP8X", vp8x)
        chunk(body,"ANIM", byteArrayOf(0,0,0,0,0,0))
        imageChunks.forEachIndexed { index, chunks ->
            val payload = ByteArrayOutputStream(); chunks.forEach { chunk(payload,it.type,it.bytes) }
            val header = byteArrayOf(0,0,0, 0,0,0, 255.toByte(),1,0, 255.toByte(),1,0, frameMs.toByte(),(frameMs ushr 8).toByte(),(frameMs ushr 16).toByte(), 0)
            chunk(body,"ANMF", header + payload.toByteArray())
        }
        val contents = body.toByteArray(); val out = ByteArrayOutputStream(); out.write("RIFF".toByteArray()); writeInt(out, contents.size + 4); out.write("WEBP".toByteArray()); out.write(contents); return out.toByteArray()
    }
    private fun chunk(out: ByteArrayOutputStream,type:String,bytes:ByteArray) { out.write(type.toByteArray()); writeInt(out,bytes.size); out.write(bytes); if (bytes.size and 1 == 1) out.write(0) }
    private fun writeInt(out: ByteArrayOutputStream,n:Int) { out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()) }
    private fun webpFormat() = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
}

class StickerPackRepository(private val context: Context, private val db: ReelKitDatabase) {
    val packs get() = db.stickerDao().packs()
    fun items(id: String) = db.stickerDao().items(id)
    suspend fun create(name: String, publisher: String): StickerPackEntity {
        val id = "reelkit_${System.currentTimeMillis()}"; val folder = File(context.filesDir,"stickers/$id").apply { mkdirs() }
        val tray = File(folder,"tray.webp"); Bitmap.createBitmap(96,96,Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF6C5CE7.toInt()); FileOutputStream(tray).use { compress(if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP,80,it) }; recycle() }
        return StickerPackEntity(id,name,publisher,tray.absolutePath).also { db.stickerDao().savePack(it) }
    }
    suspend fun add(id:String, source:File, emoji:String="😀", trayImage:File?=null) {
        val folder=File(context.filesDir,"stickers/$id").canonicalFile; folder.mkdirs(); val target=File(folder,source.name).canonicalFile
        require(target.parentFile==folder && source.extension.equals("webp",true)); source.copyTo(target,true)
        trayImage?.copyTo(File(folder,"tray.webp"),true)
        require(db.stickerDao().items(id).first().size < 30) { "Sticker packs can contain at most 30 stickers" }
        db.stickerDao().addSticker(StickerItemEntity(packIdentifier=id,uriString=target.absolutePath,emoji=emoji))
    }
    suspend fun padToThree(id:String) {
        val current=db.stickerDao().items(id).first(); var n=current.count()
        while(n<3) { val file=File(context.cacheDir,"starter_${n}.webp"); val bitmap=Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888).apply { eraseColor(intArrayOf(0xFFFF6B6B.toInt(),0xFF48DBFB.toInt(),0xFF1DD1A1.toInt())[n%3]) }; FileOutputStream(file).use { bitmap.compress(if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP,75,it) }; bitmap.recycle(); add(id,file); file.delete(); n++ }
    }
    fun addToWhatsApp(activity: android.app.Activity, pack: StickerPackEntity): String? {
        val packages=listOf("com.whatsapp","com.whatsapp.w4b").filter { try { activity.packageManager.getPackageInfo(it,0); true } catch (_:PackageManager.NameNotFoundException) { false } }
        if(packages.isEmpty()) return context.getString(com.reelkit.app.R.string.whatsapp_missing)
        val intent=Intent("com.whatsapp.intent.action.ENABLE_STICKER_PACK").setPackage(packages.first()).putExtra("sticker_pack_id",pack.identifier).putExtra("sticker_pack_authority","${BuildConfig.APPLICATION_ID}.stickercontentprovider").putExtra("sticker_pack_name",pack.name)
        return try { activity.startActivityForResult(intent, 210); null } catch (_:Exception) { context.getString(com.reelkit.app.R.string.whatsapp_open_failed) }
    }
}

class StickerMakerEngine(private val repository: StickerPackRepository) {
    suspend fun generate(id:String, result:AnimatedWebPEncoder.Result) = repository.add(id,result.sticker)
}


