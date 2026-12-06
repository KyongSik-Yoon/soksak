package com.voicerewriter

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import java.io.File
import java.lang.ref.WeakReference

/**
 * VoxLock v2 고정 청크(K=25, 200ms) 모델을 Qualcomm QNN HTP (`libQnnHtp.so`, QAIRT 2.40)에서
 * 직접 실행하는 JNI 래퍼. `onnxruntime-android-qnn` 대신 앱에 이미 포함된 `qnn-runtime:2.40.0`과
 * `libvoxlock_qnn.so`를 사용해 QAIRT SDK 버전을 그대로 정렬한다.
 */
object VoxLockQnn {
    private const val TAG = "VoxLockQnn"
    const val FIXED_FRAMES = 25
    const val FIXED_SEG_LEN = (FIXED_FRAMES - 1) * VoxLockEngine.HOP + VoxLockEngine.NFFT // 3584

    @Volatile private var loaded = false
    @Volatile private var adspPathSet = false

    private fun ensureLoaded(nativeLibDir: String? = null): Boolean {
        if (loaded) return true
        synchronized(this) {
            if (loaded) return true
            try {
                System.loadLibrary("voxlock_qnn")
                loaded = true
                return true
            } catch (t: Throwable) {
                if (!nativeLibDir.isNullOrBlank()) {
                    val direct = File(nativeLibDir, "libvoxlock_qnn.so")
                    if (direct.isFile) {
                        try {
                            System.load(direct.absolutePath)
                            loaded = true
                            return true
                        } catch (t2: Throwable) {
                            Log.i(TAG, "libvoxlock_qnn direct load failed: ${t2.message}")
                        }
                    }
                }
                Log.i(TAG, "libvoxlock_qnn unavailable, using CPU fallback: ${t.message}")
                return false
            }
        }
    }

    val isAvailable: Boolean get() = ensureLoaded()

    /** 프로세스 크래시 등으로 `.npu-loading`/`.npu-failed`가 남았을 때 사용자 수동 토글 시 초기화한다. */
    fun resetGuard(modelsDir: File) {
        val guardDir = File(modelsDir, "qnn-guard")
        File(guardDir, ".npu-loading").delete()
        File(guardDir, ".npu-failed").delete()
    }

    fun open(context: Context, binFile: File): Model? {
        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        if (!ensureLoaded(nativeLibDir) || !binFile.isFile || binFile.length() == 0L) return null
        val parent = binFile.parentFile ?: return null
        val guardDir = File(parent, "qnn-guard").apply { mkdirs() }
        val guard = NpuLoadGuard(guardDir, AppUpdater.installedVersionCode(context))
        try {
            guard.begin()
        } catch (e: IllegalStateException) {
            Log.w(TAG, e.message ?: "VoxLock NPU blocked by load guard")
            return null
        }

        if (!adspPathSet) {
            synchronized(OnDeviceStt.adspEnvLock) {
                if (!adspPathSet) {
                    runCatching { OfflineRecognizer.prependAdspLibraryPath(nativeLibDir) }
                    runCatching { nativePrependAdspPath(nativeLibDir) }
                    adspPathSet = true
                }
            }
        }

        val handle = try {
            nativeOpen(binFile.absolutePath)
        } finally {
            guard.end()
        }
        if (handle == 0L) {
            Log.w(TAG, "nativeOpen returned 0 for ${binFile.name}")
            return null
        }
        return Model(handle)
    }

    class Model internal constructor(handle: Long) {
        private val lock = Any()
        @Volatile private var nativeHandle = handle
        // 동일 불변 VoiceTensors 인스턴스 재사용 시 10MB 등록 텐서 재전송·FP16 재변환을 건너뛴다.
        private var boundVoiceRef: WeakReference<VoxLockEngine.VoiceTensors>? = null

        fun createRunner(voice: VoxLockEngine.VoiceTensors): VoxLockEngine.ChunkRunner? {
            val bound = synchronized(lock) {
                val hdl = nativeHandle
                if (hdl == 0L) {
                    false
                } else {
                    val reuse = boundVoiceRef?.get() === voice
                    val ok = if (reuse) {
                        nativeBindStream(hdl, null, null, null, true)
                    } else {
                        nativeBindStream(hdl, voice.enrollN, voice.k, voice.v, true)
                    }
                    if (ok && !reuse) boundVoiceRef = WeakReference(voice)
                    if (!ok && reuse) {
                        // 예외적으로 네이티브 바인딩 캐시가 무효화됐으면 전체 업로드로 재시도한다.
                        val retry = nativeBindStream(hdl, voice.enrollN, voice.k, voice.v, true)
                        if (retry) boundVoiceRef = WeakReference(voice)
                        retry
                    } else {
                        ok
                    }
                }
            }
            if (!bound) return null

            return object : VoxLockEngine.ChunkRunner() {
                override val fixedFrames: Int get() = FIXED_FRAMES
                private var ended = false
                private var loggedFailure = false

                override fun run(
                    seg: FloatArray,
                    kFrames: Int,
                    h: FloatArray,
                    c: FloatArray,
                    outFrames: FloatArray,
                ) {
                    if (ended || kFrames != FIXED_FRAMES || seg.size != FIXED_SEG_LEN) {
                        passthrough(seg, kFrames, outFrames)
                        return
                    }
                    val rc = synchronized(lock) {
                        val hdl = nativeHandle
                        if (hdl == 0L) -1 else nativeStep(hdl, seg, outFrames)
                    }
                    if (rc != 0) {
                        if (!loggedFailure) {
                            loggedFailure = true
                            Log.e(TAG, "nativeStep failed (rc=$rc); passing audio through untouched")
                        }
                        passthrough(seg, kFrames, outFrames)
                    }
                }

                override fun close() {
                    if (ended) return
                    ended = true
                    synchronized(lock) {
                        val hdl = nativeHandle
                        if (hdl != 0L) nativeEndStream(hdl)
                    }
                }
            }
        }

        fun close() {
            synchronized(lock) {
                val hdl = nativeHandle
                if (hdl != 0L) {
                    nativeHandle = 0L
                    boundVoiceRef = null
                    nativeClose(hdl)
                }
            }
        }
    }

    private fun passthrough(seg: FloatArray, kFrames: Int, outFrames: FloatArray) {
        val maxFrames = if (seg.size >= VoxLockEngine.NFFT) 1 + (seg.size - VoxLockEngine.NFFT) / VoxLockEngine.HOP else 0
        val usable = minOf(kFrames, maxFrames)
        for (j in 0 until usable) {
            val baseSeg = j * VoxLockEngine.HOP
            val baseOut = j * VoxLockEngine.NFFT
            for (i in 0 until VoxLockEngine.NFFT) {
                outFrames[baseOut + i] = seg[baseSeg + i] * (VoxLockEngine.WIN2[i] / VoxLockEngine.GAIN)
            }
        }
    }

    @JvmStatic private external fun nativePrependAdspPath(nativeLibDir: String)
    @JvmStatic private external fun nativeOpen(binPath: String): Long
    @JvmStatic private external fun nativeBindStream(
        handle: Long,
        enrollN: FloatArray?,
        k: FloatArray?,
        v: FloatArray?,
        burstPerf: Boolean,
    ): Boolean
    @JvmStatic private external fun nativeStep(handle: Long, seg: FloatArray, outFrames: FloatArray): Int
    @JvmStatic private external fun nativeEndStream(handle: Long)
    @JvmStatic private external fun nativeClose(handle: Long)
}
