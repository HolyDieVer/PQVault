package org.pqvault.app

import org.junit.Assert.*
import org.junit.Test

class BackgroundAutoLockTest {
    private class Fixture {
        var time = 0L
        var locks = 0
        val timers = mutableListOf<Pair<Long, () -> Unit>>()
        val policy = BackgroundAutoLock({ time }, { delay, action -> timers.add(delay to action) }, { locks++ })
    }
    @Test fun defaultGraceKeepsSessionForThirtySecondsThenLocksOnce() {
        val f = Fixture()
        f.policy.background()
        assertEquals(0, f.locks)
        assertEquals(30_000L, f.timers.single().first)
        f.time = 29_999; f.timers.single().second()
        assertEquals(0, f.locks)
        f.time = 30_000; f.timers.last().second()
        assertEquals(1, f.locks)
        f.timers.first().second()
        assertEquals(1, f.locks)
    }
    @Test fun quickReturnAndOldTimerCannotLockCurrentSessionOrNextGracePeriod() {
        val f = Fixture()
        f.policy.background()
        val old = f.timers.single().second
        f.time = 10_000; f.policy.foreground()
        f.time = 30_000; old()
        assertEquals(0, f.locks)
        f.policy.background(60)
        f.time = 40_000; old()
        assertEquals(0, f.locks)
        f.time = 90_000; f.timers.last().second()
        assertEquals(1, f.locks)
    }
    @Test fun returningAfterSleepLocksBeforeForegroundIsAcceptedEvenWithoutTimerDelivery() {
        val f = Fixture()
        f.policy.background()
        f.time = 120_000 // Timer was suspended while device slept.
        f.policy.foreground()
        assertEquals(1, f.locks)
        f.timers.first().second()
        assertEquals(1, f.locks)
    }
    @Test fun zeroClosesImmediatelyAndManualCancellationInvalidatesQueuedTimers() {
        val f = Fixture()
        f.policy.background(0)
        assertEquals(1, f.locks)
        assertTrue(f.timers.isEmpty())
        f.policy.background(300)
        f.policy.cancel()
        f.time = 300_000; f.timers.last().second()
        assertEquals(1, f.locks)
    }
    @Test fun editedTimeoutIsBoundedAndInvalidStoredValuesUseDefault() {
        assertEquals(0, AutoLockSettings.parseSeconds("0"))
        assertEquals(45, AutoLockSettings.parseSeconds("45"))
        assertEquals(300, AutoLockSettings.parseSeconds("300"))
        for (text in listOf("", "-1", "301", "never", "99999999999999999999")) assertNull(AutoLockSettings.parseSeconds(text))
        val f = Fixture()
        f.policy.background(-1)
        assertEquals(0, f.locks)
        f.time = 30_000; f.timers.single().second()
        assertEquals(1, f.locks)
    }
}
