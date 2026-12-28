package br.com.tchello.pace

import java.time.Instant
import java.time.format.DateTimeFormatter
import org.junit.Assert.*
import org.junit.Test

/** Synthetic Unix readings only. No store, account, clock or provider needed. */
class CalendarCoverageTest {
    private val day = 20_000L
    private val start = Screen.start(day)
    private val end = Screen.start(day + 1)
    private val reset = end + Pace.DAY
    private fun clock(at: Long) = Instant.ofEpochSecond(at).atOffset(Pace.REPORT_OFFSET)
        .format(DateTimeFormatter.ofPattern("HH:mm"))

    @Test fun currentThroughLastReadingNotThroughMidnight() {
        val p = Pace()
        for (t in start..start + 3300 step 300L) p.add(t, 7.0, reset)
        val fresh = Screen.Day(p, day, p.t + 900)
        assertTrue(fresh.ongoing) // clock hour changed; the last sample is still fresh
        assertEquals("Em andamento · até 00:55", fresh.note(time = ::clock))
        assertEquals(0.0, fresh.total, 0.0)
        val stale = Screen.Day(p, day, p.t + 901)
        assertFalse(stale.ongoing)
        assertEquals(Pace.Cause.LATE, stale.issue?.cause)
        assertEquals(Pace.Cause.END, Screen.Day(p, day, end).issue?.cause)
        // Same distinction for the interval-count fallback, independent of plan data.
        assertNull(fresh.boundary(start, p.t))
        assertEquals(Pace.Cause.LATE, stale.boundary(start, p.t)?.cause)
        assertEquals(Pace.Cause.START, fresh.boundary(start + 300, p.t)?.cause)
        val lateStart = Pace()
        lateStart.add(start + 300, 80.0, reset)
        lateStart.add(start + 600, 81.0, reset)
        assertEquals(Pace.Cause.START, Screen.Day(lateStart, day, lateStart.t).issue?.cause)
    }

    @Test fun measuredEndpointsOnlyRecoverTheCalendar() {
        for (elapsed in listOf(901L, 1200L, 1500L)) {
            val p = Pace()
            p.add(start, 10.0, reset)
            p.add(start + 300, 11.0, reset)
            p.add(start + 300 + elapsed, 14.0, reset)
            p.add(start + 600 + elapsed, 15.0, reset)
            assertEquals(4, p.used.size)
            assertEquals(2.0, p.observed(start / Pace.HOUR), 0.0)
            for (t in p.t + 300 until end step 300L) p.add(t, 15.0, reset)
            p.add(end, 15.0, reset)
            val d = Screen.Day(p, day, end)
            assertEquals(5.0, d.total, 0.0)
            assertEquals(24, d.complete)
            assertNull(d.issue)
            assertTrue(p.sum(start / Pace.HOUR, 1).isNaN())
            assertTrue(p.span(start, start + Pace.HOUR).isNaN())
            assertTrue(start + 300 + elapsed in p.breaks)
        }
        val idle = Pace()
        idle.add(start, 16.0, reset)
        idle.add(start + 1200, 16.0, reset)
        assertEquals(0, Screen.Day(idle, day, start + 1199).count)
        val observed = Screen.Day(idle, day, idle.t)
        assertEquals(1, observed.count)
        assertEquals(0.0, observed.total, 0.0)
        assertTrue(idle.observed(start / Pace.HOUR).isNaN())
    }

