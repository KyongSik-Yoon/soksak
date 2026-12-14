package com.voicerewriter

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.EnumMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/** 실시간 Voice Lock 유사도 테스트 측정 결과(top-level 및 [VoiceLockManager.LiveVoiceProbe] 양쪽 호환). */
typealias LiveVoiceProbe = VoiceLockManager.LiveVoiceProbe

/**
 * 내 목소리 학습 프로필과 온디바이스 화자 게이트/음성 분리 모델을 관리한다.
 *
 * 모델:
 * - `campplus.onnx` (~27MB, Apache-2.0): 평상시 초경량 CPU 화자 게이팅
 * - `voxlock_enroll.onnx` (~21MB, Apache-2.0): 내 목소리 등록 텐서 생성 (등록 시 1회 실행)
 * - Snapdragon QNN 지원 기기([NpuSupport]): `voxlock_chunk_qnn_<soc>.bin` (~45MB, Apache-2.0) — NPU 수동 분리
 * - 기타 기기(CPU 폴백): `voxlock_chunk_int8.onnx` (~57MB, Apache-2.0) — CPU 수동 분리
 */
object VoiceLockManager {
    private const val TAG = "VoiceLockManager"

    const val CAMPPLUS_FILE = "campplus.onnx"
    const val ENROLL_FILE = "voxlock_enroll.onnx"
    const val CHUNK_FILE = "voxlock_chunk_int8.onnx"

    /**
     * 내장 마이크와 블루투스·외부 마이크(협대역 SCO/BLE·헤드셋 등)의 스펙트럼 차이를 분리 보관하기 위한 프로필 슬롯.
     * [BUILTIN]은 기존 파일명을 그대로 유지해 하위 호환을 보장한다.
     */
    enum class ProfileSlot(
        val id: String,
        val embFile: String,
        val voxFile: String,
        val rawFile: String,
    ) {
        BUILTIN("builtin", "speaker_emb.bin", "voxlock_voice.bin", "enroll_raw.wav"),
        EXTERNAL("external", "speaker_emb_ext.bin", "voxlock_voice_ext.bin", "enroll_raw_ext.wav"),
    }

    private const val MIN_MODEL_BYTES = 1_000_000L
    private const val MAGIC_EMB = 0x534B4531 // "SKE1"

    fun qnnChunkFileName(soc: String): String = "voxlock_chunk_qnn_${soc.lowercase()}.bin"

    val MODEL_FILE_NAMES = listOf(
        CAMPPLUS_FILE,
        ENROLL_FILE,
        CHUNK_FILE,
        qnnChunkFileName(NpuSupport.SM8850),
        qnnChunkFileName(NpuSupport.SM8750),
    )

    private data class RemoteAsset(val fileName: String, val url: String, val approxBytes: Long)

    private val BASE_ASSETS = listOf(
        RemoteAsset(
            CAMPPLUS_FILE,
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx",
            27_000_000L,
        ),
        RemoteAsset(
            ENROLL_FILE,
            "https://huggingface.co/arbazsiddiqui/voxlock/resolve/2413b292bc2c337bfc19a9802aaf3e011e68e9c4/onnx/v2/enroll.onnx",
            21_000_000L,
        ),
    )

    private val CPU_CHUNK_ASSET = RemoteAsset(
        CHUNK_FILE,
        "https://huggingface.co/arbazsiddiqui/voxlock/resolve/2413b292bc2c337bfc19a9802aaf3e011e68e9c4/onnx/v2/chunk_int8.onnx",
        57_000_000L,
    )

    private fun qnnChunkAsset(soc: String): RemoteAsset {
        val name = qnnChunkFileName(soc)
        return RemoteAsset(
            name,
            "https://github.com/${AppUpdater.REPO}/releases/download/model-qnn-voxlock-${soc.lowercase()}/$name",
            45_000_000L,
        )
    }

    private fun activeAssets(soc: String? = NpuSupport.soc): List<RemoteAsset> =
        BASE_ASSETS + if (soc != null) qnnChunkAsset(soc) else CPU_CHUNK_ASSET

    internal fun activeFileNamesFor(soc: String?): List<String> =
        activeAssets(soc).map { it.fileName }

