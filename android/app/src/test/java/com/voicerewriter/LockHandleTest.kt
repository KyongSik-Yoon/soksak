package com.voicerewriter

import com.voicerewriter.DictationStatus.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockHandleTest {
    private fun show(
        locked: Boolean = true,
        unlocked: Boolean = false,
        interactive: Boolean = true,
        wanted: Boolean = true,
        phase: Phase = Phase.IDLE,
    ) = LockHandle.shouldShow(locked, unlocked, interactive, wanted, phase)

    @Test fun showsOnTheLockScreenWhenWanted() {
        assertTrue(show())
        // A result on screen is the end of a take: the tab comes back for the next one.
        assertTrue(show(phase = Phase.TO_PC))
    }

    @Test fun neverWhenUnlockedOrNotWanted() {
        assertFalse(show(locked = false))
        assertFalse(show(wanted = false))
    }

    @Test fun hiddenWhenScreenOffOrAod() {
        assertFalse(show(interactive = false))
    }

    @Test fun anUnlockWinsOverAKeyguardStillReadingLocked() {
        assertFalse(show(locked = true, unlocked = true))
    }

    @Test fun hiddenDuringATake() {
        assertFalse(show(phase = Phase.LISTENING))
        assertFalse(show(phase = Phase.WORKING))
    }

    @Test fun zigzagCoversFullRangeSymmetrically() {
        assertEquals(0, LockHandle.shiftSlot(0L))
        assertEquals(LockHandle.SHIFT_MAX_SLOT, LockHandle.shiftSlot(LockHandle.SHIFT_MAX_SLOT.toLong()))
        assertEquals(0, LockHandle.shiftSlot((LockHandle.SHIFT_MAX_SLOT * 2).toLong()))
        assertEquals(-LockHandle.SHIFT_MAX_SLOT, LockHandle.shiftSlot((LockHandle.SHIFT_MAX_SLOT * 3).toLong()))
        assertEquals(0, LockHandle.shiftSlot(LockHandle.SHIFT_PERIOD_MIN.toLong()))

        val cycle = (0L until LockHandle.SHIFT_PERIOD_MIN).map { LockHandle.shiftSlot(it) }
        assertEquals((-LockHandle.SHIFT_MAX_SLOT..LockHandle.SHIFT_MAX_SLOT).toList(), cycle.distinct().sorted())
        assertEquals(0, cycle.sum())
    }

    @Test fun movesOneStepEveryMinuteSmoothly() {
        val base = 29_930_000L // realistic epoch minute (~2026)
        for (m in base until base + LockHandle.SHIFT_PERIOD_MIN * 2) {
            val d = kotlin.math.abs(LockHandle.shiftSlot(m + 1) - LockHandle.shiftSlot(m))
            assertEquals("minute $m moved $d", 1, d)
        }
    }

    @Test fun tabWidthCreepsOneDpPerMinuteWithinTheTouchWindow() {
        val base = 29_930_000L
        val widths = (base until base + 8).map { BubbleView.tabGrowDp(it) }
        assertEquals(listOf(0f, 1f, 2f), widths.distinct().sorted())
        widths.zipWithNext().forEach { (a, b) -> assertEquals(1f, kotlin.math.abs(b - a), 0f) }
        assertEquals(0f, BubbleView.tabGrowDp(-4L), 0f)
        assert(BubbleView.TUCKED_TAB_DP + 2f <= BubbleView.TUCKED_W_DP)
    }

    @Test fun shiftStaysOnTheScreen() {
        assertEquals(500 + 3 * 40, LockHandle.shiftedY(500, 3, 40, 200, 2000))
        assertEquals(0, LockHandle.shiftedY(50, -16, 40, 200, 2000))
        assertEquals(1800, LockHandle.shiftedY(1750, 16, 40, 200, 2000))
    }
}
