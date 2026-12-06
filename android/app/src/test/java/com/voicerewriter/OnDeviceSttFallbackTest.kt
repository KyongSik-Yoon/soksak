package com.voicerewriter

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnDeviceSttFallbackTest {

    @After
    fun tearDown() {
        OnDeviceStt.resetFallbackState()
    }

    @Test
    fun `CPU 폴백 모델 선택은 NPU 모델을 제외하고 엔진 목적에 맞는 CPU 모델을 고른다`() {
        val small = WhisperModelManager.SMALL_ACFT_MODEL
        val turboCpu = WhisperModelManager.TURBO_ACFT_Q4_MODEL
        val turboNpu = WhisperModelManager.TURBO_NPU_MODEL

        // NPU 모델만 있으면 null
        assertNull(OnDeviceStt.pickCpuFallbackModel(preferFast = false) { it == turboNpu })
        assertNull(OnDeviceStt.pickCpuFallbackModel(preferFast = true) { it == turboNpu })

        // NPU 전체 폴백(preferFast=false)은 정확도가 높은 큰 CPU 모델 우선
        assertEquals(turboCpu, OnDeviceStt.pickCpuFallbackModel(preferFast = false) { it == small || it == turboCpu })
        assertEquals(small, OnDeviceStt.pickCpuFallbackModel(preferFast = false) { it == small })

        // echoRetry(preferFast=true)는 small-acft 우선, 미설치 시 turbo-acft-q4 탐색
        assertEquals(small, OnDeviceStt.pickCpuFallbackModel(preferFast = true) { it == small || it == turboCpu })
        assertEquals(turboCpu, OnDeviceStt.pickCpuFallbackModel(preferFast = true) { it == turboCpu })
    }

    @Test
    fun `NPU 정상 전사 시 폴백이 호출되지 않고 lastFallbackModel이 null이다`() = runBlocking {
        var cpuCalls = 0
        val out = OnDeviceStt.transcribeWithNpuFallback(
            modelId = WhisperModelManager.TURBO_NPU_MODEL,
            runNpu = { "정상 전사" },
            findCpuFallback = { WhisperModelManager.SMALL_ACFT_MODEL },
            runCpuFallback = {
                cpuCalls++
                "폴백 전사"
            },
        )
        assertEquals("정상 전사", out)
        assertEquals(0, cpuCalls)
        assertNull(OnDeviceStt.lastFallbackModel)
    }

    @Test
    fun `NpuLoadGuard 차단이나 런타임 예외 시 다운로드된 CPU 모델로 1회 자동 폴백한다`() = runBlocking {
        var loggedFrom: String? = null
        var loggedTo: String? = null
        var cpuCalls = 0

        val out = OnDeviceStt.transcribeWithNpuFallback(
            modelId = WhisperModelManager.TURBO_NPU_MODEL,
            runNpu = { throw IllegalStateException("The NPU model closed the app last time it loaded.") },
            findCpuFallback = { WhisperModelManager.TURBO_ACFT_Q4_MODEL },
            runCpuFallback = { cpuId ->
                cpuCalls++
                "cpu:$cpuId"
            },
            onFallback = { from, to, _ ->
                loggedFrom = from
                loggedTo = to
            },
        )

        assertEquals("cpu:${WhisperModelManager.TURBO_ACFT_Q4_MODEL}", out)
        assertEquals(1, cpuCalls)
        assertEquals(WhisperModelManager.TURBO_NPU_MODEL, loggedFrom)
        assertEquals(WhisperModelManager.TURBO_ACFT_Q4_MODEL, loggedTo)
        assertEquals(WhisperModelManager.TURBO_ACFT_Q4_MODEL, OnDeviceStt.lastFallbackModel)
    }

    @Test
    fun `다운로드된 CPU 모델이 없으면 원래 NPU 예외를 그대로 전파한다`() = runBlocking {
        var thrown: Throwable? = null
        try {
            OnDeviceStt.transcribeWithNpuFallback(
                modelId = WhisperModelManager.MEDIUM_NPU_MODEL,
                runNpu = { throw RuntimeException("QNN init failed") },
                findCpuFallback = { null },
                runCpuFallback = { "unreachable" },
            )
        } catch (t: Throwable) {
            thrown = t
        }
        assertTrue(thrown is RuntimeException)
        assertEquals("QNN init failed", thrown?.message)
        assertNull(OnDeviceStt.lastFallbackModel)
    }

    @Test
    fun `코루틴 취소는 CPU 폴백으로 삼키지 않고 즉시 전파한다`() = runBlocking {
        var cpuCalls = 0
        var cancelled = false
        try {
            OnDeviceStt.transcribeWithNpuFallback(
                modelId = WhisperModelManager.TURBO_NPU_MODEL,
                runNpu = { throw CancellationException("user cancelled") },
                findCpuFallback = { WhisperModelManager.SMALL_ACFT_MODEL },
                runCpuFallback = {
                    cpuCalls++
                    "unreachable"
                },
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertEquals(0, cpuCalls)
        assertNull(OnDeviceStt.lastFallbackModel)
    }

    @Test
    fun `CPU 폴백도 실패하면 재시도 없이 예외를 전파하고 lastFallbackModel을 비운다`() = runBlocking {
        var cpuCalls = 0
        var thrown: Throwable? = null
        try {
            OnDeviceStt.transcribeWithNpuFallback(
                modelId = WhisperModelManager.TURBO_NPU_MODEL,
                runNpu = { throw RuntimeException("npu err") },
                findCpuFallback = { WhisperModelManager.SMALL_ACFT_MODEL },
                runCpuFallback = {
                    cpuCalls++
                    throw IllegalStateException("cpu err")
                },
            )
        } catch (t: Throwable) {
            thrown = t
        }
        assertEquals(1, cpuCalls)
        assertEquals("cpu err", thrown?.message)
        assertNull(OnDeviceStt.lastFallbackModel)
    }
}
