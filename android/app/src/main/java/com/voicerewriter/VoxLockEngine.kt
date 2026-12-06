package com.voicerewriter

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * VoxLock v2 온디바이스 실시간 타겟 화자 분리 엔진 (`arbazsiddiqui/voxlock`, Apache-2.0).
 *
 * 파이썬 레퍼런스 `voxlock/core.py` (v1.3.0)의 `Stream`·`fit_sample`·`loud_sample` 수치와
 * STFT 중심 반사 패딩, `WIN2` Overlap-Add, `GAIN = -0.5f` 복원을 1:1로 맞춘 구현이다.
 */
object VoxLockEngine {
    const val SR = 16_000
    const val HOP = 128
    const val NFFT = 512
    const val PAD = 256
    const val GAIN = -0.5f
    const val SAMPLE = 3 * SR // 48,000 samples (3.0s)

    private const val ENROLL_N_SIZE = 257 * 376 // 96,632 floats
    private const val KV_SIZE = 32 * 2 * 64 * 298 // 1,220,608 floats each
    private const val STATE_SIZE = 6 * 32 * 256 // 49,152 floats each
    private const val VOICE_MAGIC = 0x564C5632 // "VLV2"
    private const val TAG = "VoxLockEngine"
    private const val IO_BUF_BYTES = 65536
    private val EMPTY_FLOATS = FloatArray(0)

    /** Periodic Hann^2 합성 창 (voxlock `WIN2`). */
    val WIN2: FloatArray = FloatArray(NFFT) { i ->
        val w = 0.5 - 0.5 * cos(2.0 * PI * i / NFFT.toDouble())
        (w * w).toFloat()
    }

    /** `enroll.onnx` 실행 결과로 캐시되는 화자 조건 텐서. */
    class VoiceTensors(
        val enrollN: FloatArray,
        val k: FloatArray,
        val v: FloatArray,
    ) {
        init {
            require(enrollN.size == ENROLL_N_SIZE) { "invalid enroll_n size: ${enrollN.size}" }
            require(k.size == KV_SIZE) { "invalid k size: ${k.size}" }
            require(v.size == KV_SIZE) { "invalid v size: ${v.size}" }
        }

        fun writeTo(file: File) {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            FileOutputStream(tmp).channel.use { ch ->
                val bb = ByteBuffer.allocate(IO_BUF_BYTES).order(ByteOrder.BIG_ENDIAN)
                val fb = bb.asFloatBuffer()
                bb.putInt(VOICE_MAGIC)
                bb.putInt(enrollN.size)
                bb.putInt(k.size)
                bb.putInt(v.size)
                bb.flip()
                writeFully(ch, bb)
                writeFloatsBulk(ch, bb, fb, enrollN)
                writeFloatsBulk(ch, bb, fb, k)
                writeFloatsBulk(ch, bb, fb, v)
            }
            if (file.exists()) file.delete()
            check(tmp.renameTo(file)) { "failed to finalize ${file.name}" }
        }

        companion object {
            private fun writeFully(ch: FileChannel, bb: ByteBuffer) {
                while (bb.hasRemaining()) {
                    ch.write(bb)
                }
            }

            private fun writeFloatsBulk(ch: FileChannel, bb: ByteBuffer, fb: FloatBuffer, src: FloatArray) {
                val capFloats = bb.capacity() / 4
                var off = 0
                while (off < src.size) {
                    val n = min(src.size - off, capFloats)
                    fb.clear()
                    fb.put(src, off, n)
                    bb.clear()
                    bb.limit(n * 4)
                    writeFully(ch, bb)
                    off += n
                }
            }

            private fun readFully(ch: FileChannel, bb: ByteBuffer): Boolean {
                while (bb.hasRemaining()) {
                    val n = ch.read(bb)
                    if (n < 0) return false
                }
                return true
            }

            private fun readFloatsBulk(ch: FileChannel, bb: ByteBuffer, fb: FloatBuffer, dst: FloatArray): Boolean {
                val capFloats = bb.capacity() / 4
                var off = 0
                while (off < dst.size) {
                    val n = min(dst.size - off, capFloats)
                    bb.clear()
                    bb.limit(n * 4)
                    if (!readFully(ch, bb)) return false
                    fb.clear()
                    fb.limit(n)
                    fb.get(dst, off, n)
                    off += n
                }
                return true
            }

            fun readFrom(file: File): VoiceTensors? {
                if (!file.isFile || file.length() < 16L + (ENROLL_N_SIZE + KV_SIZE * 2L) * 4L) return null
                return runCatching {
                    FileInputStream(file).channel.use { ch ->
                        // 기존 DataOutputStream 포맷과 동일한 BIG_ENDIAN 64KB 청크 벌크 읽기로 254만 회 readInt 오버헤드를 제거한다.
                        val bb = ByteBuffer.allocate(IO_BUF_BYTES).order(ByteOrder.BIG_ENDIAN)
                        val fb = bb.asFloatBuffer()
                        bb.limit(16)
                        if (!readFully(ch, bb)) return@runCatching null
                        bb.flip()
                        if (bb.int != VOICE_MAGIC) return@runCatching null
                        val nLen = bb.int
                        val kLen = bb.int
                        val vLen = bb.int
                        if (nLen != ENROLL_N_SIZE || kLen != KV_SIZE || vLen != KV_SIZE) return@runCatching null
                        val en = FloatArray(nLen)
                        val kk = FloatArray(kLen)
                        val vv = FloatArray(vLen)
                        if (!readFloatsBulk(ch, bb, fb, en)) return@runCatching null
                        if (!readFloatsBulk(ch, bb, fb, kk)) return@runCatching null
                        if (!readFloatsBulk(ch, bb, fb, vv)) return@runCatching null
                        VoiceTensors(en, kk, vv)
                    }
                }.getOrNull()
            }
        }
    }

