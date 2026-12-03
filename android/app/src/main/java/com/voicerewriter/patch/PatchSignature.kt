package com.voicerewriter.patch

import java.nio.charset.StandardCharsets
import java.security.Key
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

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
            val encoded = Base64.getDecoder().decode(base64.trim())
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
            val sigBytes = Base64.getDecoder().decode(signatureBase64.trim())
            val sig = Signature.getInstance(signatureAlgorithmFor(publicKey))
            sig.initVerify(publicKey)
            sig.update(payload(baseFingerprint, run, actualSha))
            sig.verify(sigBytes)
        } catch (_: Throwable) {
            false
        }
    }

    private const val HEX = "0123456789abcdef"
}