    @Test fun noRecoveryOutsideTheSameUncensoredHour() {
        fun checkGap(from: Long, elapsed: Long, used: Double = 19.0, r: Long = reset, next: Long = r) {
            val p = Pace()
            for (t in start..from step 300L) p.add(t, 12.0, r)
            p.add(from + elapsed, used, next)
            val d = Screen.Day(p, day, p.t)
            assertEquals(0.0, d.total, 0.0)
            assertEquals(Pace.Cause.GAP, d.issue?.cause)
            assertFalse(d.ongoing)
            assertTrue(p.span(from, p.t).isNaN())
        }
        checkGap(start + 300, 1501)
        checkGap(start + 2400, 1200) // closes exactly on the hour
        checkGap(start + 3000, 1200)
        checkGap(start + 300, 1200, used = 100.0)
        checkGap(start + 300, 1200, used = 11.0)
        checkGap(start + 300, 1200, next = reset + 1)
        checkGap(start + 300, 1200, r = start + 1500)
        val p = Pace()
        for (t in start..end - 600 step 300L) p.add(t, 2.0, reset)
        p.add(end + 600, 6.0, reset)
        p.add(end + 900, 7.0, reset)
        val before = Screen.Day(p, day, p.t)
        val after = Screen.Day(p, day + 1, p.t)
        assertEquals("Parcial · sem leituras de 23:50 a 24:00", before.note(time = ::clock))
        assertEquals("Parcial · sem leituras de 00:00 a 00:10", after.note(time = ::clock))
        assertEquals(1.0, after.total, 0.0)
    }

    @Test fun observedCapIsNotAZeroDemandForecastOrAnUnseenClose() {
        val p = Pace()
        p.add(start, 99.0, reset)
        for (t in start + 300..start + 7200 step 300L) p.add(t, 100.0, reset)
        p.add(start + 7500, 0.0, reset + Pace.DAY)
        p.add(start + 7800, 2.0, reset + Pace.DAY)
        val d = Screen.Day(p, day, p.t)
        assertTrue(d.ongoing)
        assertEquals(2, d.complete)
        assertEquals(3.0, d.total, 0.0)
        assertTrue(p.observed(start / Pace.HOUR + 1).isNaN())
        assertTrue(p.span(start + 300, start + 600).isNaN())
        assertTrue(p.span(start + 7200, p.t).isNaN())
        val plateau = Pace()
        for (t in start..start + 3600 step 300L) plateau.add(t, 100.0, reset)
        val capped = Screen.Day(plateau, day, plateau.t)
        assertTrue(capped.ongoing)
        assertEquals("Limite atingido", capped.plateau)
        assertEquals(0, capped.count) // no zero-valued tile without a measurable pair
        fun cut(used: Double, next: Long): Pace.Cause? {
            val q = Pace()
            q.add(start, 48.0, reset)
            q.add(start + 300, 49.0, reset)
            q.add(start + 600, used, next)
            q.add(start + 900, used + 2, next)
            val partial = Screen.Day(q, day, q.t)
            assertEquals(3.0, partial.total, 0.0)
            if (partial.renewal != null) {
                assertNull(partial.issue)
                assertTrue(partial.ongoing)
                return partial.renewal.cause
            }
            assertFalse(partial.ongoing)
            return partial.issue?.cause
        }
        assertEquals(Pace.Cause.RENEWAL, cut(0.0, reset + Pace.DAY))
        assertEquals(Pace.Cause.RESTART, cut(0.0, reset))
        assertEquals(Pace.Cause.CORRECTION, cut(48.0, reset))
        assertEquals(Pace.Cause.DEADLINE, cut(51.0, reset + 1))
    }

