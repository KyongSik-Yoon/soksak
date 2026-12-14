package com.voicerewriter

import android.os.Process
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioRecorderAuxLoadTest {

    @Test
    fun `VoxLock 스트림과 보조 VAD·CAM++ 게이트는 병렬로 로드된다`() {
        val executor = Executors.newFixedThreadPool(2)
        try {
            val bothEntered = CountDownLatch(2)
            val ranConcurrently = AtomicBoolean(false)

            val res = AudioRecorder.loadAuxModelsInParallel(
                isolating = true,
                hasMainVad = true,
                needGate = true,
                isCancelled = { false },
                openVoxLock = {
                    bothEntered.countDown()
                    if (bothEntered.await(2, TimeUnit.SECONDS)) ranConcurrently.set(true)
                    "vox"
                },
                closeVoxLock = {},
                openSecondVad = {
                    bothEntered.countDown()
                    if (bothEntered.await(2, TimeUnit.SECONDS)) ranConcurrently.set(true)
                    "vad2"
                },
                releaseSecondVad = {},
                openGateHandle = { "gate" },
                releaseGateHandle = {},
                executor = executor,
            )

            assertTrue("openVoxLock and openSecondVad/openGateHandle should run concurrently", ranConcurrently.get())
            assertEquals("vox", res.voxStream)
            assertEquals("vad2", res.secondVad)
            assertEquals("gate", res.gate)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `VoxLock 로드 실패 시 선로드한 보조 VAD는 해제하고 CAM++ 게이트는 원음 폴백용으로 유지한다`() {
        val vadReleased = AtomicInteger(0)
        val gateReleased = AtomicInteger(0)

        val res = AudioRecorder.loadAuxModelsInParallel(
            isolating = true,
            hasMainVad = true,
            needGate = true,
            isCancelled = { false },
            openVoxLock = { null },
            closeVoxLock = {},
            openSecondVad = { "vad2" },
            releaseSecondVad = { vadReleased.incrementAndGet() },
            openGateHandle = { "gate" },
            releaseGateHandle = { gateReleased.incrementAndGet() },
        )

        assertNull(res.voxStream)
        assertNull(res.secondVad)
        assertEquals("gate", res.gate)
        assertEquals(1, vadReleased.get())
        assertEquals(0, gateReleased.get())
    }

    @Test
    fun `보조 VAD가 없으면 VoxLock은 유지하되 미사용 CAM++ 게이트 참조는 즉시 반납한다`() {
        val voxClosed = AtomicInteger(0)
        val gateReleased = AtomicInteger(0)

        val res = AudioRecorder.loadAuxModelsInParallel(
            isolating = true,
            hasMainVad = true,
            needGate = true,
            isCancelled = { false },
            openVoxLock = { "vox" },
            closeVoxLock = { voxClosed.incrementAndGet() },
            openSecondVad = { null },
            releaseSecondVad = {},
            openGateHandle = { "gate" },
            releaseGateHandle = { gateReleased.incrementAndGet() },
        )

        assertEquals("vox", res.voxStream)
        assertNull(res.secondVad)
        assertNull(res.gate)
        assertEquals(0, voxClosed.get())
        assertEquals(1, gateReleased.get())
    }

    @Test
    fun `병렬 로드 중 어느 한쪽에서 예외가 나면 획득한 모든 리소스를 누수 없이 정리하고 예외를 전파한다`() {
        val voxClosed = AtomicInteger(0)
        val vadReleased = AtomicInteger(0)
        val gateReleased = AtomicInteger(0)

        var thrown: Throwable? = null
        try {
            AudioRecorder.loadAuxModelsInParallel<String, String, String>(
                isolating = true,
                hasMainVad = true,
                needGate = true,
                isCancelled = { false },
                openVoxLock = { "vox" },
                closeVoxLock = { voxClosed.incrementAndGet() },
                openSecondVad = { "vad2" },
                releaseSecondVad = { vadReleased.incrementAndGet() },
                openGateHandle = { throw IllegalStateException("campplus failed") },
                releaseGateHandle = { gateReleased.incrementAndGet() },
            )
        } catch (t: Throwable) {
            thrown = t
        }

        assertTrue(thrown is IllegalStateException)
        assertEquals("campplus failed", thrown?.message)
        assertEquals(1, voxClosed.get())
        assertEquals(1, vadReleased.get())
        assertEquals(0, gateReleased.get())
    }

    @Test
    fun `병렬 로드 도중 취소되면 이미 열린 리소스를 모두 정리하고 빈 결과를 반환한다`() {
        val cancelled = AtomicBoolean(false)
        val voxClosed = AtomicInteger(0)
        val vadReleased = AtomicInteger(0)
        val gateReleased = AtomicInteger(0)

        val res = AudioRecorder.loadAuxModelsInParallel(
            isolating = true,
            hasMainVad = true,
            needGate = true,
            isCancelled = { cancelled.get() },
            openVoxLock = { "vox" },
            closeVoxLock = { voxClosed.incrementAndGet() },
            openSecondVad = { "vad2" },
            releaseSecondVad = { vadReleased.incrementAndGet() },
            openGateHandle = {
                cancelled.set(true)
                "gate"
            },
            releaseGateHandle = { gateReleased.incrementAndGet() },
        )

        assertNull(res.voxStream)
        assertNull(res.secondVad)
        assertNull(res.gate)
        assertEquals(1, voxClosed.get())
        assertEquals(1, vadReleased.get())
        assertEquals(1, gateReleased.get())
    }

    @Test
    fun `캡처 워커 우선순위 설정은 URGENT_AUDIO를 best-effort로 지정한다`() {
        var applied: Int? = null
        assertTrue(AudioRecorder.applyCaptureThreadPriority { applied = it })
        assertEquals(Process.THREAD_PRIORITY_URGENT_AUDIO, applied)
        assertFalse(AudioRecorder.applyCaptureThreadPriority { throw SecurityException("blocked") })
    }
}