    /** 프레임 합성 러너 (ORT/QNN 모델 또는 단위 테스트용 더미 러너 주입). */
    abstract class ChunkRunner {
        /** QNN 컨텍스트 바이너리처럼 입력 청크 프레임 수(K)가 고정된 러너면 해당 값을 반환한다. */
        open val fixedFrames: Int? get() = null

        abstract fun run(
            seg: FloatArray,
            kFrames: Int,
            h: FloatArray,
            c: FloatArray,
            outFrames: FloatArray,
        )

        open fun close() {}
    }

    /** 함수형 빌더 헬퍼 (테스트 및 간단 래핑용). */
    inline fun chunkRunner(
        fixedFrames: Int? = null,
        crossinline block: (seg: FloatArray, kFrames: Int, h: FloatArray, c: FloatArray, outFrames: FloatArray) -> Unit,
    ): ChunkRunner = object : ChunkRunner() {
        override val fixedFrames: Int? get() = fixedFrames
        override fun run(seg: FloatArray, kFrames: Int, h: FloatArray, c: FloatArray, outFrames: FloatArray) =
            block(seg, kFrames, h, c, outFrames)
    }

    /**
     * VoxLock 3초 등록 샘플 추출 (`fit_sample` / `loud_sample`).
     * 최소 [SAMPLE] (3.0s) 이상이어야 하며, 초과 시 첫 30초 내에서 가장 음량이 큰 3초 구간을 선택한다.
     */
    fun fitSample(sample: FloatArray): FloatArray {
        require(sample.size >= SAMPLE) {
            "the voice sample must be at least 3 s long, got ${"%.2f".format(sample.size / SR.toFloat())} s"
        }
        if (sample.size == SAMPLE) return sample
        val within = min(sample.size, 30 * SR)
        val n = within / 160
        val w = (3.0 * SR / 160).toInt() // 300
        if (n <= w) return sample.copyOfRange(0, SAMPLE)

        val e = DoubleArray(n) { blk ->
            val base = blk * 160
            var s = 0.0
            for (i in 0 until 160) {
                val x = sample[base + i].toDouble()
                s += x * x
            }
            s / 160.0
        }
        var winSum = 0.0
        for (i in 0 until w) winSum += e[i]
        var bestSum = winSum
        var bestIdx = 0
        for (i in 1..(n - w)) {
            winSum += e[i + w - 1] - e[i - 1]
            if (winSum > bestSum) {
                bestSum = winSum
                bestIdx = i
            }
        }
        val st = bestIdx * 160
        return sample.copyOfRange(st, st + SAMPLE)
    }

    /**
     * `enroll.onnx`에 3초(48,000) 샘플을 한 번 통과시켜 [VoiceTensors]를 생성한다.
     * 등록 완료 직후 세션은 닫고 결과 텐서만 디스크/메모리에 유지한다.
     */
    fun computeEnrollment(enrollOnnx: File, sample48k: FloatArray): VoiceTensors {
        val fitted = fitSample(sample48k)
        val env = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { opts ->
            opts.setIntraOpNumThreads(2)
            opts.addConfigEntry("session.intra_op.allow_spinning", "0")
            env.createSession(enrollOnnx.absolutePath, opts).use { session ->
                val inp = OnnxTensor.createTensor(env, FloatBuffer.wrap(fitted), longArrayOf(1L, SAMPLE.toLong()))
                try {
                    session.run(mapOf("enroll" to inp)).use { out ->
                        val en = FloatArray(ENROLL_N_SIZE)
                        val kk = FloatArray(KV_SIZE)
                        val vv = FloatArray(KV_SIZE)
                        (out[0] as OnnxTensor).floatBuffer.get(en)
                        (out[1] as OnnxTensor).floatBuffer.get(kk)
                        (out[2] as OnnxTensor).floatBuffer.get(vv)
                        return VoiceTensors(en, kk, vv)
                    }
                } finally {
                    inp.close()
                }
            }
        }
    }

