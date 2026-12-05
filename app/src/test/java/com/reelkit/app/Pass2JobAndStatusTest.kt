package com.reelkit.app

import com.reelkit.app.service.JobArtifacts
import com.reelkit.app.service.ProcessingJobManager
import com.reelkit.app.service.ProcessingJobState
import com.reelkit.app.whatsapp.status.resolveNestedStatusRoot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Pass2JobAndStatusTest {
    @Test fun toolSourcesAndArtifactsSurviveAnotherTool() = runTest {
        val manager = ProcessingJobManager(null, StandardTestDispatcher(testScheduler), { _, _ -> }, { _ -> })
        val done = CompletableDeferred<Unit>()
        val first = manager.start("first", toolKey = "a", sourceUri = "content://first") { done.await(); "done" }!!
        assertEquals(first, manager.activeJobIdForTool("a"))
        assertEquals("content://first", manager.activeSourceUriForTool("a"))
        assertNull(manager.activeSourceUriForTool("b"))
        val artifacts = JobArtifacts(first, "content://first", listOf("/output.mp4"), "VIDEO")
        manager.saveArtifacts("a", artifacts)
        done.complete(Unit)
        runCurrent()
        assertNull(manager.activeSourceUriForTool("a"))
        assertNull(manager.activeJobIdForTool("a"))
        val second = manager.start("second", toolKey = "b", sourceUri = "content://second") { "done" }
        assertEquals(second, manager.activeJobIdForTool("b"))
        assertEquals("content://second", manager.activeSourceUriForTool("b"))
        assertEquals(artifacts, manager.getArtifacts("a"))
        runCurrent()
        assertEquals(artifacts, manager.getArtifacts("a"))
        assertNull(manager.activeSourceUriForTool("b"))
    }

    @Test fun sourcesClearOnCancellationAndFailure() = runTest {
        val manager = ProcessingJobManager(null, StandardTestDispatcher(testScheduler), { _, _ -> }, { _ -> })
        manager.start("cancel", toolKey = "a", sourceUri = "content://cancel") { CompletableDeferred<Unit>().await(); "done" }
        runCurrent()
        manager.cancel()
        assertNull(manager.activeSourceUriForTool("a"))
        assertNull(manager.activeJobIdForTool("a"))
        manager.start("fail", toolKey = "a", sourceUri = "content://fail") { error("failed") }
        runCurrent()
        assertTrue(manager.state.value is ProcessingJobState.Failed)
        assertNull(manager.activeSourceUriForTool("a"))
    }

    private data class Dir(val name: String, val children: List<Dir> = emptyList())
    private fun resolve(root: Dir) = resolveNestedStatusRoot(root) { dir, name ->
        dir.children.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }

    @Test fun nestedStatusRootsSupportEveryPickerAncestor() {
        val paths = listOf(listOf(".Statuses"), listOf("Media", ".Statuses"),
            listOf("WhatsApp", "Media", ".Statuses"), listOf("WhatsApp Business", "Media", ".Statuses"),
            listOf("com.whatsapp", "WhatsApp", "Media", ".Statuses"),
            listOf("com.whatsapp.w4b", "WhatsApp Business", "Media", ".Statuses"))
        for (path in paths) {
            val leaf = Dir(".sTATUSES")
            val branch = path.dropLast(1).reversed().fold(leaf) { dir, name -> Dir(name.uppercase(), listOf(dir)) }
            assertSame(leaf, resolve(Dir("root", listOf(branch))))
        }
    }

    @Test fun directStatusesWinAndUnmatchedRootIsRetained() {
        val direct = Dir(".Statuses")
        val root = Dir("root", listOf(Dir("Media", listOf(Dir(".Statuses"))), direct))
        assertSame(direct, resolve(root))
        val empty = Dir("custom")
        assertSame(empty, resolve(empty))
    }
}
