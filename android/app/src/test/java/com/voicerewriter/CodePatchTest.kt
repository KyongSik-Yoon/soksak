package com.voicerewriter

import com.voicerewriter.patch.CodePatchRuntime
import com.voicerewriter.patch.PatchClassRouting
import com.voicerewriter.patch.PatchSignature
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.zip.GZIPOutputStream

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

    @Test fun `동적 코드 패치 지원 API는 Android 10 이상으로 제한된다`() {
        for (api in 24..28) {
            assertFalse("API $api should not support code patches", CodePatchRuntime.isSupportedApi(api))
        }
        assertTrue(CodePatchRuntime.isSupportedApi(29))
        assertTrue(CodePatchRuntime.isSupportedApi(36))
    }

    @Test fun `순수 Kotlin Base64는 모든 패딩 길이와 이진 데이터를 정확히 왕복 변환하고 잘못된 입력을 거부한다`() {
        val samples = listOf(
            ByteArray(0),
            byteArrayOf(0x00),
            byteArrayOf(0x00, 0xff.toByte()),
            byteArrayOf(0x12, 0x34, 0x56),
            byteArrayOf(0xde.toByte(), 0xad.toByte(), 0xbe.toByte(), 0xef.toByte()),
            ByteArray(256) { it.toByte() },
        )
        for (sample in samples) {
            val encoded = PatchSignature.encodeBase64(sample)
            assertEquals(Base64.getEncoder().encodeToString(sample), encoded)
            assertArrayEquals(sample, PatchSignature.decodeBase64(encoded))
            assertArrayEquals(sample, PatchSignature.decodeBase64("  $encoded\n"))
        }

        // 잘못된 길이·문자·중간 패딩·잔여 비트 입력 거부
        for (bad in listOf("ABC", "AB=C", "AA==AAAA", "====", "A===", "AB*C", "AB==")) {
            assertThrows(IllegalArgumentException::class.java) {
                PatchSignature.decodeBase64(bad)
            }
        }

        // 순수 Kotlin Base64로 인코딩한 키·서명으로 전체 서명 검증 라운드트립 확인
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val dex = "pure-kotlin-base64-dex".toByteArray()
        val fp = "fp-api24-compat"
        val sha = PatchSignature.sha256Hex(dex)
        val pubB64 = PatchSignature.encodeBase64(kp.public.encoded)
        val sigB64 = PatchSignature.encodeBase64(PatchSignature.sign(dex, fp, 205, kp.private))
        val decodedPub = PatchSignature.decodePublicKey(pubB64, kp.public.algorithm)
        assertNotNull(decodedPub)
        assertTrue(PatchSignature.verify(dex, fp, 205, sha, sigB64, decodedPub!!))
        assertFalse(PatchSignature.verify(dex, fp, 205, sha, "!!!not-base64!!!", decodedPub))
        assertNull(PatchSignature.decodePublicKey("!!!not-base64!!!", "RSA"))
    }

    @Test fun `확정된 패치라도 LinkageError가 발생하면 즉시 패치를 롤백한다`() {
        assertTrue(CodePatchRuntime.isLinkageCrash(NoSuchMethodError("missing")))
        assertTrue(CodePatchRuntime.isLinkageCrash(NoClassDefFoundError("missing")))
        assertTrue(CodePatchRuntime.isLinkageCrash(IncompatibleClassChangeError("changed")))
        assertTrue(CodePatchRuntime.isLinkageCrash(RuntimeException("wrapped", NoSuchMethodError("inner"))))
        assertFalse(CodePatchRuntime.isLinkageCrash(NullPointerException("npe")))

        assertTrue(CodePatchRuntime.shouldRollbackOnCrash(bootConfirmed = false, NullPointerException()))
        assertFalse(CodePatchRuntime.shouldRollbackOnCrash(bootConfirmed = true, NullPointerException()))
        assertTrue(CodePatchRuntime.shouldRollbackOnCrash(bootConfirmed = true, NoSuchMethodError()))
        assertTrue(
            CodePatchRuntime.shouldRollbackOnCrash(
                bootConfirmed = true,
                RuntimeException(IncompatibleClassChangeError()),
            )
        )

        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val fp = "base-fp-linkage"
        val dex = "dex-content-build-210".toByteArray()
        val sha = PatchSignature.sha256Hex(dex)
        val sig = PatchSignature.encodeBase64(PatchSignature.sign(dex, fp, 210, kp.private))

        // 1) bootConfirmed=true 상태에서 일반 예외는 패치를 유지한다
        val dirNormal = tmp.newFolder("code_patch_normal")
        File(dirNormal, "patch-210.dex").writeBytes(dex)
        CodePatchRuntime.writeActive(dirNormal, CodePatchRuntime.ActivePatch(fp, 210, "patch-210.dex", sha, sig))
        CodePatchRuntime.writeBoot(dirNormal, CodePatchRuntime.BootState(210, failures = 0, confirmed = true))
        assertFalse(CodePatchRuntime.handleUncaughtCrash(dirNormal, 210, confirmed = true, IllegalStateException("app bug")))
        assertTrue(CodePatchRuntime.evaluateBootstrap(dirNormal, fp, 200, kp.public) is CodePatchRuntime.BootstrapDecision.Load)

        // 2) bootConfirmed=true 상태에서 LinkageError는 즉시 디스크 패치를 제거한다
        assertTrue(
            CodePatchRuntime.handleUncaughtCrash(
                dirNormal,
                210,
                confirmed = true,
                RuntimeException("wrapped", NoSuchMethodError("patch mismatch")),
            )
        )
        assertNull(CodePatchRuntime.readActive(dirNormal))
        assertFalse(File(dirNormal, "patch-210.dex").exists())
        assertTrue(CodePatchRuntime.evaluateBootstrap(dirNormal, fp, 200, kp.public) is CodePatchRuntime.BootstrapDecision.Skip)

        // 3) bootConfirmed=false 상태에서 일반 크래시는 다음 부팅 롤백을 예약한다
        val dirUnconfirmed = tmp.newFolder("code_patch_unconfirmed")
        File(dirUnconfirmed, "patch-210.dex").writeBytes(dex)
        CodePatchRuntime.writeActive(dirUnconfirmed, CodePatchRuntime.ActivePatch(fp, 210, "patch-210.dex", sha, sig))
        CodePatchRuntime.writeBoot(dirUnconfirmed, CodePatchRuntime.BootState(210, failures = 1, confirmed = false))
        assertTrue(CodePatchRuntime.handleUncaughtCrash(dirUnconfirmed, 210, confirmed = false, NullPointerException("boot crash")))
        assertTrue(CodePatchRuntime.evaluateBootstrap(dirUnconfirmed, fp, 200, kp.public) is CodePatchRuntime.BootstrapDecision.Rollback)
    }

    @Test fun `gzip 해제 시 매니페스트 dexSize와 일치하지 않거나 상한을 넘으면 실패한다`() {
        val raw = "dex-bytes-for-gzip-verification-1234567890".toByteArray()
        val gz = ByteArrayOutputStream().apply {
            GZIPOutputStream(this).use { it.write(raw) }
        }.toByteArray()

        assertArrayEquals(raw, AppUpdater.decompressAndVerifyDex(gz, raw.size.toLong()))

        assertThrows(IllegalStateException::class.java) {
            AppUpdater.decompressAndVerifyDex(gz, raw.size.toLong() + 1)
        }
        assertThrows(IllegalStateException::class.java) {
            AppUpdater.decompressAndVerifyDex(gz, raw.size.toLong() - 1)
        }
        assertThrows(IllegalStateException::class.java) {
            AppUpdater.decompressAndVerifyDex(gz, 0L)
        }
        assertThrows(IllegalStateException::class.java) {
            AppUpdater.decompressAndVerifyDex(gz, AppUpdater.MAX_PATCH_DEX_BYTES.toLong() + 1)
        }
    }
}