    private val embedderLock = Any()
    private val streamLock = Any()
    private val activeEmbedderUsers = AtomicInteger(0)
    private val activeStreamUsers = AtomicInteger(0)
    @Volatile private var cachedEmbedder: CampPlusEmbedder? = null
    @Volatile private var cachedChunkModel: VoxLockEngine.ChunkModel? = null
    @Volatile private var cachedQnnModel: VoxLockQnn.Model? = null
    private val cachedEmbeddings = EnumMap<ProfileSlot, FloatArray>(ProfileSlot::class.java)
    private val cachedVoices = EnumMap<ProfileSlot, VoxLockEngine.VoiceTensors>(ProfileSlot::class.java)

    fun modelsDir(context: Context): File =
        File(File(context.filesDir, "models"), "voicelock").apply { mkdirs() }

    fun profileDir(context: Context): File =
        File(context.filesDir, "voicelock").apply { mkdirs() }

    fun modelFile(context: Context, name: String): File = File(modelsDir(context), name)

    fun isModelsReady(context: Context): Boolean =
        activeAssets().all { asset ->
            val f = modelFile(context, asset.fileName)
            f.isFile && f.length() > MIN_MODEL_BYTES
        }

    fun hasProfile(context: Context, slot: ProfileSlot = ProfileSlot.BUILTIN): Boolean {
        val dir = profileDir(context)
        val emb = File(dir, slot.embFile)
        val vox = File(dir, slot.voxFile)
        return emb.isFile && emb.length() >= 8L + CampPlusEmbedder.EMBEDDING_DIM * 4L &&
            vox.isFile && vox.length() > 1_000_000L
    }

    /** 내장 또는 외부 마이크 슬롯 중 하나 이상 등록돼 있는지 반환한다. */
    fun hasAnyProfile(context: Context): Boolean =
        hasProfile(context, ProfileSlot.BUILTIN) || hasProfile(context, ProfileSlot.EXTERNAL)

    /**
     * 희망 슬롯([preferred])이 준비돼 있으면 우선 선택하고, 미등록 시 반대 슬롯으로 폴백한다.
     * 둘 다 없으면 null.
     */
    internal fun resolveSlot(preferred: ProfileSlot, hasSlot: (ProfileSlot) -> Boolean): ProfileSlot? {
        if (hasSlot(preferred)) return preferred
        val fallback = if (preferred == ProfileSlot.EXTERNAL) ProfileSlot.BUILTIN else ProfileSlot.EXTERNAL
        return if (hasSlot(fallback)) fallback else null
    }

    fun canGate(context: Context): Boolean = isModelsReady(context) && hasAnyProfile(context)

    fun canIsolate(context: Context): Boolean = isModelsReady(context) && hasAnyProfile(context)

    /** 기기에 맞는 Voice Lock 모델(3종)을 순차 다운로드하고 총합 진행률(0..1)을 보고한다. */
    suspend fun downloadModels(context: Context, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        if (isModelsReady(context)) {
            onProgress(1f)
            return@withContext
        }
        val assets = activeAssets()
        val totalBytes = assets.sumOf { it.approxBytes }.toDouble()
        var doneBytes = 0.0
        for (asset in assets) {
            val target = modelFile(context, asset.fileName)
            if (target.isFile && target.length() > MIN_MODEL_BYTES) {
                doneBytes += asset.approxBytes
                onProgress((doneBytes / totalBytes).toFloat().coerceIn(0f, 1f))
                continue
            }
            ModelDownloader.fetch(asset.url, target) { p ->
                val cur = (doneBytes + p * asset.approxBytes) / totalBytes
                onProgress(cur.toFloat().coerceIn(0f, 1f))
            }
            doneBytes += asset.approxBytes
            onProgress((doneBytes / totalBytes).toFloat().coerceIn(0f, 1f))
        }
    }

    /** 모델 및 다운로드 잔여 사이드카를 삭제하고 캐시 세션을 닫는다. */
    suspend fun deleteModels(context: Context): Long = withContext(Dispatchers.IO) {
        closeSessions()
        var freed = 0L
        for (name in MODEL_FILE_NAMES) {
            freed += ModelDownloader.deleteWithSidecars(modelFile(context, name))
        }
        runCatching { File(modelsDir(context), "qnn-guard").deleteRecursively() }
        freed
    }

