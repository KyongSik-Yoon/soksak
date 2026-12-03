package com.voicerewriter

import com.voicerewriter.patch.CodePatchRuntime
import com.voicerewriter.patch.PatchClassRouting
import com.voicerewriter.patch.PatchSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyPairGenerator
import java.util.Base64

class CodePatchTest {

    @get:Rule val tmp = TemporaryFolder()

    @Test fun `클래스로더 라우팅은 앱 Kotlin 클래스만 패치 대상으로 삼는다`() {
        assertTrue(PatchClassRouting.isPatchable("com.voicerewriter.HomeActivity"))
        assertTrue(PatchClassRouting.isPatchable("com.voicerewriter.BubbleView"))
        assertTrue(PatchClassRouting.isPatchable("com.voicerewriter.VoxLockQnn"))
        assertTrue(PatchClassRouting.isPatchable("com.voicerewriter.textproc.HallucinationFilter"))
        assertTrue(PatchClassRouting.isPatchable("com.voicerewriter.ui.ThemeKt"))

        assertFalse(PatchClassRouting.isPatchable("com.voicerewriter.patch.CodePatchRuntime"))
        assertFalse(PatchClassRouting.isPatchable("com.voicerewriter.patch.PatchAppComponentFactory"))
        assertFalse(PatchClassRouting.isPatchable("com.voicerewriter.patch.PatchRestartActivity"))
        assertFalse(PatchClassRouting.isPatchable("com.voicerewriter.patch.PatchBase"))
        assertTrue(CodePatchRuntime.isAuxiliaryProcess("io.github.kyongsikyoon.soksak:restart"))
        assertFalse(CodePatchRuntime.isAuxiliaryProcess("io.github.kyongsikyoon.soksak"))
        assertFalse(CodePatchRuntime.isAuxiliaryProcess(null))
        assertFalse(PatchClassRouting.isPatchable("com.voicerewriter.R"))
        assertFalse(PatchClassRouting.isPatchable("com.voicerewriter.R\$drawable"))
        assertFalse(PatchClassRouting.isPatchable("com.voicerewriter.BuildConfig"))
        assertFalse(PatchClassRouting.isPatchable("com.k2fsa.sherpa.onnx.OfflineRecognizer"))
        assertFalse(PatchClassRouting.isPatchable("com.whispercpp.whisper.WhisperLib"))
        assertFalse(PatchClassRouting.isPatchable("androidx.compose.ui.Modifier"))
        assertFalse(PatchClassRouting.isPatchable("kotlin.collections.CollectionsKt"))
    }

    @Test fun `RSA 서명 검증은 정상 패치를 통과시키고 변조를 거부한다`() {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val otherKp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val dex = "fake-dex-payload-bytes".toByteArray()
        val fp = "abc123basefingerprint"
        val sha = PatchSignature.sha256Hex(dex)
        val sigB64 = Base64.getEncoder().encodeToString(PatchSignature.sign(dex, fp, 198, kp.private))

        val decodedPub = PatchSignature.decodePublicKey(
            Base64.getEncoder().encodeToString(kp.public.encoded),
            kp.public.algorithm,
        )
        assertNotNull(decodedPub)
        assertTrue(PatchSignature.verify(dex, fp, 198, sha, sigB64, decodedPub!!))

        // 1바이트 변조, 지문 불일치, 빌드 번호 불일치, 다른 공개키 모두 거부
        val tampered = dex.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertFalse(PatchSignature.verify(tampered, fp, 198, sha, sigB64, decodedPub))
        assertFalse(PatchSignature.verify(dex, "other-fp", 198, sha, sigB64, decodedPub))
        assertFalse(PatchSignature.verify(dex, fp, 199, sha, sigB64, decodedPub))
        assertFalse(PatchSignature.verify(dex, fp, 198, sha, sigB64, otherKp.public))
    }

