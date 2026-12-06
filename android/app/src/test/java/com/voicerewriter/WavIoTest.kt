package com.voicerewriter

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The write-ahead copy is only worth having if it reads back as the same audio, so this pins
 * the round-trip — including the negative samples a sign-extension slip would corrupt.
 */
class WavIoTest {

    private fun tempFile(): File =
        File.createTempFile("wavio", ".wav").also { it.deleteOnExit() }

    @Test fun roundTripsSamplesExactly() {
        val samples = ShortArray(4000) { (it * 37 - 20_000).toShort() }
        val f = tempFile()
        WavIo.write(f, samples)
        assertArrayEquals(samples, WavIo.read(f))
    }

    @Test fun preservesTheExtremes() {
        val samples = shortArrayOf(0, 1, -1, Short.MAX_VALUE, Short.MIN_VALUE, -32_000, 32_000.toShort())
        val f = tempFile()
        WavIo.write(f, samples)
        assertArrayEquals(samples, WavIo.read(f))
    }

    @Test fun writesA44ByteRiffHeader() {
        val samples = ShortArray(100) { 7 }
        val f = tempFile()
        WavIo.write(f, samples)
        val bytes = f.readBytes()
        assertEquals(44 + 200, bytes.size)
        assertEquals("RIFF", String(bytes, 0, 4))
        assertEquals("WAVE", String(bytes, 8, 4))
        assertEquals("data", String(bytes, 36, 4))
    }

    @Test fun readReturnsNullForATruncatedFile() {
        val f = tempFile()
        f.writeBytes(ByteArray(20))
        assertNull(WavIo.read(f))
    }

    @Test fun toFloatsNormalizesIntoRange() {
        val floats = WavIo.toFloats(shortArrayOf(0, Short.MAX_VALUE, Short.MIN_VALUE))
        assertEquals(0f, floats[0], 1e-6f)
        assertTrue(floats[1] > 0.99f && floats[1] <= 1f)
        assertEquals(-1f, floats[2], 1e-6f)
    }

    @Test fun `8KB 스트리밍 청크 쓰기는 여러 청크와 잔여 샘플을 정확히 왕복 저장한다`() {
        // 4096 샘플(8KB)의 배수가 아닌 21,003 샘플로 다중 청크 + 잔여 경계를 검증한다.
        val samples = ShortArray(21_003) { ((it * 131 - 30_000) and 0xFFFF).toShort() }
        val f = tempFile()
        WavIo.write(f, samples)
        assertEquals(44L + samples.size * 2L, f.length())
        assertArrayEquals(samples, WavIo.read(f))
    }
}