    /** 지정 슬롯의 등록된 내 목소리 데이터(임베딩, VoxLock 텐서, 원본 녹음)를 지운다. */
    fun clearProfile(context: Context, slot: ProfileSlot = ProfileSlot.BUILTIN) {
        synchronized(embedderLock) { cachedEmbeddings.remove(slot) }
        synchronized(streamLock) { cachedVoices.remove(slot) }
        val dir = profileDir(context)
        listOf(slot.embFile, slot.voxFile, slot.rawFile).forEach { name ->
            runCatching { File(dir, name).delete() }
        }
    }

    /** 내장·외부 모든 슬롯의 등록된 목소리 프로필을 삭제한다. */
    fun clearAllProfiles(context: Context) {
        for (slot in ProfileSlot.values()) {
            clearProfile(context, slot)
        }
    }

    /** 실시간 Voice Lock 테스트 미터 1회 측정값. */
    data class LiveVoiceProbe(
        val similarity: Float,
        val rmsDb: Float,
        val clipped: Boolean,
        val speech: Boolean,
        val routedDevice: String = "",
        val routedExternal: Boolean = false,
    )

    /** 등록 문구 녹음 하나: 원본, 말소리만 모은 것, 그 CAM++ 임베딩. */
    class EnrollClip(val raw: ShortArray, val voiced: FloatArray, val embedding: FloatArray)

    /** 녹음 [index]가 나머지 녹음과 덜 닮아 그것만 다시 받아야 한다. */
    class InconsistentClipException(val index: Int, val similarity: Float) :
        IllegalArgumentException("Clip ${index + 1} does not match the others (similarity %.2f)".format(similarity))

    /**
     * 등록 문구 녹음 하나를 바로 검사한다: 말소리가 [VoiceEnrollment.MIN_CLIP_VOICED_S] 이상이고 임베딩이 나와야 한다.
     * 아니면 [IllegalArgumentException]/[IllegalStateException] — 화면이 그 문구만 다시 받는다.
     */
    suspend fun prepareClip(context: Context, samples: ShortArray): EnrollClip = withContext(Dispatchers.IO) {
        check(isModelsReady(context)) { "Voice lock models are not downloaded yet." }
        val voiced = voicedOf(context, WavIo.toFloats(samples))
        require(voiced.size >= (VoiceEnrollment.MIN_CLIP_VOICED_S * VoxLockEngine.SR).toInt()) {
            "Didn't catch enough of your voice. Please read the phrase again."
        }
        val embedder = retainEmbedder(context)
            ?: throw IllegalStateException("Could not initialize speaker embedding model.")
        val emb = try {
            embedder.embed(voiced)
                ?: throw IllegalStateException("Could not extract your voice signature. Please speak a little louder.")
        } finally {
            releaseEmbedder()
        }
        EnrollClip(samples, voiced, emb)
    }

