package com.voicerewriter.patch

import java.nio.charset.StandardCharsets
import java.security.Key
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * 동적 코드 패치(`patch.dex`)의 SHA-256 해시 계산과 전자서명 검증.
 *
 * APK를 서명하는 동일한 keystore 인증서의 공개키를 기준으로 검증하므로,
 * 개인키 없이 변조된 패치는 로드 시점과 저장 시점 모두에서 거부된다.
 */
object PatchSignature {

    private const val DOMAIN = "soksak-code-patch-v1"

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val out = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xff
            out.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
        }
        return out.toString()
    }

    fun payload(baseFingerprint: String, run: Int, dexSha256Hex: String): ByteArray =
        "$DOMAIN\nbase=$baseFingerprint\nrun=$run\nsha256=$dexSha256Hex\n"
            .toByteArray(StandardCharsets.UTF_8)

    fun signatureAlgorithmFor(key: Key): String = when (key.algorithm.uppercase()) {
        "RSA" -> "SHA256withRSA"
        "EC", "ECDSA" -> "SHA256withECDSA"
        "ED25519", "EDDSA" -> "Ed25519"
        "DSA" -> "SHA256withDSA"
        else -> throw IllegalArgumentException("Unsupported signing key algorithm: ${key.algorithm}")
    }

    fun decodePublicKey(base64: String, algorithm: String): PublicKey? {
        if (base64.isBlank() || algorithm.isBlank()) return null
        return try {
            val encoded = decodeBase64(base64)
            KeyFactory.getInstance(algorithm).generatePublic(X509EncodedKeySpec(encoded))
        } catch (_: Throwable) {
            null
        }
    }

    fun sign(dexBytes: ByteArray, baseFingerprint: String, run: Int, privateKey: PrivateKey): ByteArray {
        val dexSha = sha256Hex(dexBytes)
        val sig = Signature.getInstance(signatureAlgorithmFor(privateKey))
        sig.initSign(privateKey)
        sig.update(payload(baseFingerprint, run, dexSha))
        return sig.sign()
    }

    fun verify(
        dexBytes: ByteArray,
        baseFingerprint: String,
        run: Int,
        expectedSha256Hex: String,
        signatureBase64: String,
        publicKey: PublicKey,
    ): Boolean {
        if (baseFingerprint.isBlank() || run <= 0 || signatureBase64.isBlank()) return false
        val actualSha = sha256Hex(dexBytes)
        if (!actualSha.equals(expectedSha256Hex, ignoreCase = true)) return false
        return try {
            val sigBytes = decodeBase64(signatureBase64)
            val sig = Signature.getInstance(signatureAlgorithmFor(publicKey))
            sig.initVerify(publicKey)
            sig.update(payload(baseFingerprint, run, actualSha))
            sig.verify(sigBytes)
        } catch (_: Throwable) {
            false
        }
    }

    /** API 24~25와 순수 JVM 테스트 모두에서 동작하는 표준 RFC 4648 Base64 인코더. */
    internal fun encodeBase64(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xff
            val hasB1 = i + 1 < bytes.size
            val hasB2 = i + 2 < bytes.size
            val b1 = if (hasB1) bytes[i + 1].toInt() and 0xff else 0
            val b2 = if (hasB2) bytes[i + 2].toInt() and 0xff else 0
            out.append(B64_ALPHABET[b0 ushr 2])
            out.append(B64_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            out.append(if (hasB1) B64_ALPHABET[((b1 and 0x0f) shl 2) or (b2 ushr 6)] else '=')
            out.append(if (hasB2) B64_ALPHABET[b2 and 0x3f] else '=')
            i += 3
        }
        return out.toString()
    }

    /** API 24~25와 순수 JVM 테스트 모두에서 동작하는 표준 RFC 4648 Base64 디코더. */
    internal fun decodeBase64(input: String): ByteArray {
        val s = input.trim()
        if (s.isEmpty()) return ByteArray(0)
        if (s.length % 4 != 0) throw IllegalArgumentException("Invalid Base64 length: ${s.length}")
        val pad = when {
            s.endsWith("==") -> 2
            s.endsWith("=") -> 1
            else -> 0
        }
        val out = ByteArray((s.length / 4) * 3 - pad)
        var outPos = 0
        var i = 0
        while (i < s.length) {
            val c0 = decodeB64Char(s[i])
            val c1 = decodeB64Char(s[i + 1])
            val isLast = i + 4 == s.length
            val c2Char = s[i + 2]
            val c3Char = s[i + 3]
            if (isLast && c2Char == '=' && c3Char == '=') {
                if ((c1 and 0x0f) != 0) throw IllegalArgumentException("Non-zero trailing Base64 bits")
                out[outPos++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
            } else if (isLast && c3Char == '=') {
                val c2 = decodeB64Char(c2Char)
                if ((c2 and 0x03) != 0) throw IllegalArgumentException("Non-zero trailing Base64 bits")
                out[outPos++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
                out[outPos++] = (((c1 and 0x0f) shl 4) or (c2 ushr 2)).toByte()
            } else {
                val c2 = decodeB64Char(c2Char)
                val c3 = decodeB64Char(c3Char)
                out[outPos++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
                out[outPos++] = (((c1 and 0x0f) shl 4) or (c2 ushr 2)).toByte()
                out[outPos++] = (((c2 and 0x03) shl 6) or c3).toByte()
            }
            i += 4
        }
        return out
    }

    private fun decodeB64Char(ch: Char): Int {
        val code = ch.code
        if (code >= B64_DECODE.size) throw IllegalArgumentException("Invalid Base64 character: $ch")
        val v = B64_DECODE[code]
        if (v < 0) throw IllegalArgumentException("Invalid Base64 character: $ch")
        return v
    }

    private const val HEX = "0123456789abcdef"
    private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val B64_DECODE = IntArray(128) { -1 }.apply {
        for (i in B64_ALPHABET.indices) this[B64_ALPHABET[i].code] = i
    }
}
