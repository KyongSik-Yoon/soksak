package com.voicerewriter.patch

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.security.PublicKey
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 동적 코드 패치(`patch.dex`)의 저장·서명 검증·부트 크래시 자동 롤백·프로세스 재시작을 관리한다.
 *
 * 이 패키지는 항상 원본 APK의 클래스로더에 고정되므로, 패치 적용 전후와 롤백 시에도
 * 단일 상태([activeRun], [rolledBackRun])를 일관되게 유지한다.
 */
object CodePatchRuntime {

    private const val TAG = "CodePatch"
    private const val DIR_NAME = "code_patch"
    private const val ACTIVE_FILE = "active.json"
    private const val BOOT_FILE = "boot.json"
    private const val VERSION_BASE = 1000L
    internal const val MIN_SUPPORTED_API = 29
    internal const val MAX_BOOT_FAILURES = 2
    private const val BOOT_HEALTHY_DELAY_MS = 4000L

    data class ActivePatch(
        val baseFingerprint: String,
        val run: Int,
        val dexName: String,
        val sha256: String,
        val signatureBase64: String,
    )

    data class BootState(
        val run: Int,
        val failures: Int,
        val confirmed: Boolean,
    )

    internal sealed class BootstrapDecision {
        data class Load(val patch: ActivePatch, val dexFile: File, val dexBytes: ByteArray, val boot: BootState) : BootstrapDecision()
        data class Rollback(val run: Int, val reason: String) : BootstrapDecision()
        data class Skip(val reason: String, val cleanup: Boolean = false) : BootstrapDecision()
    }

    @Volatile var activeRun: Int = 0
        private set

    @Volatile var rolledBackRun: Int = 0
        private set

    @Volatile private var bootConfirmed: Boolean = true
    @Volatile private var activeDir: File? = null
    private val healthScheduled = AtomicBoolean(false)

    val baseFingerprint: String get() = PatchBase.FINGERPRINT
    val apkRun: Int get() = PatchBase.APK_RUN
    val isSupported: Boolean get() = isSupportedApi(Build.VERSION.SDK_INT)
    val isSigningConfigured: Boolean get() = signingPublicKey() != null

    /** Android 10(API 29) 이상에서만 AppComponentFactory.instantiateClassLoader 훅이 동작한다. */
    internal fun isSupportedApi(sdkInt: Int): Boolean = sdkInt >= MIN_SUPPORTED_API

    private fun signingPublicKey(): PublicKey? =
        PatchSignature.decodePublicKey(PatchBase.SIGNING_PUBLIC_KEY_BASE64, PatchBase.SIGNING_KEY_ALGORITHM)

    fun effectiveVersionCode(apkVersionCode: Long): Long {
        val r = activeRun
        return if (r > 0) maxOf(apkVersionCode, VERSION_BASE + r) else apkVersionCode
    }

    /** 패치 적용 중이면 "1.0.0+<activeRun>" 형태로 버전 문자열의 빌드 번호를 갱신한다. */
    fun effectiveVersionName(apkVersionName: String): String =
        formatVersionName(apkVersionName, activeRun)

    internal fun formatVersionName(apkVersionName: String, patchRun: Int): String {
        if (patchRun <= 0) return apkVersionName
        val m = Regex("""^(.+?)(?:-dev\.|\+)(\d+)$""").find(apkVersionName)
        return if (m != null) "${m.groupValues[1]}+$patchRun" else "$apkVersionName+$patchRun"
    }

    internal fun isAuxiliaryProcess(processName: String?): Boolean =
        processName?.endsWith(PatchRestartActivity.PROCESS_SUFFIX) == true

    /**
     * [PatchAppComponentFactory.instantiateClassLoader]에서 호출된다.
     * 어떤 오류가 나더라도 예외를 밖으로 던지지 않고 원본 [baseCl]을 반환한다.
     */
    fun bootstrapClassLoader(baseCl: ClassLoader, aInfo: ApplicationInfo): ClassLoader {
        return try {
            if (!isSupported) return baseCl
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && isAuxiliaryProcess(Application.getProcessName())) {
                return baseCl
            }
            val dir = File(aInfo.dataDir, "files/$DIR_NAME")
            activeDir = dir
            val key = signingPublicKey()
            when (val d = evaluateBootstrap(dir, PatchBase.FINGERPRINT, PatchBase.APK_RUN, key)) {
                is BootstrapDecision.Load -> {
                    val nextBoot = if (d.boot.confirmed) d.boot else d.boot.copy(failures = d.boot.failures + 1)
                    if (!d.boot.confirmed) writeBoot(dir, nextBoot)
                    val cl = PatchClassLoaderFactory.create(d.dexFile, d.dexBytes, aInfo.nativeLibraryDir, baseCl)
                    if (cl !== baseCl) {
                        activeRun = d.patch.run
                        bootConfirmed = d.boot.confirmed
                        Log.i(TAG, "Loaded code patch build-${d.patch.run} (confirmed=${d.boot.confirmed}, attempt=${nextBoot.failures})")
                    }
                    cl
                }
                is BootstrapDecision.Rollback -> {
                    Log.e(TAG, "Rolling back code patch build-${d.run}: ${d.reason}")
                    rolledBackRun = d.run
                    clearFiles(dir)
                    baseCl
                }
                is BootstrapDecision.Skip -> {
                    if (d.cleanup) {
                        Log.i(TAG, "Clearing obsolete code patch: ${d.reason}")
                        clearFiles(dir)
                    }
                    baseCl
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Code patch bootstrap failed; using base APK", t)
            baseCl
        }
    }

    /**
     * Application 생성 직후 호출된다. 미확정 패치가 부팅 초기에 크래시하거나,
     * 확정 이후에도 바이너리 비호환([LinkageError])이 발생하면 원본 APK로 롤백하도록
     * 미처리 예외 핸들러와 안정화 타이머를 등록한다.
     */
    fun onApplicationCreated() {
        val run = activeRun
        if (run <= 0) return
        if (!healthScheduled.compareAndSet(false, true)) return

        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            handleUncaughtCrash(activeDir, run, bootConfirmed, throwable)
            prev?.uncaughtException(thread, throwable)
        }

        if (!bootConfirmed) {
            Handler(Looper.getMainLooper()).postDelayed({
                markBootHealthy()
            }, BOOT_HEALTHY_DELAY_MS)
        }
    }

