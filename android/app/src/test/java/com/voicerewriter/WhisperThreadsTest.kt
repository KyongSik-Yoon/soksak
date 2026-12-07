package com.voicerewriter

import com.whispercpp.whisper.WhisperCpuConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WhisperThreadsTest {
    @Test fun aCpuListIsCountedCoreByCore() {
        assertEquals(8, WhisperCpuConfig.countCpus("0-7"))
        assertEquals(4, WhisperCpuConfig.countCpus("0-1,4-5"))
        assertEquals(3, WhisperCpuConfig.countCpus("0, 2 ,7"))
    }

    @Test fun aListThatMakesNoSenseIsNotCounted() {
        assertNull(WhisperCpuConfig.countCpus(""))
        assertNull(WhisperCpuConfig.countCpus("abc"))
        assertNull(WhisperCpuConfig.countCpus("5-2"))
    }

    @Test fun threadsNeverOutnumberTheCoresTheProcessMayUse() {
        // The system-bound recognition service on a Galaxy SM-S948N: 6 threads wanted, 4 cores allowed.
        assertEquals(4, WhisperCpuConfig.capToAllowed(6, "0-1,4-5"))
    }

    @Test fun withEveryCoreAllowedNothingChanges() {
        assertEquals(6, WhisperCpuConfig.capToAllowed(6, "0-7"))
        assertEquals(4, WhisperCpuConfig.capToAllowed(4, "0-7"))
    }

    @Test fun anUnreadableListLeavesTheCountAlone() {
        assertEquals(6, WhisperCpuConfig.capToAllowed(6, null))
        assertEquals(6, WhisperCpuConfig.capToAllowed(6, "garbage"))
    }
}
