package com.reelkit.app.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import kotlinx.coroutines.flow.first

class WhatsAppStickerContentProvider : ContentProvider() {
    private val authority get() = "${context?.packageName}.stickercontentprovider"
    private fun packsDir() = File(context!!.filesDir, "stickers").canonicalFile
    private fun pack(id: String): File? {
        if (!id.matches(Regex("[A-Za-z0-9_-]{1,100}"))) return null
        return File(packsDir(), id).canonicalFile.takeIf { it.parentFile == packsDir() && it.isDirectory }
    }
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val db = (context!!.applicationContext as com.reelkit.app.ReelKitApplication).container.database
        val columns = when (uri.pathSegments.firstOrNull()) {
            "metadata" -> arrayOf("sticker_pack_identifier", "sticker_pack_name", "sticker_pack_publisher", "sticker_pack_icon", "android_play_store_link", "ios_app_store_link", "image_data_version", "avoid_cache", "animated_sticker_pack")
            "stickers" -> arrayOf("sticker_file_name", "sticker_emoji")
            else -> emptyArray()
        }
        val cursor = MatrixCursor(columns)
        val allPacks = kotlinx.coroutines.runBlocking { db.stickerDao().packs().first() }
        if (uri.pathSegments.firstOrNull() == "metadata") {
            val requested = uri.pathSegments.getOrNull(1)
            allPacks.filter { requested == null || it.identifier == requested }.forEach { p ->
                cursor.addRow(arrayOf(p.identifier,p.name,p.publisher,File(p.trayImageUri).name,"","","1",0,1))
            }
        } else if (uri.pathSegments.firstOrNull() == "stickers") {
            val requested = uri.pathSegments.getOrNull(1)
            if (requested != null && pack(requested) != null) kotlinx.coroutines.runBlocking { db.stickerDao().items(requested).first() }.forEach { item ->
                val file=File(item.uriString).canonicalFile
                if(file.parentFile==pack(requested)) cursor.addRow(arrayOf(file.name,item.emoji))
            }
        }
        return cursor
    }
    override fun getType(uri: Uri) = when (uri.pathSegments.firstOrNull()) { "metadata" -> "vnd.android.cursor.dir/vnd.reelkit.sticker-pack"; "stickers" -> "vnd.android.cursor.dir/vnd.reelkit.sticker"; else -> null }
    override fun openAssetFile(uri: Uri, mode: String): android.content.res.AssetFileDescriptor? = android.content.res.AssetFileDescriptor(openFile(uri, mode), 0, -1)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(mode == "r") { "Read only" }
        require(uri.pathSegments.firstOrNull() == "stickers_asset" && uri.pathSegments.size == 3) { "Unknown sticker asset" }
        val folder=pack(uri.pathSegments[1]) ?: throw java.io.FileNotFoundException("Pack not found")
        val name=uri.pathSegments[2]
        require(name.matches(Regex("[A-Za-z0-9_.-]{1,120}")) && name != "." && name != "..") { "Invalid file name" }
        val file=File(folder,name).canonicalFile
        if(file.parentFile != folder || !file.isFile) throw java.io.FileNotFoundException("Sticker not found")
        return ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}





