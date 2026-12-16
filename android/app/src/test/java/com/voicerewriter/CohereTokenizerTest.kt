package com.voicerewriter

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class CohereTokenizerTest {

    private val sampleTokenizer = CohereTokenizer.parse(
        listOf(
            "<unk> 0",
            "<pad> 2",
            "<|endoftext|> 3",
            "<|startoftranscript|> 4",
            "<|pnc|> 5",
            "<|startofcontext|> 7",
            "<|unklang|> 21",
            "<|ko|> 110",
            "<|en|> 60",
            "<|verbatim|> 221",
            "<|clean|> 222",
            "<0xEC> 491",
            "<0x86> 389",
            "<0x8D> 396",
            "<0xEC> 491",
            "▁ 13764",
            "▁안녕 1000",
            "하세요. 1001",
            "▁hello 1002",
        ),
    )

    @Test
    fun `v2 6토큰 프롬프트가 clean·verbatim 및 ko·auto 언어를 정확히 생성한다`() {
        assertArrayEquals(
            intArrayOf(13764, 7, 4, 5, 222, 110),
            sampleTokenizer.buildPrompt("ko", clean = true),
        )
        assertArrayEquals(
            intArrayOf(13764, 7, 4, 5, 221, 60),
            sampleTokenizer.buildPrompt("en-US", clean = false),
        )
        assertArrayEquals(
            intArrayOf(13764, 7, 4, 5, 222, 21),
            sampleTokenizer.buildPrompt("auto", clean = true),
        )
    }

    @Test
    fun `SentencePiece 공백 마커와 UTF-8 byte-fallback 및 EOS를 정확히 디코딩한다`() {
        // "속" UTF-8 bytes = 0xEC 0x86 0x8D (ids: 491, 389, 396)
        val decoded = sampleTokenizer.decode(intArrayOf(1000, 1001, 13764, 491, 389, 396, 1002, 3, 1000))
        assertEquals("안녕하세요. 속 hello", decoded)
    }

    @Test
    fun `특수 토큰과 패딩은 디코딩 결과에서 제외된다`() {
        val decoded = sampleTokenizer.decode(intArrayOf(4, 5, 222, 110, 2, 0, 1000, 1001, 3))
        assertEquals("안녕하세요.", decoded)
    }
}
