package com.reelkit.app.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

sealed interface ProcessingJobState {
    data object Idle : ProcessingJobState
    data class Running(val jobId: String, val title: String, val progressFloat: Float, val stepLabel: String) : ProcessingJobState
    data class Completed(val jobId: String, val summary: String) : ProcessingJobState
    data class Failed(val jobId: String, val errorMessage: String) : ProcessingJobState
    data object Cancelled : ProcessingJobState
}

class ProcessingJobManager private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow<ProcessingJobState>(ProcessingJobState.Idle)
    val state: StateFlow<ProcessingJobState> = mutableState.asStateFlow()
    private var active: Job? = null
    private var cleanup: (() -> Unit)? = null
    fun start(title: String, cleanupPartial: (() -> Unit)? = null, work: suspend (update: (Float, String) -> Unit) -> String) {
        if (active?.isActive == true) return
        val id = UUID.randomUUID().toString(); cleanup = cleanupPartial
        ContextCompat.startForegroundService(context, Intent(context, MediaProcessingService::class.java).setAction(MediaProcessingService.ACTION_START).putExtra(MediaProcessingService.EXTRA_TITLE, title))
        active = scope.launch {
            mutableState.value = ProcessingJobState.Running(id, title, 0f, "")
            try { val result = work { progress, step -> mutableState.value = ProcessingJobState.Running(id, title, progress.coerceIn(0f, 1f), step) }; mutableState.value = ProcessingJobState.Completed(id, result) }
            catch (_: CancellationException) { cleanup?.invoke(); mutableState.value = ProcessingJobState.Cancelled }
            catch (e: Exception) { cleanup?.invoke(); mutableState.value = ProcessingJobState.Failed(id, e.message ?: "Processing failed") }
            finally { cleanup = null; context.startService(Intent(context, MediaProcessingService::class.java).setAction(MediaProcessingService.ACTION_STOP)) }
        }
    }
    suspend fun cancel() { active?.cancelAndJoin(); active = null }
    fun updateNotificationState(): StateFlow<ProcessingJobState> = state
    companion object {
        @Volatile private var instance: ProcessingJobManager? = null
        fun get(context: Context): ProcessingJobManager = instance ?: synchronized(this) { instance ?: ProcessingJobManager(context.applicationContext).also { instance = it } }
    }
}