    /** `chunk_int8.onnx`를 감싸는 스트리밍 세션 핸들. */
    class ChunkModel private constructor(
        private val env: OrtEnvironment,
        private val session: OrtSession,
    ) {
        private val lock = Any()
        @Volatile private var closed = false

        fun createRunner(voice: VoiceTensors): ChunkRunner {
            // 등록 텐서는 스트림 생명주기 동안 불변이므로 ORT 텐서 3개를 한 번만 만들어 재사용한다.
            val enTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(voice.enrollN), longArrayOf(257L, 376L))
            val kTensor = try {
                OnnxTensor.createTensor(env, FloatBuffer.wrap(voice.k), longArrayOf(32L, 2L, 64L, 298L))
            } catch (t: Throwable) {
                runCatching { enTensor.close() }
                throw t
            }
            val vTensor = try {
                OnnxTensor.createTensor(env, FloatBuffer.wrap(voice.v), longArrayOf(32L, 2L, 298L, 64L))
            } catch (t: Throwable) {
                runCatching { kTensor.close() }
                runCatching { enTensor.close() }
                throw t
            }

            return object : ChunkRunner() {
                private var runnerClosed = false

                override fun run(
                    seg: FloatArray,
                    kFrames: Int,
                    h: FloatArray,
                    c: FloatArray,
                    outFrames: FloatArray,
                ) {
                    synchronized(lock) {
                        if (closed || runnerClosed) return
                        val wavT = OnnxTensor.createTensor(env, FloatBuffer.wrap(seg), longArrayOf(1L, seg.size.toLong()))
                        val hT = OnnxTensor.createTensor(env, FloatBuffer.wrap(h), longArrayOf(6L, 32L, 256L))
                        val cT = OnnxTensor.createTensor(env, FloatBuffer.wrap(c), longArrayOf(6L, 32L, 256L))
                        try {
                            val feeds = mapOf(
                                "wav" to wavT,
                                "enroll_n" to enTensor,
                                "k" to kTensor,
                                "v" to vTensor,
                                "h" to hT,
                                "c" to cT,
                            )
                            session.run(feeds).use { out ->
                                (out[0] as OnnxTensor).floatBuffer.get(outFrames)
                                (out[1] as OnnxTensor).floatBuffer.get(h)
                                (out[2] as OnnxTensor).floatBuffer.get(c)
                            }
                        } finally {
                            wavT.close()
                            hT.close()
                            cT.close()
                        }
                    }
                }

                override fun close() {
                    synchronized(lock) {
                        if (runnerClosed) return
                        runnerClosed = true
                        runCatching { enTensor.close() }
                        runCatching { kTensor.close() }
                        runCatching { vTensor.close() }
                    }
                }
            }
        }

        fun close() {
            synchronized(lock) {
                if (closed) return
                closed = true
                runCatching { session.close() }
            }
        }