    /**
     * 문구별 녹음([prepareClip] 결과)을 하나의 프로필로 등록한다. CAM++ 임베딩은 녹음별 임베딩의 평균이고,
     * VoxLock 조건 텐서(입력이 3초 고정이라 평균을 낼 수 없음)는 그 평균에 가장 가까운 3초 말소리 구간으로 만든다.
     * 한 녹음이 나머지와 덜 닮으면 [InconsistentClipException] — 기존 프로필은 그대로 둔다.
     */
    suspend fun enrollFromClips(
        context: Context,
        clips: List<EnrollClip>,
        slot: ProfileSlot = ProfileSlot.BUILTIN,
    ) = withContext(Dispatchers.IO) {
        check(isModelsReady(context)) { "Voice lock models are not downloaded yet." }
        require(clips.isNotEmpty()) { "No recordings." }
        val embs = clips.map { it.embedding }
        // Per-clip numbers so one enrollment shows how much room the 0.8 s floor and the
        // consistency cut-off leave for this voice.
        val sims = VoiceEnrollment.similarityToOthers(embs)
        Log.i(
            TAG,
            "enrollment consistency (keep >= %.2f): ".format(VoiceEnrollment.CONSISTENCY_MIN) +
                clips.indices.joinToString(", ") { i ->
                    "clip ${i + 1} %.1fs speech".format(clips[i].voiced.size / VoxLockEngine.SR.toFloat()) +
                        (sims.getOrNull(i)?.let { " sim %.2f".format(it) } ?: "")
                },
        )
        val worst = VoiceEnrollment.leastConsistent(embs)
        if (worst != null && worst.similarity < VoiceEnrollment.CONSISTENCY_MIN) {
            throw InconsistentClipException(worst.index, worst.similarity)
        }
        val mean = VoiceEnrollment.mean(embs)

        val voicedLen = clips.sumOf { it.voiced.size }
        require(voicedLen >= VoxLockEngine.SAMPLE) {
            "Not enough clear speech captured (need at least 3 seconds of your voice). Please try again in a quiet spot."
        }
        val voiced = FloatArray(voicedLen)
        var off = 0
        for (c in clips) { c.voiced.copyInto(voiced, off); off += c.voiced.size }

        val embedder = retainEmbedder(context)
            ?: throw IllegalStateException("Could not initialize speaker embedding model.")
        val start = try {
            VoiceEnrollment.bestWindowStart(voiced.size, VoxLockEngine.SAMPLE, VoxLockEngine.SR / 2, 40) { st ->
                embedder.embed(voiced, st, VoxLockEngine.SAMPLE)?.let { VoiceEnrollment.cosine(it, mean) }
            }
        } finally {
            releaseEmbedder()
        }
        val fitted = if (start != null) voiced.copyOfRange(start, start + VoxLockEngine.SAMPLE) else VoxLockEngine.fitSample(voiced)
        val voiceTensors = VoxLockEngine.computeEnrollment(modelFile(context, ENROLL_FILE), fitted)

        val raw = ShortArray(clips.sumOf { it.raw.size })
        off = 0
        for (c in clips) { c.raw.copyInto(raw, off); off += c.raw.size }

        val dir = profileDir(context)
        writeEmbedding(File(dir, slot.embFile), mean)
        voiceTensors.writeTo(File(dir, slot.voxFile))
        WavIo.write(File(dir, slot.rawFile), raw)

        synchronized(embedderLock) { cachedEmbeddings[slot] = mean }
        synchronized(streamLock) { cachedVoices[slot] = voiceTensors }
        Log.i(TAG, "enrolled voice profile (slot=${slot.id}) from ${clips.size} clips (${voicedLen / VoxLockEngine.SR.toFloat()}s speech)")
    }

    /**
     * 기존 등록 프로필 임베딩에 새 환경(근접/차량 등) 발화 샘플의 임베딩을 L2 정규화 가중 평균으로 보강하고,
     * 기존 프로필과 새 샘플 간의 코사인 유사도를 반환한다.
     */
    suspend fun appendProfileSample(
        context: Context,
        pcm: ShortArray,
        weight: Float = 0.25f,
        slot: ProfileSlot = ProfileSlot.BUILTIN,
    ): Result<Float> = withContext(Dispatchers.IO) {
        runCatching {
            check(isModelsReady(context)) { "Voice lock models are not downloaded yet." }
            val existing = getEnrolledEmbedding(context, slot)
                ?: throw IllegalStateException("No enrolled voice profile.")
            val voiced = voicedOf(context, WavIo.toFloats(pcm))
            require(voiced.size >= (VoiceEnrollment.MIN_CLIP_VOICED_S * VoxLockEngine.SR).toInt()) {
                "Didn't catch enough of your voice. Please read the phrase again."
            }
            val embedder = retainEmbedder(context)
                ?: throw IllegalStateException("Could not initialize speaker embedding model.")
            val extra = try {
                embedder.embed(voiced)
                    ?: throw IllegalStateException("Could not extract your voice signature. Please speak a little louder.")
            } finally {
                releaseEmbedder()
            }
            val sim = VoiceEnrollment.cosine(existing, extra)
            val blended = VoiceEnrollment.blendEmbeddings(existing, extra, weight = weight)
            writeEmbedding(File(profileDir(context), slot.embFile), blended)
            synchronized(embedderLock) {
                cachedEmbeddings[slot] = blended
            }
            Log.i(
                TAG,
                "appended profile sample (slot=%s, sim=%.2f, weight=%.2f, voiced=%.1fs)".format(
                    slot.id, sim, weight, voiced.size / VoxLockEngine.SR.toFloat(),
                ),
            )
            sim
        }
    }

