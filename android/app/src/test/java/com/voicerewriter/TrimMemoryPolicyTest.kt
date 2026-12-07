package com.voicerewriter

import android.content.ComponentCallbacks2
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@Suppress("DEPRECATION")
class TrimMemoryPolicyTest {

    @Before
    fun setUp() {
        OnDeviceStt.resetWarmStateForTest()
    }

    @Test
    fun `TRIM_MEMORY_RUNNING_MODERATE에서는 메모리 회수를 시작하지 않는다`() {
        assertFalse(OnDeviceStt.shouldTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertFalse(OnDeviceStt.isAggressiveTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
    }

    @Test
    fun `TRIM_MEMORY_RUNNING_LOW에서는 비공격적 메모리 회수만 수행한다`() {
        assertTrue(OnDeviceStt.shouldTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertFalse(OnDeviceStt.isAggressiveTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
    }

    @Test
    fun `TRIM_MEMORY_RUNNING_CRITICAL에서는 즉시 공격적 메모리 회수를 수행한다`() {
        assertTrue(OnDeviceStt.shouldTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertTrue(OnDeviceStt.isAggressiveTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
    }

    @Test
    fun `TRIM_MEMORY_UI_HIDDEN과 BACKGROUND에서는 활성 모델을 유지하는 비공격적 회수만 수행한다`() {
        assertTrue(OnDeviceStt.shouldTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertFalse(OnDeviceStt.isAggressiveTrimLevel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))

        assertTrue(OnDeviceStt.shouldTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertFalse(OnDeviceStt.isAggressiveTrimLevel(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
    }

    @Test
    fun `TRIM_MEMORY_MODERATE와 COMPLETE에서는 공격적 메모리 회수를 수행한다`() {
        assertTrue(OnDeviceStt.shouldTrimMemory(ComponentCallbacks2.TRIM_MEMORY_MODERATE))
        assertTrue(OnDeviceStt.isAggressiveTrimLevel(ComponentCallbacks2.TRIM_MEMORY_MODERATE))

        assertTrue(OnDeviceStt.shouldTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
        assertTrue(OnDeviceStt.isAggressiveTrimLevel(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
    }

    @Test
    fun `동일 키 백그라운드 예열이 진행 중이면 중복 실행을 막고 완료 후에는 다시 허용한다`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        var runs = 0

        val first = OnDeviceStt.launchWarmDedup("turbo-acft-npu|ko|false", this) {
            runs++
            started.complete(Unit)
            gate.await()
        }
        assertTrue(first)
        started.await()

        val duplicate = OnDeviceStt.launchWarmDedup("turbo-acft-npu|ko|false", this) { runs++ }
        assertFalse(duplicate)

        // 다른 키의 예열은 차단하지 않는다.
        val otherDone = CompletableDeferred<Unit>()
        val other = OnDeviceStt.launchWarmDedup("small-acft|ko|false", this) {
            runs++
            otherDone.complete(Unit)
        }
        assertTrue(other)
        otherDone.await()

        gate.complete(Unit)
        // 첫 예열 코루틴의 finally 정리 완료 대기
        val thirdDone = CompletableDeferred<Unit>()
        var third = false
        repeat(50) {
            if (!third) {
                third = OnDeviceStt.launchWarmDedup("turbo-acft-npu|ko|false", this) {
                    runs++
                    thirdDone.complete(Unit)
                }
                if (!third) kotlinx.coroutines.yield()
            }
        }
        assertTrue(third)
        thirdDone.await()
        assertEquals(3, runs)
    }

    @Test
    fun `예열 키는 모델·정규화된 언어·NPU 진단 플래그를 함께 반영한다`() {
        val a = OnDeviceStt.warmKeyFor(Settings(sttModel = "turbo-acft-npu", sttLanguage = "ko", npuDiagnostics = false))
        val b = OnDeviceStt.warmKeyFor(Settings(sttModel = "turbo-acft-npu", sttLanguage = "ko", npuDiagnostics = true))
        assertFalse(a == b)
    }
}
