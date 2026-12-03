package com.reelkit.app.whatsapp.voice

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.view.Surface
import com.reelkit.app.tools.AudioTranscoder
import com.reelkit.app.tools.Media3Export
import java.io.File
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object VoiceToolsEngine {
    suspend fun convertBatch(context: Context, uris: List<Uri>, outputDir: File, mp3: Boolean): List<File> = withContext(Dispatchers.IO) {
        outputDir.mkdirs()
        uris.mapIndexed { index, uri ->
            val retriever = MediaMetadataRetriever()
            val duration = try { retriever.setDataSource(context, uri); (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1L).coerceAtLeast(1L) } finally { retriever.release() }
            val output = File(outputDir, "voice_${System.currentTimeMillis()}_$index.${if (mp3) "mp3" else "m4a"}")
            if (mp3) AudioTranscoder.transcodeToMp3OrM4a(context, uri, output, 0L, duration) else AudioTranscoder.transcodeToM4a(context, uri, output, 0L, duration)
        }
    }
    suspend fun convert(context: Context, uri: Uri, output: File, mp3: Boolean): File {
        val retriever=MediaMetadataRetriever(); val duration=try { retriever.setDataSource(context,uri); (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1L).coerceAtLeast(1) } finally { retriever.release() }
        return if(mp3) AudioTranscoder.transcodeToMp3OrM4a(context,uri,output,0,duration) else AudioTranscoder.transcodeToM4a(context,uri,output,0,duration)
    }
    suspend fun merge(context: Context, uris: List<Uri>, output: File): File = withContext(Dispatchers.Main.immediate) {
        require(uris.size >= 2)
        kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            val items=uris.map { androidx.media3.transformer.EditedMediaItem.Builder(androidx.media3.common.MediaItem.fromUri(it)).setRemoveVideo(true).build() }
            val sequence=androidx.media3.transformer.EditedMediaItemSequence.Builder(items).build(); val main=android.os.Looper.getMainLooper()
            val transformer=androidx.media3.transformer.Transformer.Builder(context).setLooper(main).addListener(object:androidx.media3.transformer.Transformer.Listener {
                override fun onCompleted(c:androidx.media3.transformer.Composition,r:androidx.media3.transformer.ExportResult){if(continuation.isActive)continuation.resume(output)}
                override fun onError(c:androidx.media3.transformer.Composition,r:androidx.media3.transformer.ExportResult,e:androidx.media3.transformer.ExportException){if(continuation.isActive)continuation.resumeWith(Result.failure(e))}
            }).build()
            continuation.invokeOnCancellation { transformer.cancel(); output.delete() }; transformer.start(androidx.media3.transformer.Composition.Builder(sequence).build(),output.absolutePath)
        }
    }
    fun extractWaveform(context:Context,uri:Uri,bars:Int=60)=AudioTranscoder.extractPcmWaveform(context,uri,bars)
}

object AudiogramRenderer {
    val themes = listOf("Obsidian Coral","Electric Violet","Emerald Wave","Sunset Gold","Ocean Cyan")
    fun waveform(context:Context,uri:Uri,bars:Int=60)=AudioTranscoder.extractPcmWaveform(context,uri,bars)
    suspend fun render(context: Context, uri: Uri, output: File, square: Boolean = false, theme: Int = 0, title: String = "ReelKit"): File = withContext(Dispatchers.Default) {
        val retriever=MediaMetadataRetriever(); retriever.setDataSource(context,uri); val duration=(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1_000L).coerceAtLeast(1L); retriever.release()
        val width=720; val height=if(square)720 else 1280; val fps=24; val frameCount=(duration*fps/1000).toInt().coerceAtLeast(1); val bars=AudioTranscoder.extractPcmWaveform(context,uri,72)
        val format=MediaFormat.createVideoFormat("video/avc",width,height).apply { setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface); setInteger(MediaFormat.KEY_BIT_RATE,2_000_000); setInteger(MediaFormat.KEY_FRAME_RATE,fps); setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1) }
        val video=File(context.cacheDir,"audiogram_video_${System.nanoTime()}.mp4"); val codec=MediaCodec.createEncoderByType("video/avc"); codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE); val surface=codec.createInputSurface(); codec.start(); val muxer=MediaMuxer(video.absolutePath,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4); var track=-1; var started=false; val info=MediaCodec.BufferInfo(); val colors=arrayOf(intArrayOf(0xFF10121A.toInt(),0xFFFF6B6B.toInt()),intArrayOf(0xFF17132F.toInt(),0xFF8C7CFF.toInt()),intArrayOf(0xFF092B27.toInt(),0xFF1DD1A1.toInt()),intArrayOf(0xFF38210D.toInt(),0xFFFFC857.toInt()),intArrayOf(0xFF08283D.toInt(),0xFF48DBFB.toInt()))[theme.coerceIn(0,4)]
        fun drain(end:Boolean=false){ while(true){ val ix=codec.dequeueOutputBuffer(info,0); if(ix==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){track=muxer.addTrack(codec.outputFormat);muxer.start();started=true}else if(ix>=0){codec.getOutputBuffer(ix)?.let { if(info.size>0&&started){it.position(info.offset);it.limit(info.offset+info.size);muxer.writeSampleData(track,it,info)} };codec.releaseOutputBuffer(ix,false);if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0)break}else if(!end)break } }
        for(i in 0 until frameCount){ val canvas=surface.lockCanvas(null); val t=i.toFloat()/frameCount; canvas.drawRect(0f,0f,width.toFloat(),height.toFloat(),Paint().apply{shader=LinearGradient(0f,0f,width.toFloat(),height.toFloat(),colors[0],colors[1],Shader.TileMode.CLAMP)}); val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=0xEEFFFFFF.toInt();strokeWidth=6f}; val base=height*.55f; bars.forEachIndexed { b,amp -> val x=40f+b*(width-80f)/bars.size; val pulse=(.55f+.45f*sin(t*6.28+b*.3f)).toFloat(); val h=amp*height*.18f*pulse; canvas.drawLine(x,base-h,x,base+h,paint); canvas.drawLine(width-x,base-h,width-x,base+h,paint) }; canvas.drawText(title,40f,80f,Paint(Paint.ANTI_ALIAS_FLAG).apply{color=-1;textSize=34f}); canvas.drawText("${(i*1000/fps)/60000}:${((i*1000/fps)/1000%60).toString().padStart(2,'0')} / ${(duration/60000)}:${((duration/1000)%60).toString().padStart(2,'0')}",40f,height-40f,Paint(Paint.ANTI_ALIAS_FLAG).apply{color=0xCCFFFFFF.toInt();textSize=24f}); surface.unlockCanvasAndPost(canvas); Thread.sleep(1000L/fps); drain() }
        codec.signalEndOfInputStream(); drain(true); codec.stop(); codec.release(); surface.release(); if(started)muxer.stop(); muxer.release(); return@withContext Media3Export.replaceAudio(context,Uri.fromFile(video),uri,duration,output)
    }
}


