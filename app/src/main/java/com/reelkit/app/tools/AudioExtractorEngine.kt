package com.reelkit.app.tools

import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.media.SavedMediaKind
import java.io.File

object AudioExtractorEngine {
    suspend fun extract(
        context: Context,
        uri: Uri,
        output: File,
        startMs: Long,
        endMs: Long,
        preferMp3: Boolean = false,
    ): File = if (preferMp3) {
        AudioTranscoder.transcodeToMp3OrM4a(context, uri, output, startMs, endMs)
    } else {
        AudioTranscoder.transcodeToM4a(context, uri, output, startMs, endMs)
    }
}

enum class RingtoneResult { SET, PERMISSION_REQUIRED, OEM_REJECTED }
object RingtoneHelper {
    fun requestWriteSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= 23 && !Settings.System.canWrite(context)) {
            val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    suspend fun saveAndSet(context: Context, file: File): RingtoneResult {
        if (Build.VERSION.SDK_INT >= 23 && !Settings.System.canWrite(context)) { requestWriteSettings(context); return RingtoneResult.PERMISSION_REQUIRED }
        return try {
            val uri = MediaStoreSaver.save(context, file, SavedMediaKind.RINGTONE, "audio-extractor")
            RingtoneManager.setActualDefaultRingtoneUri(context, RingtoneManager.TYPE_RINGTONE, uri)
            RingtoneResult.SET
        } catch (_: Exception) { RingtoneResult.OEM_REJECTED }
    }
}