    /**
     * 마이크를 열어 0.3초마다 최근 0.8초 윈도우를 CAM++ 임베딩으로 채점해 지정 [slot] 프로필과의
     * 코사인 유사도·RMS dB·클리핑·말소리 여부를 메인 스레드 [onReading]으로 전달한다.
     * 반환된 람다를 호출하면 녹음기와 모델 참조·블루투스 통신 장치를 안전하게 정리한다.
     */
    @SuppressLint("MissingPermission")
    fun startLiveTest(
        context: Context,
        slot: ProfileSlot = ProfileSlot.BUILTIN,
        preferExternalMic: Boolean = (slot == ProfileSlot.EXTERNAL),
        onReading: (LiveVoiceProbe) -> Unit,
        onError: (String) -> Unit,
    ): () -> Unit {
        val app = context.applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        val stopped = AtomicBoolean(false)
        val recordLock = Any()
        var activeRecord: AudioRecord? = null

        val thread = Thread({
            val enrolled = getEnrolledEmbedding(app, slot)
            if (enrolled == null) {
                if (!stopped.get()) mainHandler.post { onError("No enrolled voice profile.") }
                return@Thread
            }
            val embedder = retainEmbedder(app)
            if (embedder == null) {
                if (!stopped.get()) mainHandler.post { onError("Could not initialize speaker embedding model.") }
                return@Thread
            }
            val vad = SileroVad.create(app)
            val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            var rec: AudioRecord? = null
            var extSession = AudioRecorder.ExternalMicSession(null, false, null)
            try {
                if (stopped.get()) return@Thread
                if (preferExternalMic) {
                    extSession = AudioRecorder.prepareExternalMicSession(app, audioManager)
                }
                if (stopped.get()) return@Thread
                val audioSource = AudioRecorder.audioSourceForExternalDevice(
                    extSession.device?.type,
                    extSession.btCommActive,
                )
                val sr = AudioRecorder.SAMPLE_RATE
                val chunk = SileroVad.CHUNK // 512 samples (~32ms)
                val winSamples = SpeakerGate.WIN_SAMPLES // 12800 samples (0.8s)
                val hopSamples = (0.30 * sr).toInt() // 4800 samples (0.3s)
                val minBuf = maxOf(
                    AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT),
                    sr * 2,
                )
                rec = AudioRecord(
                    audioSource,
                    sr,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf,
                )
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    if (!stopped.get()) mainHandler.post { onError("Couldn't initialize the microphone.") }
                    return@Thread
                }
                if (preferExternalMic) {
                    AudioRecorder.applyPreferredDevice(rec, extSession.device)
                } else if (slot == ProfileSlot.BUILTIN) {
                    AudioRecorder.applyPreferredDevice(rec, AudioRecorder.findBuiltinInput(audioManager))
                }
                synchronized(recordLock) {
                    if (stopped.get()) return@Thread
                    activeRecord = rec
                }
                rec.startRecording()
                var routedInfo = AudioRecorder.awaitRoutedDevice(rec, expectExternal = preferExternalMic && extSession.device != null)
                var routedLabel = if (routedInfo != null) AudioRecorder.formatDevice(routedInfo) else ""
                var routedExternal = AudioRecorder.isExternalInputDevice(routedInfo)

                val ring = FloatArray(winSamples)
                val windowCopy = FloatArray(winSamples)
                val readBuf = ShortArray(chunk)
                val vadBuf = FloatArray(chunk)
                var ringPos = 0
                var filled = 0
                var sinceScore = 0
                var hopSq = 0.0
                var hopN = 0
                var hopClipped = false
                var hopSpeech = false

                while (!stopped.get()) {
                    val n = rec.read(readBuf, 0, chunk)
                    if (n <= 0) {
                        if (n < 0) break
                        continue
                    }
                    for (i in 0 until n) {
                        val s = readBuf[i].toInt()
                        if (abs(s) >= 32700) hopClipped = true
                        hopSq += s.toDouble() * s
                        val f = s / 32768f
                        ring[ringPos] = f
                        ringPos = (ringPos + 1) % winSamples
                        if (i < chunk) vadBuf[i] = f
                    }
                    hopN += n
                    filled = minOf(winSamples, filled + n)
                    sinceScore += n

                    if (vad != null && n == chunk) {
                        val prob = runCatching { vad.process(vadBuf) }.getOrDefault(0f)
                        if (prob >= SpeakerGate.SPEECH_END_PROB) hopSpeech = true
                    } else if (vad == null && n > 0) {
                        var sq = 0.0
                        for (i in 0 until n) {
                            val f = readBuf[i] / 32768.0
                            sq += f * f
                        }
                        if (sqrt(sq / n) >= 0.01) hopSpeech = true
                    }

                    if (sinceScore >= hopSamples) {
                        val rmsDb = if (hopN > 0) {
                            (10.0 * log10(maxOf(hopSq / hopN, 1e-3) / (32768.0 * 32768.0))).toFloat()
                        } else -99f

                        val rawSim = if (hopSpeech && filled >= CampPlusEmbedder.MIN_SAMPLES) {
                            val count = filled
                            val start = (ringPos - count + winSamples) % winSamples
                            val firstPart = minOf(count, winSamples - start)
                            ring.copyInto(windowCopy, 0, start, start + firstPart)
                            if (firstPart < count) {
                                ring.copyInto(windowCopy, firstPart, 0, count - firstPart)
                            }
                            embedder.scoreSimilarity(enrolled, windowCopy, 0, count)
                        } else {
                            0f
                        }

                        if (routedLabel.isEmpty()) {
                            routedInfo = runCatching { rec.routedDevice }.getOrNull()
                            if (routedInfo != null) {
                                routedLabel = AudioRecorder.formatDevice(routedInfo)
                                routedExternal = AudioRecorder.isExternalInputDevice(routedInfo)
                            }
                        }
                        val probe = LiveVoiceProbe(
                            similarity = rawSim.coerceIn(0f, 1f),
                            rmsDb = rmsDb,
                            clipped = hopClipped,
                            speech = hopSpeech,
                            routedDevice = routedLabel,
                            routedExternal = routedExternal,
                        )
                        if (!stopped.get()) {
                            mainHandler.post {
                                if (!stopped.get()) onReading(probe)
                            }
                        }
                        sinceScore = 0
                        hopSq = 0.0
                        hopN = 0
                        hopClipped = false
                        hopSpeech = false
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "live voice test error", t)
                if (!stopped.get()) {
                    val msg = t.message?.takeIf { it.isNotBlank() } ?: "Live voice test failed."
                    mainHandler.post { onError(msg) }
                }
            } finally {
                synchronized(recordLock) { activeRecord = null }
                if (rec != null) {
                    runCatching { rec.stop() }
                    runCatching { rec.release() }
                }
                AudioRecorder.releaseExternalMicSession(
                    audioManager,
                    extSession.btCommActive,
                    extSession.previousAudioMode,
                    extSession.legacyScoStarted,
                )
                runCatching { vad?.close() }
                releaseEmbedder()
            }
        }, "VoiceLockLiveTest").apply {
            isDaemon = true
            start()
        }

