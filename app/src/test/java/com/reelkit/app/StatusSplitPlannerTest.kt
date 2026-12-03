package com.reelkit.app

import com.reelkit.app.tools.*
import org.junit.Assert.*
import org.junit.Test

class StatusSplitPlannerTest {
    @Test fun emptyAndInvalidChunk() {
        listOf(0L, -5L).forEach { assertTrue(StatusSplitPlanner.planSegments(it, 30_000).isEmpty()) }
        listOf(0L, -1L).forEach { assertTrue(StatusSplitPlanner.planSegments(65_000, it).isEmpty()) }
    }
    @Test fun singleAndAbsorbedTail() {
        listOf(12_000L, 30_000L, 30_500L, 30_800L).forEach {
            assertEquals(listOf(SegmentRange(0, it)), StatusSplitPlanner.planSegments(it, 30_000))
        }
        assertEquals(2, StatusSplitPlanner.planSegments(30_801, 30_000).size)
    }
    @Test fun contiguousCoverage() {
        listOf(65_000L to 30_000L, 125_000L to 60_000L).forEach { (duration, chunk) ->
            val ranges = StatusSplitPlanner.planSegments(duration, chunk)
            assertEquals(3, ranges.size)
            assertEquals(0L, ranges.first().startMs)
            assertEquals(duration, ranges.last().endMs)
            assertEquals(duration, ranges.sumOf { it.durationMs })
            ranges.forEach { assertTrue(it.durationMs > 0) }
            ranges.zipWithNext().forEach { (a, b) -> assertEquals(a.endMs, b.startMs) }
        }
        assertEquals(listOf(SegmentRange(0, 30_000), SegmentRange(30_000, 60_000), SegmentRange(60_000, 65_000)), StatusSplitPlanner.planSegments(65_000, 30_000))
    }
}
