package app.freebudsfinder.bluetooth

import org.junit.Assert.*
import org.junit.Test

class SignalTrackerTest {
    @Test fun smoothsOutlierAndReportsStrongerSignal() {
        val tracker = SignalTracker(7000)
        repeat(5) { tracker.add(-83, 100L * it) }
        assertEquals(-83, tracker.add(-31, 500)!!.dbm)
        assertEquals(SignalTrend.STEADY, tracker.current(550)!!.trend)
        repeat(5) { tracker.add(-59, 600L + 100 * it) }
        assertTrue(tracker.current(1100)!!.dbm > -72)
        assertEquals(SignalTrend.STRONGER, tracker.current(1100)!!.trend)
    }

    @Test fun expiresOldSamplesAndStartsNewHistoryAfterGap() {
        val tracker = SignalTracker(7000)
        assertNull(tracker.add(-127, 0))
        assertEquals(-70, tracker.add(-70, 10)!!.dbm)
        assertEquals(-70, tracker.add(0, 3000)!!.dbm)
        assertNull(tracker.current(7010))
        val next = tracker.add(-97, 7020)!!
        assertEquals(-97, next.dbm)
        assertEquals(0, next.strength)
        assertEquals(SignalTrend.NEED_SAMPLES, next.trend)
    }

    @Test fun ignoresOutOfOrderMeasurements() {
        val tracker = SignalTracker(20000)
        val first = tracker.add(-78, 2000)
        assertEquals(first, tracker.add(-30, 1000))
        assertEquals(first, tracker.current(3000))
    }
}