        return {
            if (stopped.compareAndSet(false, true)) {
                synchronized(recordLock) {
                    activeRecord?.let { runCatching { it.stop() } }
                }
                if (Thread.currentThread() !== thread) {
                    thread.interrupt()
                }
            }
        }
    }

    /** 말소리 프레임만 모은다(Silero 별도 인스턴스, 로드 실패 시 20ms 에너지 기준). */
    private fun voicedOf(context: Context, floats: FloatArray): FloatArray {
        val out = FloatArray(floats.size)
        var outLen = 0
        val vad = SileroVad.create(context)
        if (vad != null) {
            try {
                val frame = FloatArray(SileroVad.CHUNK)
                var off = 0
                while (off + SileroVad.CHUNK <= floats.size) {
                    floats.copyInto(frame, 0, off, off + SileroVad.CHUNK)
                    val prob = runCatching { vad.process(frame) }.getOrDefault(0f)
                    if (prob >= SpeakerGate.SPEECH_END_PROB) {
                        frame.copyInto(out, outLen)
                        outLen += SileroVad.CHUNK
                    }
                    off += SileroVad.CHUNK
                }
            } finally {
                vad.close()
            }
        } else {
            var off = 0
            while (off + 320 <= floats.size) {
                var s = 0.0
                for (i in 0 until 320) {
                    val v = floats[off + i].toDouble()
                    s += v * v
                }
                if (sqrt(s / 320.0) >= 0.005) {
                    floats.copyInto(out, outLen, off, off + 320)
                    outLen += 320
                }
                off += 320
            }
        }
        return if (outLen == out.size) out else out.copyOf(outLen)
    }

    fun getEnrolledEmbedding(context: Context, slot: ProfileSlot = ProfileSlot.BUILTIN): FloatArray? {
        synchronized(embedderLock) { cachedEmbeddings[slot] }?.let { return it }
        val loaded = readEmbedding(File(profileDir(context), slot.embFile)) ?: return null
        synchronized(embedderLock) { cachedEmbeddings[slot] = loaded }
        return loaded
    }

    /** [preferred] 슬롯 임베딩을 우선 반환하고, 미등록 시 반대 슬롯으로 폴백한다. */
    fun getEnrolledEmbeddingFor(context: Context, preferred: ProfileSlot): Pair<ProfileSlot, FloatArray>? {
        val chosen = resolveSlot(preferred) { getEnrolledEmbedding(context, it) != null } ?: return null
        val emb = getEnrolledEmbedding(context, chosen) ?: return null
        return chosen to emb
    }

    fun getVoiceTensors(context: Context, slot: ProfileSlot = ProfileSlot.BUILTIN): VoxLockEngine.VoiceTensors? {
        synchronized(streamLock) { cachedVoices[slot] }?.let { return it }
        val loaded = VoxLockEngine.VoiceTensors.readFrom(File(profileDir(context), slot.voxFile)) ?: return null
        synchronized(streamLock) { cachedVoices[slot] = loaded }
        return loaded
    }

    /** [preferred] 슬롯 VoxLock 조건 텐서를 우선 반환하고, 미등록 시 반대 슬롯으로 폴백한다. */
    fun getVoiceTensorsFor(context: Context, preferred: ProfileSlot): Pair<ProfileSlot, VoxLockEngine.VoiceTensors>? {
        val chosen = resolveSlot(preferred) { getVoiceTensors(context, it) != null } ?: return null
        val voice = getVoiceTensors(context, chosen) ?: return null
        return chosen to voice
    }

    fun acquireEmbedder(context: Context): CampPlusEmbedder? {
        cachedEmbedder?.let { return it }
        synchronized(embedderLock) {
            cachedEmbedder?.let { return it }
            val loaded = CampPlusEmbedder.open(modelFile(context, CAMPPLUS_FILE))
            cachedEmbedder = loaded
            return loaded
        }
    }

    /** 활성 사용 카운트를 올린 채 임베더를 획득한다. 사용 완료 시 반드시 [releaseEmbedder]를 호출해야 한다. */
    internal fun retainEmbedder(context: Context): CampPlusEmbedder? = synchronized(embedderLock) {
        val loaded = cachedEmbedder ?: CampPlusEmbedder.open(modelFile(context, CAMPPLUS_FILE))
            ?.also { cachedEmbedder = it }
        if (loaded != null) activeEmbedderUsers.incrementAndGet()
        loaded
    }

    internal fun releaseEmbedder() {
        activeEmbedderUsers.updateAndGet { cur -> if (cur > 0) cur - 1 else 0 }
    }

    /** 수동 토글 시 일시적인 NPU 로드 가드를 초기화한다. */
    fun resetNpuGuard(context: Context) {
        VoxLockQnn.resetGuard(modelsDir(context))
    }

    private fun trackedRunner(delegate: VoxLockEngine.ChunkRunner): VoxLockEngine.ChunkRunner {
        val closed = AtomicBoolean(false)
        return object : VoxLockEngine.ChunkRunner() {
            override val fixedFrames: Int? get() = delegate.fixedFrames
            override fun run(seg: FloatArray, kFrames: Int, h: FloatArray, c: FloatArray, outFrames: FloatArray) {
                delegate.run(seg, kFrames, h, c, outFrames)
            }
            override fun close() {
                try {
                    delegate.close()
                } finally {
                    if (closed.compareAndSet(false, true)) {
                        activeStreamUsers.updateAndGet { cur -> if (cur > 0) cur - 1 else 0 }
                    }
                }
            }
        }
    }

    fun openVoxLockStream(
        context: Context,
        preferredSlot: ProfileSlot = ProfileSlot.BUILTIN,
    ): VoxLockEngine.Stream? {
        val (slot, voice) = getVoiceTensorsFor(context, preferredSlot) ?: return null
        val soc = NpuSupport.soc
        if (soc != null && VoxLockQnn.isAvailable) {
            val qnnFile = modelFile(context, qnnChunkFileName(soc))
            if (qnnFile.isFile && qnnFile.length() > MIN_MODEL_BYTES) {
                synchronized(streamLock) {
                    val qnnModel = cachedQnnModel ?: VoxLockQnn.open(context, qnnFile)?.also { cachedQnnModel = it }
                    val runner = qnnModel?.createRunner(voice)
                    if (runner != null) {
                        activeStreamUsers.incrementAndGet()
                        Log.i(TAG, "opened VoxLock QNN stream (slot=${slot.id})")
                        return VoxLockEngine.Stream(trackedRunner(runner))
                    }
                }
            }
        }
        val cpuFile = modelFile(context, CHUNK_FILE)
        if (!cpuFile.isFile || cpuFile.length() <= MIN_MODEL_BYTES) return null
        synchronized(streamLock) {
            val model = cachedChunkModel ?: VoxLockEngine.ChunkModel.open(cpuFile)
                ?.also { cachedChunkModel = it } ?: return null
            val runner = model.createRunner(voice)
            activeStreamUsers.incrementAndGet()
            Log.i(TAG, "opened VoxLock CPU stream (slot=${slot.id})")
            return VoxLockEngine.Stream(trackedRunner(runner))
        }
    }

    /**
     * 메모리 압박 시 사용 중이 아닌 Voice Lock 세션과 엔진을 안전하게 해제한다.
     * 녹음·등록으로 활성 참조가 잡힌 세션은 건드리지 않는다.
     */
    fun trimMemory() {
        synchronized(embedderLock) {
            if (activeEmbedderUsers.get() == 0) {
                cachedEmbedder?.close()
                cachedEmbedder = null
            }
        }
        synchronized(streamLock) {
            if (activeStreamUsers.get() == 0) {
                cachedQnnModel?.close()
                cachedQnnModel = null
                cachedChunkModel?.close()
                cachedChunkModel = null
                cachedVoices.clear()
            }
        }
    }

    fun closeSessions() {
        synchronized(embedderLock) {
            cachedEmbedder?.close()
            cachedEmbedder = null
        }
        synchronized(streamLock) {
            cachedQnnModel?.close()
            cachedQnnModel = null
            cachedChunkModel?.close()
            cachedChunkModel = null
        }
    }

    private fun writeEmbedding(file: File, emb: FloatArray) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        java.io.DataOutputStream(tmp.outputStream().buffered()).use { out ->
            out.writeInt(MAGIC_EMB)
            out.writeInt(emb.size)
            for (f in emb) out.writeInt(java.lang.Float.floatToRawIntBits(f))
            out.flush()
        }
        if (file.exists()) file.delete()
        check(tmp.renameTo(file))
    }

    private fun readEmbedding(file: File): FloatArray? {
        if (!file.isFile || file.length() < 8L + CampPlusEmbedder.EMBEDDING_DIM * 4L) return null
        return runCatching {
            java.io.DataInputStream(file.inputStream().buffered()).use { inp ->
                if (inp.readInt() != MAGIC_EMB) return@runCatching null
                val len = inp.readInt()
                if (len != CampPlusEmbedder.EMBEDDING_DIM) return@runCatching null
                FloatArray(len) { java.lang.Float.intBitsToFloat(inp.readInt()) }
            }
        }.getOrNull()
    }
}