    /** 패치 DEX와 호스트 APK 사이의 바이너리 비호환 크래시([LinkageError]) 여부를 cause 체인까지 판별한다. */
    internal fun isLinkageCrash(throwable: Throwable?): Boolean {
        var cur = throwable
        var depth = 0
        while (cur != null && depth < 16) {
            if (cur is LinkageError) return true
            val next = cur.cause
            if (next === cur) break
            cur = next
            depth++
        }
        return false
    }

    internal fun shouldRollbackOnCrash(bootConfirmed: Boolean, throwable: Throwable?): Boolean =
        !bootConfirmed || isLinkageCrash(throwable)

    internal fun handleUncaughtCrash(dir: File?, run: Int, confirmed: Boolean, throwable: Throwable): Boolean {
        if (dir == null || run <= 0) return false
        if (isLinkageCrash(throwable)) {
            runCatching { clearActivePatch(dir) }
            Log.e(TAG, "LinkageError with code patch build-$run; cleared active patch immediately", throwable)
            return true
        }
        if (!confirmed) {
            runCatching {
                writeBoot(dir, BootState(run = run, failures = MAX_BOOT_FAILURES, confirmed = false))
            }
            Log.e(TAG, "Crash before code patch build-$run stabilized; scheduled rollback on next launch", throwable)
            return true
        }
        return false
    }

    internal fun clearActivePatch(dir: File) {
        clearFiles(dir)
        activeRun = 0
        bootConfirmed = true
    }

    fun markBootHealthy() {
        val run = activeRun
        if (run <= 0 || bootConfirmed) return
        bootConfirmed = true
        activeDir?.let { dir ->
            runCatching { writeBoot(dir, BootState(run = run, failures = 0, confirmed = true)) }
        }
        Log.i(TAG, "Code patch build-$run confirmed healthy")
    }

    /**
     * 내려받은 패치 DEX를 서명 검증한 뒤 read-only 파일로 저장하고 다음 실행에 활성화한다.
     */
    fun stageAndActivate(
        context: Context,
        run: Int,
        baseFingerprint: String,
        dexSha256: String,
        signatureBase64: String,
        dexBytes: ByteArray,
    ) {
        if (!isSupported) {
            throw UnsupportedOperationException("Dynamic code patches require Android 10 (API 29) or newer.")
        }
        val key = signingPublicKey()
            ?: throw IllegalStateException("This build has no patch signing key (install a CI build first).")
        if (baseFingerprint != PatchBase.FINGERPRINT) {
            throw IllegalStateException("Patch base mismatch; full APK update is required.")
        }
        if (PatchBase.APK_RUN > 0 && run <= PatchBase.APK_RUN) {
            throw IllegalStateException("Patch build-$run is not newer than base APK build-${PatchBase.APK_RUN}.")
        }
        if (!PatchSignature.verify(dexBytes, baseFingerprint, run, dexSha256, signatureBase64, key)) {
            throw SecurityException("Code patch signature verification failed.")
        }

        val dir = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }
        val dexName = "patch-$run.dex"
        val tmpDex = File(dir, "$dexName.tmp")
        val finalDex = File(dir, dexName)

        if (tmpDex.exists()) {
            tmpDex.setWritable(true)
            tmpDex.delete()
        }
        tmpDex.writeBytes(dexBytes)
        // 최종 경로로 이동하기 전에 읽기 전용으로 잠가 쓰기 가능한 상태로 노출되는 창을 없앤다.
        if (!tmpDex.setReadOnly()) {
            tmpDex.setWritable(true)
            tmpDex.delete()
            throw IllegalStateException("Could not mark code patch read-only.")
        }
        if (finalDex.exists()) finalDex.delete()
        if (!tmpDex.renameTo(finalDex)) {
            tmpDex.setWritable(true)
            tmpDex.delete()
            throw IllegalStateException("Could not move code patch into place.")
        }
        if (finalDex.canWrite()) {
            finalDex.setReadOnly()
        }

