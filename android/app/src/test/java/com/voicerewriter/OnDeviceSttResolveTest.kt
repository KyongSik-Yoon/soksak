package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [OnDeviceStt.resolveModel] is what keeps a stale stored model id (a fresh install's blank
 * value, or an engine a previous build offered and this one dropped) from becoming a dictation
 * that cannot run. The routing lives in one pure function so every call site agrees.
 */
class OnDeviceSttResolveTest {

    @Test fun `every whisper model is left alone`() {
        for (m in WhisperModelManager.MODELS) {
            assertEquals(m.id, OnDeviceStt.resolveModel(m.id))
        }
    }

    @Test fun `a blank id falls back to the local default`() {
        assertEquals(WhisperModelManager.DEFAULT_MODEL, OnDeviceStt.resolveModel(""))
    }

    @Test fun `retired or hidden models fall back to the local default`() {
        for (old in listOf("parakeet", "hinglish", "no-such-model", WhisperModelManager.TURBO_ACFT_Q4_MODEL, WhisperModelManager.MEDIUM_NPU_MODEL)) {
            assertEquals(WhisperModelManager.DEFAULT_MODEL, OnDeviceStt.resolveModel(old))
        }
    }

    @Test fun `the local default is a real whisper model`() {
        val id = WhisperModelManager.DEFAULT_MODEL
        assertEquals(id, WhisperModelManager.model(id).id)
    }

    @Test fun `a selected model that is on disk runs`() {
        val cohereInt8 = WhisperModelManager.COHERE_NANO_INT8_MODEL
        assertEquals(cohereInt8, OnDeviceStt.pick(cohereInt8) { true })
    }

    @Test fun `a selected model that is not on disk falls back to the largest downloaded one`() {
        // A backup from another install names that install's model; this one only has Small.
        val small = WhisperModelManager.SMALL_ACFT_MODEL
        assertEquals(small, OnDeviceStt.pick(WhisperModelManager.COHERE_NANO_INT8_MODEL) { it == small })
    }

    @Test fun `with nothing on disk the selected model is kept`() {
        val cohereInt8 = WhisperModelManager.COHERE_NANO_INT8_MODEL
        assertEquals(cohereInt8, OnDeviceStt.pick(cohereInt8) { false })
    }
}
