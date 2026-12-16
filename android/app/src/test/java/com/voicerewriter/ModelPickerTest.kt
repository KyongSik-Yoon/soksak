package com.voicerewriter

import org.junit.Assert.assertEquals
import org.junit.Test

class ModelPickerTest {

    @Test fun `2열 칩에 맞게 긴 모델명을 간결하게 축약한다`() {
        assertEquals("Small ACFT", ModelPicker.compactModelLabel("Small ACFT (FUTO)"))
        assertEquals("Turbo NPU", ModelPicker.compactModelLabel("Large v3 Turbo (NPU)"))
        assertEquals("Turbo q4", ModelPicker.compactModelLabel("Large v3 Turbo ACFT q4_0"))
        assertEquals("Medium NPU", ModelPicker.compactModelLabel("Medium (NPU)"))
        assertEquals("Cohere int4", ModelPicker.compactModelLabel("Cohere 2 Nano (int4)"))
        assertEquals("Cohere int8", ModelPicker.compactModelLabel("Cohere 2 Nano (int8)"))
        assertEquals("Cohere NPU", ModelPicker.compactModelLabel("Cohere 2 Nano (NPU)"))
        assertEquals("Custom Mini", ModelPicker.compactModelLabel("Custom (Mini)"))
    }
}