        companion object {
            fun open(chunkOnnx: File): ChunkModel? {
                if (!chunkOnnx.isFile || chunkOnnx.length() == 0L) return null
                return try {
                    val env = OrtEnvironment.getEnvironment()
                    val session = OrtSession.SessionOptions().use { opts ->
                        opts.setIntraOpNumThreads(2)
                        opts.addConfigEntry("session.intra_op.allow_spinning", "0")
                        env.createSession(chunkOnnx.absolutePath, opts)
                    }
                    Log.i(TAG, "loaded VoxLock chunk model; inputs=${session.inputNames}")
                    ChunkModel(env, session)
                } catch (e: Exception) {
                    Log.e(TAG, "failed to load VoxLock chunk model", e)
                    null
                }
            }
        }
    }

    /**
     * `voxlock.core.Stream` 스트리밍 래퍼.
     *
     * 임의 길이의 16kHz 청크를 [push]하면 24ms 지연 뒤 분리된 오디오가 반환되고,
     * [flush]를 호출하면 남은 샘플까지 반환해 총 출력 샘플 수 == 총 입력 샘플 수를 보장한다.
     */
    class Stream(private val runner: ChunkRunner) {
        private val h = FloatArray(STATE_SIZE)
        private val c = FloatArray(STATE_SIZE)
        private var head = FloatArray(PAD + 512)
        private var headLen = 0
        private var bufInitialized = false
        private var buf = EMPTY_FLOATS
        private var bufRead = 0
        private var bufWrite = 0
        private val ola = FloatArray(NFFT)
        private val env = FloatArray(NFFT)
        private var olaWork = FloatArray(NFFT + HOP * 4)
        private var envWork = FloatArray(NFFT + HOP * 4)
        private var segScratch = EMPTY_FLOATS
        private var framesOutScratch = EMPTY_FLOATS
        private var dropped = 0
        private var nIn = 0
        private var nOut = 0

        fun push(chunk: FloatArray, framesPerRun: Int = 100): FloatArray =
            pushSlice(chunk, chunk.size, framesPerRun)

        /** 재사용 버퍼의 앞 [length] 샘플만 복사 없이 바로 스트림에 밀어 넣는다. */
        internal fun pushSlice(chunk: FloatArray, length: Int, framesPerRun: Int = 100): FloatArray {
            val safeLen = length.coerceIn(0, chunk.size)
            if (safeLen == 0) return EMPTY_FLOATS
            nIn += safeLen
            if (!bufInitialized) {
                if (headLen + safeLen > head.size) {
                    head = head.copyOf(max(head.size * 2, headLen + safeLen))
                }
                chunk.copyInto(head, headLen, 0, safeLen)
                headLen += safeLen
                if (headLen <= PAD) return EMPTY_FLOATS
                // torch.stft 중심 반사 패딩: head[PAD downTo 1] + head
                bufInitialized = true
                ensureBufSpace(PAD + headLen)
                for (i in 0 until PAD) buf[i] = head[PAD - i]
                head.copyInto(buf, PAD, 0, headLen)
                bufRead = 0
                bufWrite = PAD + headLen
                head = EMPTY_FLOATS
                headLen = 0
                dropped = PAD
            } else {
                ensureBufSpace(safeLen)
                chunk.copyInto(buf, bufWrite, 0, safeLen)
                bufWrite += safeLen
            }
            val y = runReady(framesPerRun)
            nOut += y.size
            return y
        }

        fun flush(): FloatArray {
            if (!bufInitialized) {
                // 전체 입력이 PAD(256 샘플 = 16ms) 이하일 때
                val remaining = if (headLen == 0) EMPTY_FLOATS else head.copyOf(headLen)
                head = EMPTY_FLOATS
                headLen = 0
                nOut += remaining.size
                runner.close()
                return remaining
            }
            val curLen = bufWrite - bufRead
            val refLen = min(PAD, max(0, curLen - 1))
            ensureBufSpace(refLen + NFFT)
            val srcEnd = bufWrite
            for (i in 0 until refLen) {
                buf[bufWrite++] = buf[srcEnd - 2 - i]
            }
            var xLen = bufWrite - bufRead
            if (xLen < NFFT) {
                val padZeros = NFFT - xLen
                ensureBufSpace(padZeros)
                buf.fill(0f, bufWrite, bufWrite + padZeros)
                bufWrite += padZeros
                xLen = NFFT
            }
            val nfr = 1 + (xLen - NFFT) / HOP
            val needLen = (nfr - 1) * HOP + NFFT
            if (xLen < needLen) {
                val padZeros = needLen - xLen
                ensureBufSpace(padZeros)
                buf.fill(0f, bufWrite, bufWrite + padZeros)
                bufWrite += padZeros
            }
            val yReady = runReady(100)
            val remLen = bufWrite - bufRead
            val fixed = runner.fixedFrames
            val yRem = if (fixed != null && remLen >= NFFT) {
                val rem = 1 + (remLen - NFFT) / HOP
                val segLen = (fixed - 1) * HOP + NFFT
                val seg = obtainSegScratch(segLen)
                val copyN = min(remLen, segLen)
                buf.copyInto(seg, 0, bufRead, bufRead + copyN)
                if (copyN < segLen) seg.fill(0f, copyN, segLen)
                val framesOut = obtainFramesOutScratch(fixed * NFFT)
                runner.run(seg, fixed, h, c, framesOut)
                olaStep(framesOut, rem)
            } else {
                EMPTY_FLOATS
            }
            val needOut = max(0, nIn - nOut)
            val outLen = min(yReady.size + yRem.size + NFFT, needOut)
            val out = FloatArray(outLen)
            var pos = 0
            if (pos < outLen && yReady.isNotEmpty()) {
                val n = min(yReady.size, outLen - pos)
                yReady.copyInto(out, pos, 0, n)
                pos += n
            }
            if (pos < outLen && yRem.isNotEmpty()) {
                val n = min(yRem.size, outLen - pos)
                yRem.copyInto(out, pos, 0, n)
                pos += n
            }
            if (pos < outLen) {
                val n = outLen - pos
                for (i in 0 until n) {
                    val e = if (env[i] > 1e-11f) env[i] else 1.0f
                    out[pos + i] = (ola[i] / e) * GAIN
                }
            }
            nOut += out.size
            bufInitialized = false
            buf = EMPTY_FLOATS
            bufRead = 0
            bufWrite = 0
            runner.close()
            return out
        }

        fun close() {
            runner.close()
        }

        private fun ensureBufSpace(add: Int) {
            val rem = bufWrite - bufRead
            if (buf.size - bufWrite >= add) return
            if (bufRead > 0 && buf.size - rem >= add) {
                buf.copyInto(buf, 0, bufRead, bufWrite)
                bufRead = 0
                bufWrite = rem
                return
            }
            var newCap = max(buf.size, 4096)
            while (newCap < rem + add) newCap *= 2
            val next = FloatArray(newCap)
            if (rem > 0) buf.copyInto(next, 0, bufRead, bufWrite)
            buf = next
            bufRead = 0
            bufWrite = rem
        }

        private fun obtainSegScratch(size: Int): FloatArray {
            if (segScratch.size != size) segScratch = FloatArray(size)
            return segScratch
        }

        private fun obtainFramesOutScratch(size: Int): FloatArray {
            if (framesOutScratch.size != size) framesOutScratch = FloatArray(size)
            return framesOutScratch
        }

        private fun runReady(framesPerRun: Int): FloatArray {
            var firstOut: FloatArray? = null
            var chunksOut: ArrayList<FloatArray>? = null
            val fixed = runner.fixedFrames
            while (bufInitialized) {
                val rem = bufWrite - bufRead
                if (rem < NFFT) break
                val avail = 1 + (rem - NFFT) / HOP
                if (fixed != null && avail < fixed) break
                val k = fixed ?: min(framesPerRun, avail)
                val segLen = (k - 1) * HOP + NFFT
                val seg = obtainSegScratch(segLen)
                buf.copyInto(seg, 0, bufRead, bufRead + segLen)
                val framesOut = obtainFramesOutScratch(k * NFFT)
                runner.run(seg, k, h, c, framesOut)
                val emit = olaStep(framesOut, k)
                if (emit.isNotEmpty()) {
                    if (firstOut == null) {
                        firstOut = emit
                    } else {
                        val list = chunksOut ?: ArrayList<FloatArray>(4).also {
                            it.add(firstOut)
                            chunksOut = it
                        }
                        list.add(emit)
                    }
                }
            }
            val list = chunksOut ?: return firstOut ?: EMPTY_FLOATS
            var total = 0
            for (cOut in list) total += cOut.size
            val merged = FloatArray(total)
            var off = 0
            for (cOut in list) {
                cOut.copyInto(merged, off)
                off += cOut.size
            }
            return merged
        }

        private fun olaStep(framesOut: FloatArray, emitFrames: Int): FloatArray {
            val done = emitFrames * HOP
            val workLen = NFFT + done
            if (olaWork.size < workLen) {
                olaWork = FloatArray(workLen)
                envWork = FloatArray(workLen)
            }
            ola.copyInto(olaWork, 0, 0, NFFT)
            olaWork.fill(0f, NFFT, workLen)
            env.copyInto(envWork, 0, 0, NFFT)
            envWork.fill(0f, NFFT, workLen)

            for (j in 0 until emitFrames) {
                val baseOut = j * HOP
                val baseFr = j * NFFT
                for (idx in 0 until NFFT) {
                    olaWork[baseOut + idx] += framesOut[baseFr + idx]
                    envWork[baseOut + idx] += WIN2[idx]
                }
            }
            olaWork.copyInto(ola, 0, done, workLen)
            envWork.copyInto(env, 0, done, workLen)
            bufRead += done
            if (bufRead == bufWrite) {
                bufRead = 0
                bufWrite = 0
            }

            val cut = min(dropped, done)
            dropped -= cut
            val emitLen = done - cut
            if (emitLen <= 0) return EMPTY_FLOATS
            return FloatArray(emitLen) { i ->
                val idx = cut + i
                val e = if (envWork[idx] > 1e-11f) envWork[idx] else 1.0f
                (olaWork[idx] / e) * GAIN
            }
        }
    }
}
