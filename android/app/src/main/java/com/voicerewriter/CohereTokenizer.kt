package com.voicerewriter

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Cohere Transcribe 2.0 Nano용 `tokens.txt` 로드, v2 6토큰 프롬프트 생성, SentencePiece + `<0xXX>` UTF-8 byte-fallback 디코더.
 *
 * `tokens.txt` 각 줄은 `<piece> <id>` 형식이며, 빈 조각·공백 포함 조각도 마지막 공백 기준으로 안전하게 파싱한다.
 */
class CohereTokenizer private constructor(
    private val idToPiece: Array<String>,
    private val pieceToId: Map<String, Int>,
) {
    val vocabSize: Int get() = idToPiece.size
    val eosId: Int = pieceToId["<|endoftext|>"] ?: 3

    /**
     * Cohere Transcribe 2.0 v2 6토큰 프롬프트:
     * `["▁", "<|startofcontext|>", "<|startoftranscript|>", "<|pnc|>", "<|clean|>"|"<|verbatim|>", "<|lang|>"|"<|unklang|>"]`
     *
     * 받아쓰기 기본값은 추임새·말더듬을 걷어내는 `<|clean|>`(`clean = true`)이며,
     * `language`가 `"auto"`·빈 문자열이면 `<|unklang|>`으로 자동 언어 감지를 사용한다.
     */
    fun buildPrompt(language: String, clean: Boolean = true): IntArray {
        val norm = normalizeLanguageOrAuto(language)
        val langTok = if (norm == "auto") "<|unklang|>" else "<|$norm|>"
        val modeTok = if (clean) "<|clean|>" else "<|verbatim|>"
        val pieces = listOf(
            "▁",
            "<|startofcontext|>",
            "<|startoftranscript|>",
            "<|pnc|>",
            modeTok,
            langTok,
        )
        return IntArray(pieces.size) { i ->
            pieceToId[pieces[i]] ?: error("Missing Cohere token in tokens.txt: ${pieces[i]}")
        }
    }

    /**
     * 생성된 토큰 ID 시퀀스를 UTF-8 문자열로 디코딩한다.
     * `<0xXX>` byte-fallback 토큰은 연속 바이트를 묶어 UTF-8로 복원하므로 한글 희귀 음절도 손실되지 않는다.
     */
    fun decode(tokenIds: IntArray): String {
        val sb = StringBuilder(tokenIds.size * 3)
        val byteBuf = ByteArrayOutputStream()

        fun flushBytes() {
            if (byteBuf.size() > 0) {
                sb.append(byteBuf.toString(Charsets.UTF_8.name()))
                byteBuf.reset()
            }
        }

        for (id in tokenIds) {
            if (id == eosId) break
            if (id !in idToPiece.indices) continue
            val piece = idToPiece[id]
            if (piece.isEmpty()) continue
            val byteVal = parseByteFallback(piece)
            if (byteVal >= 0) {
                byteBuf.write(byteVal)
                continue
            }
            flushBytes()
            if (piece == "<unk>" || piece == "<pad>") continue
            if (piece.startsWith("<|") && piece.endsWith("|>")) continue
            sb.append(piece.replace('▁', ' '))
        }
        flushBytes()

        return sb.toString()
            .replace(SPECIAL_TOKEN_REGEX, "")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
    }

    companion object {
        private val SPECIAL_TOKEN_REGEX = Regex("<\\|[^|>]*\\|>")
        private val WHITESPACE_REGEX = Regex("\\s+")

        /** 14개 지원 언어 코드 또는 `"auto"`로 정규화한다. 미지원 언어는 `"ko"`로 폴백. */
        fun normalizeLanguageOrAuto(language: String): String {
            val raw = language.trim().lowercase()
            if (raw.isEmpty() || raw == "auto") return "auto"
            if (raw in LocalSherpaStt.COHERE_LANGUAGES) return raw
            val base = raw.substringBefore('-').substringBefore('_')
            return if (base in LocalSherpaStt.COHERE_LANGUAGES) base else "ko"
        }

        internal fun parseByteFallback(piece: String): Int {
            if (piece.length != 6 || !piece.startsWith("<0x") || !piece.endsWith(">")) return -1
            val hi = hexDigit(piece[3])
            val lo = hexDigit(piece[4])
            return if (hi < 0 || lo < 0) -1 else (hi shl 4) or lo
        }

        private fun hexDigit(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }

        fun load(file: File): CohereTokenizer = parse(file.readLines(Charsets.UTF_8))

        fun parse(lines: Iterable<String>): CohereTokenizer {
            val entries = ArrayList<Pair<String, Int>>(16384)
            var maxId = -1
            for (raw in lines) {
                if (raw.isEmpty()) continue
                val sep = raw.lastIndexOf(' ')
                if (sep <= 0 || sep >= raw.lastIndex) continue
                val id = raw.substring(sep + 1).trim().toIntOrNull() ?: continue
                val piece = raw.substring(0, sep)
                entries.add(piece to id)
                if (id > maxId) maxId = id
            }
            require(maxId >= 0) { "Empty or invalid Cohere tokens.txt" }
            val idToPiece = Array(maxId + 1) { "" }
            val pieceToId = HashMap<String, Int>(entries.size * 2)
            for ((piece, id) in entries) {
                idToPiece[id] = piece
                pieceToId[piece] = id
            }
            return CohereTokenizer(idToPiece, pieceToId)
        }
    }
}
