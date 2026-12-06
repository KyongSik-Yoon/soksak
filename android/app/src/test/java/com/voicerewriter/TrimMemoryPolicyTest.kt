package com.voicerewriter

import android.content.ComponentCallbacks2
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("DEPRECATION")
class TrimMemoryPolicyTest {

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
}