        writeBoot(dir, BootState(run = run, failures = 0, confirmed = false))
        writeActive(dir, ActivePatch(baseFingerprint, run, dexName, dexSha256, signatureBase64))
        pruneOldDexFiles(dir, keepName = dexName)
        Log.i(TAG, "Staged verified code patch build-$run (${dexBytes.size} bytes)")
    }

    /** 적용된 패치를 지우고 원본 APK 코드로 되돌린다. */
    fun clearPatch(context: Context) {
        val dir = File(context.applicationContext.filesDir, DIR_NAME)
        clearActivePatch(dir)
        rolledBackRun = 0
    }

    /** 새 프로세스에서 패치(또는 복구된 원본)를 로드하도록 `:restart` 프로세스를 거쳐 앱을 재시작한다. */
    fun restartApp(context: Context) {
        try {
            PatchRestartActivity.trigger(context)
        } catch (t: Throwable) {
            Log.w(TAG, "PatchRestartActivity launch failed; killing process directly", t)
            Process.killProcess(Process.myPid())
        }
    }

    internal fun evaluateBootstrap(
        dir: File,
        expectedBaseFingerprint: String,
        currentApkRun: Int,
        publicKey: PublicKey?,
    ): BootstrapDecision {
        val active = readActive(dir) ?: return BootstrapDecision.Skip("no active patch")
        if (publicKey == null) {
            return BootstrapDecision.Skip("signing public key missing", cleanup = false)
        }
        if (active.baseFingerprint != expectedBaseFingerprint) {
            return BootstrapDecision.Skip("base fingerprint changed (new APK installed)", cleanup = true)
        }
        if (currentApkRun > 0 && active.run <= currentApkRun) {
            return BootstrapDecision.Skip("base APK ($currentApkRun) is already >= patch (${active.run})", cleanup = true)
        }

        val boot = readBoot(dir, active.run)
        if (!boot.confirmed && boot.failures >= MAX_BOOT_FAILURES) {
            return BootstrapDecision.Rollback(active.run, "exceeded boot failure limit (${boot.failures})")
        }

        val dexFile = File(dir, active.dexName)
        if (!dexFile.isFile || dexFile.length() == 0L) {
            return BootstrapDecision.Rollback(active.run, "patch dex missing")
        }
        val dexBytes = dexFile.readBytes()
        if (!PatchSignature.verify(dexBytes, active.baseFingerprint, active.run, active.sha256, active.signatureBase64, publicKey)) {
            return BootstrapDecision.Rollback(active.run, "signature verification failed")
        }
        return BootstrapDecision.Load(active, dexFile, dexBytes, boot)
    }

    internal fun writeActive(dir: File, patch: ActivePatch) {
        dir.mkdirs()
        val json = JSONObject()
            .put("base", patch.baseFingerprint)
            .put("run", patch.run)
            .put("dex", patch.dexName)
            .put("sha256", patch.sha256)
            .put("sig", patch.signatureBase64)
            .toString()
        writeAtomic(File(dir, ACTIVE_FILE), json)
    }

    internal fun readActive(dir: File): ActivePatch? {
        val f = File(dir, ACTIVE_FILE)
        if (!f.isFile) return null
        return try {
            val o = JSONObject(f.readText())
            val base = o.optString("base")
            val run = o.optInt("run", 0)
            val dex = o.optString("dex")
            val sha = o.optString("sha256")
            val sig = o.optString("sig")
            if (base.isBlank() || run <= 0 || dex.isBlank() || sha.isBlank() || sig.isBlank()) null
            else ActivePatch(base, run, dex, sha, sig)
        } catch (_: Throwable) {
            null
        }
    }

    internal fun writeBoot(dir: File, state: BootState) {
        dir.mkdirs()
        val json = JSONObject()
            .put("run", state.run)
            .put("failures", state.failures)
            .put("confirmed", state.confirmed)
            .toString()
        writeAtomic(File(dir, BOOT_FILE), json)
    }

    internal fun readBoot(dir: File, expectedRun: Int): BootState {
        val f = File(dir, BOOT_FILE)
        if (!f.isFile) return BootState(expectedRun, failures = 0, confirmed = false)
        return try {
            val o = JSONObject(f.readText())
            if (o.optInt("run", 0) != expectedRun) BootState(expectedRun, failures = 0, confirmed = false)
            else BootState(expectedRun, o.optInt("failures", 0), o.optBoolean("confirmed", false))
        } catch (_: Throwable) {
            BootState(expectedRun, failures = 0, confirmed = false)
        }
    }

    private fun writeAtomic(target: File, text: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            tmp.delete()
        }
    }

    private fun clearFiles(dir: File) {
        if (!dir.isDirectory) return
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun pruneOldDexFiles(dir: File, keepName: String) {
        dir.listFiles()?.forEach { f ->
            if (f.name.startsWith("patch-") && f.name.endsWith(".dex") && f.name != keepName) {
                f.delete()
            }
        }
    }
}
