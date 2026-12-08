package com.reelkit.app.service

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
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
import java.util.concurrent.ConcurrentHashMap

sealed interface ProcessingJobState {
    data object Idle : ProcessingJobState
    data class Running(val jobId: String, val title: String, val progressFloat: Float, val stepLabel: String) : ProcessingJobState
    data class Completed(val jobId: String, val summary: String) : ProcessingJobState
    data class Failed(val jobId: String, val errorMessage: String, val cause: Throwable? = null) : ProcessingJobState
    data object Cancelled : ProcessingJobState
}

data class JobArtifacts(
    val jobId: String,
    val sourceUri: String?,
    val outputPaths: List<String>,
    val kindName: String,
    val segmentRangePairs: List<Pair<Long, Long>> = emptyList(),
    val note: String? = null,
)

class ProcessingJobManager(
    context: Context?,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val startServiceAction: ((Context, String) -> Unit)? = null,
    private val stopServiceAction: ((Context) -> Unit)? = null,
) {
    private val appContext = context?.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mutableState = MutableStateFlow<ProcessingJobState>(ProcessingJobState.Idle)
    val state: StateFlow<ProcessingJobState> = mutableState.asStateFlow()
    private val serviceIntent by lazy { Intent(requireNotNull(appContext), MediaProcessingService::class.java) }
    private val stateLock = Any()
    private val runningSourceUris = ConcurrentHashMap<String, String>()
    private val completedArtifacts = ConcurrentHashMap<String, JobArtifacts>()
    @Volatile private var active: Job? = null
    @Volatile private var activeJobId: String? = null
    @Volatile private var activeToolKey: String? = null
    @Volatile private var cleanup: (() -> Unit)? = null

    fun activeJobIdForTool(toolKey: String): String? = synchronized(stateLock) {
        if (active?.isActive == true && activeToolKey == toolKey) activeJobId else null
    }

    fun activeSourceUriForTool(toolKey: String): String? = synchronized(stateLock) {
        if (active?.isActive == true && activeToolKey == toolKey) runningSourceUris[toolKey] else null
    }

    fun saveArtifacts(toolKey: String, artifacts: JobArtifacts) {
        completedArtifacts[toolKey] = artifacts
    }

    fun getArtifacts(toolKey: String): JobArtifacts? = completedArtifacts[toolKey]

    fun clearArtifacts(toolKey: String) {
        completedArtifacts.remove(toolKey)
    }

    fun start(
        title: String,
        cleanupPartial: (() -> Unit)? = null,
        toolKey: String? = null,
        sourceUri: String? = null,
        work: suspend (update: (Float, String) -> Unit) -> String,
    ): String? {
        synchronized(stateLock) {
            if (active?.isActive == true) return null
            val id = UUID.randomUUID().toString()
            cleanup = cleanupPartial
            // Publish Running state BEFORE starting the foreground service so onCreate/onStartCommand observers never see stale Idle/terminal state.
            activeJobId = id
            activeToolKey = toolKey
            if (toolKey != null && sourceUri != null) runningSourceUris[toolKey] = sourceUri
            mutableState.value = ProcessingJobState.Running(id, title, 0f, "")
            try {
                if (startServiceAction != null && appContext != null) {
                    startServiceAction.invoke(appContext, title)
                } else if (startServiceAction != null) {
                    // Unit-test path with null Context
                    @Suppress("UNCHECKED_CAST")
                    (startServiceAction as (Context?, String) -> Unit).invoke(null, title)
                } else if (appContext != null) {
                    ContextCompat.startForegroundService(
                        appContext,
                        Intent(serviceIntent).setAction(MediaProcessingService.ACTION_START).putExtra(MediaProcessingService.EXTRA_TITLE, title),
                    )
                }
            } catch (t: Throwable) {
                runCatching { Log.w("ProcessingJobManager", "Unable to start foreground service for job $title", t) }
                runCatching { cleanup?.invoke() }
                cleanup = null
                activeJobId = null
                activeToolKey?.let { runningSourceUris.remove(it) }
                activeToolKey = null
                mutableState.value = ProcessingJobState.Failed(id, t.message ?: "Foreground service failed to start", t)
                return null
            }
            active = scope.launch {
                try {
                    val result = work { progress, step ->
                        synchronized(stateLock) {
                            val current = mutableState.value
                            if (activeJobId == id && current is ProcessingJobState.Running && current.jobId == id) {
                                mutableState.value = ProcessingJobState.Running(id, title, progress.coerceIn(0f, 1f), step)
                            }
                        }
                    }
                    synchronized(stateLock) {
                        if (activeJobId == id && mutableState.value is ProcessingJobState.Running) {
                            mutableState.value = ProcessingJobState.Completed(id, result)
                            activeJobId = null
                            activeToolKey?.let { runningSourceUris.remove(it) }
                            activeToolKey = null
                        }
                    }
                } catch (c: CancellationException) {
                    runCatching { cleanup?.invoke() }
                    synchronized(stateLock) {
                        if (activeJobId == id) {
                            mutableState.value = ProcessingJobState.Cancelled
                            activeJobId = null
                            activeToolKey?.let { runningSourceUris.remove(it) }
                            activeToolKey = null
                        }
                    }
                    throw c
                } catch (t: Throwable) {
                    runCatching { cleanup?.invoke() }
                    synchronized(stateLock) {
                        if (activeJobId == id && mutableState.value is ProcessingJobState.Running) {
                            mutableState.value = ProcessingJobState.Failed(id, t.message ?: "Processing failed", t)
                            activeJobId = null
                            activeToolKey?.let { runningSourceUris.remove(it) }
                            activeToolKey = null
                        }
                    }
                } finally {
                    cleanup = null
                    runCatching {
                        if (stopServiceAction != null && appContext != null) {
                            stopServiceAction.invoke(appContext)
                        } else if (stopServiceAction != null) {
                            // Unit-test path with null Context, matching startServiceAction above.
                            @Suppress("UNCHECKED_CAST")
                            (stopServiceAction as (Context?) -> Unit).invoke(null)
                        }
                    }
                }
            }
            return id
        }
    }

    suspend fun cancel() {
        val jobToCancel = synchronized(stateLock) { active }
        jobToCancel?.cancelAndJoin()
        synchronized(stateLock) {
            if (active === jobToCancel) {
                active = null
                activeJobId = null
                activeToolKey?.let { runningSourceUris.remove(it) }
                activeToolKey = null
            }
        }
    }
}