    @Test fun rollingWeeklyDeadlineAtZeroCoversButDoesNotMeasureAnHour() {
        val p = Pace()
        p.add(start - 300, 100.0, start)
        for (t in start until start + Pace.HOUR step 300L) p.add(t, 0.0, t + Pace.WEEK - 1)
        val fixed = start + Pace.HOUR + Pace.WEEK - 26
        p.add(start + Pace.HOUR, 0.0, fixed)
        val held = Screen.Day(p, day, p.t)
        assertEquals(1, held.complete)
        assertNull(held.issue)
        assertTrue(held.ongoing)
        assertEquals("Saldo · 100%", held.plateau)
        assertEquals(0, held.count)
        assertTrue(p.hourly.isEmpty())
        assertTrue(p.sum(start / Pace.HOUR, 1).isNaN())
        assertTrue(p.span(start, p.t).isNaN())
        p.add(start + 3900, 1.0, fixed)
        val d = Screen.Day(p, day, p.t)
        assertTrue(d.ongoing)
        assertEquals(1.0, d.total, 0.0)

        fun cause(dt: Long, before: Long, after: Long, u: Double = 0.0): Pace.Cause? {
            val q = Pace()
            q.add(start, 0.0, start + before)
            q.add(start + dt, u, start + dt + after)
            return Screen.Day(q, day, q.t).issue?.cause
        }
        val w = Pace.WEEK
        assertNull(cause(450, w - 1, w - 450))
        assertNull(cause(300, w, w))
        assertEquals(Pace.Cause.DEADLINE, cause(451, w, w))
        assertEquals(Pace.Cause.DEADLINE, cause(300, w - 2, w))
        assertEquals(Pace.Cause.DEADLINE, cause(300, w, w + 1))
        assertEquals(Pace.Cause.DEADLINE, cause(300, w, w - 301))
        assertEquals(Pace.Cause.DEADLINE, cause(300, w, w, 1.0))
    }

    @Test fun firstPositiveReadingNeedsAnObservedZeroAndAConfirmedRoll() {
        val p = Pace()
        p.add(start, 48.0, reset)
        p.add(start + 300, 49.0, reset)
        p.add(start + 600, 0.0, start + 600 + Pace.WEEK)
        p.add(start + 900, 3.0, start + 840 + Pace.WEEK)
        val d = Screen.Day(p, day, p.t)
        assertNull(d.issue)
        assertNotNull(d.renewal)
        assertEquals(4.0, d.total, 0.0)
        assertEquals(1.0, Screen.Day(p, day, p.t - 1).total, 0.0)
        assertEquals(1.0, p.observed(start / Pace.HOUR), 0.0)
        assertTrue(p.span(start + 600, p.t).isNaN())
        assertEquals(Pace.Cause.LATE, Screen.Day(p, day, p.t + 901).issue?.cause)
        assertEquals(Pace.Cause.END, Screen.Day(p, day, end).issue?.cause)
        p.add(start + 3000, 9.0, p.reset)
        val mixed = Screen.Day(p, day, p.t)
        assertEquals(Pace.Cause.GAP, mixed.issue?.cause)
        assertTrue(mixed.note(time = ::clock)!!.contains("Renovação sem fechamento"))
        assertEquals(4.0, mixed.total, 0.0)

        val q = Pace()
        q.add(start, 48.0, reset)
        q.add(start + 300, 49.0, reset)
        q.add(start + 600, 3.0, start + 550 + Pace.WEEK)
        q.add(start + 900, 4.0, q.reset)
        val baseline = Screen.Day(q, day, q.t)
        assertNotNull(baseline.renewal)
        assertEquals(2.0, baseline.total, 0.0) // no zero seen: do not add the first 3%
    }

    @Test fun laterSamplesCannotLeakIntoTheVisibleHour() {
        val p = Pace()
        p.add(start, 2.0, reset)
        p.add(start + 300, 3.0, reset)
        p.add(start + 600, 21.0, reset)
        p.add(start + 1800, 95.125, reset)
        p.add(start + 2100, 0.0, reset + 1)
        val prefix = Screen.Day(p, day, start + 300)
        assertEquals(1.0, prefix.total, 0.0)
        assertEquals("Em andamento · até 00:05", prefix.note(time = ::clock))
        assertEquals(19.0, Screen.Day(p, day, start + 1799).total, 0.0)
        assertEquals(93.125, Screen.Day(p, day, start + 1800).total, 0.0)
        assertEquals("Em andamento · até 00:35\nRenovação sem fechamento · 00:30–00:35 · mínimo medido",
            Screen.Day(p, day, p.t).note(time = ::clock))
        val expiring = Pace().apply { add(start, 0.0, start + 600); add(start + 300, 1.0, start + 600) }
        assertEquals(Pace.Cause.EXPIRED, Screen.Day(expiring, day, start + 600).issue?.cause)
    }
}