    @Test fun `부트스트랩은 유효 패치를 로드하고 크래시 누적·변조·구식 패치를 안전하게 처리한다`() {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val dir = tmp.newFolder("code_patch")
        val fp = "base-fp-v1"
        val dex = "dex-content-build-199".toByteArray()
        val sha = PatchSignature.sha256Hex(dex)
        val sig = Base64.getEncoder().encodeToString(PatchSignature.sign(dex, fp, 199, kp.private))
        File(dir, "patch-199.dex").writeBytes(dex)
        CodePatchRuntime.writeActive(dir, CodePatchRuntime.ActivePatch(fp, 199, "patch-199.dex", sha, sig))
        CodePatchRuntime.writeBoot(dir, CodePatchRuntime.BootState(199, failures = 0, confirmed = false))

        // 1) 정상 패치 → Load
        val ok = CodePatchRuntime.evaluateBootstrap(dir, fp, currentApkRun = 195, publicKey = kp.public)
        assertTrue(ok is CodePatchRuntime.BootstrapDecision.Load)

        // 2) 새 APK로 지문 변경 → Skip(cleanup=true)
        val newBase = CodePatchRuntime.evaluateBootstrap(dir, "base-fp-v2", currentApkRun = 195, publicKey = kp.public)
        assertTrue(newBase is CodePatchRuntime.BootstrapDecision.Skip && newBase.cleanup)

        // 3) 새 APK가 패치 이상 버전 → Skip(cleanup=true)
        val newerApk = CodePatchRuntime.evaluateBootstrap(dir, fp, currentApkRun = 199, publicKey = kp.public)
        assertTrue(newerApk is CodePatchRuntime.BootstrapDecision.Skip && newerApk.cleanup)

        // 4) 미확정 부트 실패 2회 누적 → Rollback
        CodePatchRuntime.writeBoot(dir, CodePatchRuntime.BootState(199, failures = CodePatchRuntime.MAX_BOOT_FAILURES, confirmed = false))
        val crash = CodePatchRuntime.evaluateBootstrap(dir, fp, currentApkRun = 195, publicKey = kp.public)
        assertTrue(crash is CodePatchRuntime.BootstrapDecision.Rollback)

        // 5) 확정된 패치 → 정상 Load
        CodePatchRuntime.writeBoot(dir, CodePatchRuntime.BootState(199, failures = 0, confirmed = true))
        val confirmed = CodePatchRuntime.evaluateBootstrap(dir, fp, currentApkRun = 195, publicKey = kp.public)
        assertTrue(confirmed is CodePatchRuntime.BootstrapDecision.Load)

        // 6) 디스크 DEX 변조 → Rollback
        File(dir, "patch-199.dex").writeBytes("corrupted".toByteArray())
        val badDex = CodePatchRuntime.evaluateBootstrap(dir, fp, currentApkRun = 195, publicKey = kp.public)
        assertTrue(badDex is CodePatchRuntime.BootstrapDecision.Rollback)
    }

    @Test fun `패치 매니페스트 파싱과 용량 표기를 검증한다`() {
        val valid = """
            {
              "format": 1,
              "run": 201,
              "versionCode": 1201,
              "baseFingerprint": "deadbeef",
              "dexSha256": "cafebabe",
              "dexSize": 1200000,
              "gzSize": 540000,
              "signature": "AAAA"
            }
        """.trimIndent()
        val parsed = AppUpdater.parsePatchManifest(valid)
        assertNotNull(parsed)
        assertEquals(201, parsed!!.run)
        assertEquals("deadbeef", parsed.baseFingerprint)
        assertEquals(540000L, parsed.gzSize)

        assertNull(AppUpdater.parsePatchManifest("""{"format":2,"run":201,"baseFingerprint":"a","dexSha256":"b","dexSize":1,"signature":"c"}"""))
        assertNull(AppUpdater.parsePatchManifest("""{"format":1,"run":201,"baseFingerprint":"a","dexSha256":"b","dexSize":1,"signature":""}"""))

        assertEquals("527 KB", AppUpdater.formatSize(540_000))
        assertEquals("51.5 MB", AppUpdater.formatSize((51.5 * 1024 * 1024).toLong()))
    }
}
