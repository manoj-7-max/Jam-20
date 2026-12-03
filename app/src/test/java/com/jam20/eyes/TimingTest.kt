package com.jam20.eyes

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class TimingTest {
    @Test fun lockAndResumeRetainActiveTime() {
        val first = accumulate(0, 0, 10 * MINUTE, true, false)
        val locked = accumulate(first, 10 * MINUTE, 50 * MINUTE, false, false)
        val resumed = accumulate(locked, 50 * MINUTE, 60 * MINUTE, true, false)
        assertEquals(10 * MINUTE, locked)
        assertEquals(20 * MINUTE, resumed)
        assertEquals(Threshold.BREAK, threshold(resumed, 19 * MINUTE, 20 * MINUTE, false))
    }

    @Test fun warningFiresOnceAndBreakUsesActiveTime() {
        assertEquals(Threshold.NONE, threshold(19 * MINUTE - 1, 19 * MINUTE, 20 * MINUTE, false))
        assertEquals(Threshold.WARNING, threshold(19 * MINUTE, 19 * MINUTE, 20 * MINUTE, false))
        assertEquals(Threshold.NONE, threshold(19 * MINUTE, 19 * MINUTE, 20 * MINUTE, true))
        assertEquals(Threshold.BREAK, threshold(20 * MINUTE, 19 * MINUTE, 20 * MINUTE, true))
        assertEquals(20 * MINUTE, accumulate(20 * MINUTE, 0, 20 * SECOND, true, true))
    }

    @Test fun countdownShowsTwentyThroughOne() {
        assertEquals((20L downTo 1L).toList(), (0L..19).map { displayedSeconds((20 - it) * SECOND) })
        assertEquals(1L, displayedSeconds(1))
        assertEquals(0L, displayedSeconds(0))
    }

    @Test fun reportsClipSessionsAtLocalMidnightAndHandleDaylightSaving() {
        val zone = ZoneId.of("America/New_York")
        val spring = LocalDate.of(2026, 3, 8).range(zone)
        val fall = LocalDate.of(2026, 11, 1).range(zone)
        assertEquals(23 * 60 * MINUTE, spring.end - spring.start)
        assertEquals(25 * 60 * MINUTE, fall.end - fall.start)
        assertEquals(10 * MINUTE, overlap(spring.start - MINUTE, spring.start + 10 * MINUTE, spring.start, spring.end))
        assertEquals(0L, overlap(spring.end, spring.end + MINUTE, spring.start, spring.end))
    }
}
