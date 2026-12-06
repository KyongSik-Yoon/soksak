package com.voicerewriter

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Durable, write-ahead store for dictation audio.
 *
 * The failure this exists to prevent: audio used to live only as a `FloatArray` in RAM on the
 * on-device path, so a transcription error, the activity being destroyed, or the process being
 * killed took a five-minute monologue with it. Nothing the user could do got it back.
 *
 * Two rules make that impossible now:
 *
 *  1. **Write-ahead.** The WAV is on `filesDir` *before* the first transcription attempt, on
 *     both the on-device and the cloud path. Its lifetime is not coupled to that attempt —
 *     nothing here is ever deleted from an error handler. `filesDir`, not `cacheDir`: Android
 *     reclaims the cache under storage pressure with no warning, which is precisely the moment
 *     a user would want their recording back.
 *
 *  2. **Only terminal outcomes are persisted.** A sidecar JSON holds the facts known at record
 *     time plus, once the dictation lands, its `result`. There is no "transcribing" flag on
 *     disk, so a crash can't leave a lie behind and there is no startup repair pass to write.
 *     "In progress" is derived from [inFlight], which is in-memory by construction: if the
 *     process died, it is empty, and the recording correctly reads as unfinished/retryable.
 *
 * Read rule: `result != null` → terminal · `result == null` + in-flight → running ·
 * `result == null` + not in-flight → offer retry.
 */
data class PendingRecording(
    val id: String,
    val timestamp: Long,
    val durationSec: Int,
    val appPackage: String,
    val appLabel: String,
    val sttModel: String,
    /** The delivered text, or null for "not yet, or interrupted". Never a running marker. */
    val result: String?,
    /** 실패·거부 사유("gate_rejected" / "empty" / "error" 등, 미지정 시 빈 문자열). */
    val reason: String = "",
    /** 속삭임 모드에서 녹음되었는지 여부. */
    val quietMode: Boolean = false,
    /** 실시간 음성 분리(VoxLock) 활성 상태에서 녹음되었는지 여부. */
    val voiceIsolation: Boolean = false,
) {
    val settled: Boolean get() = result != null

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("ts", timestamp).put("dur", durationSec)
        .put("pkg", appPackage).put("app", appLabel)
        .put("sttModel", sttModel)
        .apply {
            if (result != null) put("result", result)
            if (reason.isNotEmpty()) put("reason", reason)
            if (quietMode) put("quietMode", true)
            if (voiceIsolation) put("voiceIsolation", true)
        }

    companion object {
        fun fromJson(o: JSONObject) = PendingRecording(
            id = o.optString("id"),
            timestamp = o.optLong("ts"),
            durationSec = o.optInt("dur"),
            appPackage = o.optString("pkg"),
            appLabel = o.optString("app"),
            sttModel = o.optString("sttModel"),
            // `has` rather than `optString`: absence is the meaningful state, and "" is a
            // legitimate (if useless) terminal result we must not confuse with it.
            result = if (o.has("result")) o.optString("result") else null,
            reason = o.optString("reason", ""),
            quietMode = o.optBoolean("quietMode", false),
            voiceIsolation = o.optBoolean("voiceIsolation", false),
        )
    }
}

object PendingAudio {

    private const val DIR = "pending_audio"
    private const val PREFS = "pending_audio"

    /** Retention default: generous, because the audio never leaves the device. */
    const val DEFAULT_KEEP_DAYS = 30

    /** Hard ceiling regardless of the day window, so the store can't grow without bound. */
    private const val MAX_KEEP = 200

    /**
     * Ids of recordings a *live* transcription is working on. In-memory on purpose — this is
     * the whole of [PendingAudio]'s "running" state (see I2 in the class doc). Process death
     * empties it, which is exactly the answer we want after a crash.
     */
    private val inFlight = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun dir(c: Context): File =
        File(c.applicationContext.filesDir, DIR).apply { mkdirs() }

    /** The WAV blob for [id]. Public so the cloud STT upload can hand it straight to OkHttp. */
    fun wavFile(c: Context, id: String): File = File(dir(c), "$id.wav")

    private fun metaFile(c: Context, id: String): File = File(dir(c), "$id.json")

    /** 메타데이터 JSON을 임시 파일에 쓴 뒤 renameTo로 원자적 교체한다. */
    private fun writeMetaAtomically(target: File, json: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            tmp.writeText(json)
            if (!tmp.renameTo(target)) {
                target.writeText(json)
                tmp.delete()
            }
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            throw e
        }
    }

    /** How many days of settled audio to keep. 0 means "keep everything". */
    fun keepDays(c: Context): Int = prefs(c).getInt("keepDays", DEFAULT_KEEP_DAYS)

    fun setKeepDays(c: Context, days: Int) {
        prefs(c).edit().putInt("keepDays", days).apply()
        prune(c)
    }

    /**
     * Persist a take and mark it in-flight, returning the row — or null if the write failed
     * (out of space, say), which callers must treat as "no durable copy exists".
     *
     * The blob is written to a temp name and renamed, so a half-written WAV is never visible
     * as a recording; the metadata lands only once the audio it describes is complete.
     */
    fun begin(
        c: Context,
        samples: ShortArray,
        durationSec: Int,
        appPackage: String,
        appLabel: String,
        sttModel: String,
        reason: String = "",
        quietMode: Boolean = false,
        voiceIsolation: Boolean = false,
    ): PendingRecording? {
        val id = "${System.currentTimeMillis()}-${System.nanoTime() and 0xffff}"
        val wav = wavFile(c, id)
        val tmp = File(dir(c), "$id.wav.part")
        // WAV/메타 기록 시작 전 inFlight에 먼저 등록해 동시 sweepOrphans()와의 레이스를 차단한다.
        inFlight.add(id)
        var committed = false
        return try {
            WavIo.write(tmp, samples)
            if (!tmp.renameTo(wav)) {
                tmp.delete()
                return null
            }
            val rec = PendingRecording(
                id = id,
                timestamp = System.currentTimeMillis(),
                durationSec = durationSec,
                appPackage = appPackage,
                appLabel = appLabel,
                sttModel = sttModel,
                result = null,
                reason = reason,
                quietMode = quietMode,
                voiceIsolation = voiceIsolation,
            )
            writeMetaAtomically(metaFile(c, id), rec.toJson().toString())
            committed = true
            rec
        } catch (_: Throwable) {
            // 메타데이터 기록 실패 등으로 중단되면 고아 WAV/임시 파일을 남기지 않는다.
            runCatching { tmp.delete() }
            runCatching { wav.delete() }
            runCatching { File(dir(c), "$id.json.tmp").delete() }
            null
        } finally {
            if (!committed) inFlight.remove(id)
        }
    }

    /** 메타데이터 세부 항목 없이 샘플과 사유·모드만으로 간편 저장하고 ID를 반환한다. */
    fun begin(
        context: Context,
        samples: ShortArray,
        reason: String = "",
        quietMode: Boolean = false,
        voiceIsolation: Boolean = false,
    ): String? {
        val dur = (samples.size / AudioRecorder.SAMPLE_RATE).coerceAtLeast(1)
        return begin(
            c = context,
            samples = samples,
            durationSec = dur,
            appPackage = "",
            appLabel = "",
            sttModel = "",
            reason = reason,
            quietMode = quietMode,
            voiceIsolation = voiceIsolation,
        )?.id
    }

    /** 저장된 미완료 녹음의 실패·거부 사유를 갱신한다. */
    fun updateReason(context: Context, id: String, reason: String) {
        updateReasonInDir(dir(context), id, reason)
    }

    internal fun updateReasonInDir(directory: File, id: String, reason: String) {
        runCatching {
            val rec = getInDir(directory, id) ?: return
            writeMetaAtomically(File(directory, "$id.json"), rec.copy(reason = reason).toJson().toString())
        }
    }

    internal fun getInDir(directory: File, id: String): PendingRecording? = runCatching {
        val f = File(directory, "$id.json")
        if (!f.exists()) null else PendingRecording.fromJson(JSONObject(f.readText()))
    }.getOrNull()

    /**
     * 백그라운드 스레드에서 저장된 16kHz mono WAV([id])를 읽어 [AudioTrack]으로 재생한다.
     * 완료되거나 오류가 나면 메인 스레드에서 [onDone]을 1회 호출하며, 반환된 람다 호출 시 즉시 중지·해제한다.
     */
    fun playWav(context: Context, id: String, onDone: () -> Unit): () -> Unit {
        val app = context.applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        val stopped = AtomicBoolean(false)
        val donePosted = AtomicBoolean(false)
        val trackLock = Any()
        var activeTrack: AudioTrack? = null

        fun notifyDone() {
            if (donePosted.compareAndSet(false, true)) {
                mainHandler.post { onDone() }
            }
        }

        val thread = Thread({
            var track: AudioTrack? = null
            try {
                val pcm = samples(app, id)
                if (pcm == null || pcm.isEmpty() || stopped.get()) {
                    return@Thread
                }
                val sr = AudioRecorder.SAMPLE_RATE
                val minBuf = AudioTrack.getMinBufferSize(
                    sr,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                if (minBuf <= 0) return@Thread
                val bufBytes = maxOf(minBuf, 8192)
                val built = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sr)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(bufBytes)
                    .build()
                if (built.state != AudioTrack.STATE_INITIALIZED) {
                    runCatching { built.release() }
                    return@Thread
                }
                synchronized(trackLock) {
                    if (stopped.get()) {
                        runCatching { built.release() }
                        return@Thread
                    }
                    track = built
                    activeTrack = built
                }
                built.play()

                val chunkSize = 2048
                var off = 0
                while (off < pcm.size && !stopped.get()) {
                    val count = minOf(chunkSize, pcm.size - off)
                    val written = built.write(pcm, off, count)
                    if (written <= 0) break
                    off += written
                }
                if (!stopped.get()) {
                    val startWait = SystemClock.elapsedRealtime()
                    val maxWaitMs = (bufBytes / 2 * 1000L / sr) + 400L
                    while (!stopped.get() && built.playbackHeadPosition < pcm.size) {
                        if (SystemClock.elapsedRealtime() - startWait > maxWaitMs) break
                        try {
                            Thread.sleep(25)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }
            } catch (_: Throwable) {
                // 재생 실패 시 안전하게 리소스를 정리하고 완료 콜백을 호출한다.
            } finally {
                val t = synchronized(trackLock) {
                    val cur = activeTrack ?: track
                    activeTrack = null
                    cur
                }
                if (t != null) {
                    runCatching {
                        if (t.playState == AudioTrack.PLAYSTATE_PLAYING) {
                            t.pause()
                            t.flush()
                        }
                        t.stop()
                    }
                    runCatching { t.release() }
                }
                notifyDone()
            }
        }, "PendingAudioPlay-$id").apply {
            isDaemon = true
            start()
        }

        return {
            if (stopped.compareAndSet(false, true)) {
                synchronized(trackLock) {
                    activeTrack?.let { t ->
                        runCatching {
                            t.pause()
                            t.flush()
                            t.stop()
                        }
                    }
                }
                thread.interrupt()
                notifyDone()
            }
        }
    }

    /** Note that a live attempt has picked this recording up again (retry from disk). */
    fun claim(id: String) { inFlight.add(id) }

    /**
     * Let go of a recording without recording an outcome — the activity went away, or a retry
     * was handed to another screen. Writes nothing: absence of a result is already the correct
     * on-disk state, and the row becomes retryable again the moment nothing is working on it.
     */
    fun release(id: String) { inFlight.remove(id) }

    /**
     * Record the terminal outcome. Called only after the text has been delivered (inserted or
     * put on the clipboard) *and* logged to history — never speculatively.
     */
    fun settle(c: Context, id: String, result: String) {
        inFlight.remove(id)
        runCatching {
            val rec = get(c, id) ?: return
            writeMetaAtomically(metaFile(c, id), rec.copy(result = result, reason = "").toJson().toString())
        }
        // Honour the user's intent: history off means nothing lingers on disk.
        if (!DictationHistory.keepHistory(c)) delete(c, id) else prune(c)
    }

    /**
     * The user explicitly threw this dictation away. An intentional discard is a terminal
     * outcome like any other, so the audio goes with it — unlike a failure, where keeping it
     * is the entire point.
     */
    fun discard(c: Context, id: String) {
        inFlight.remove(id)
        delete(c, id)
    }

    fun get(c: Context, id: String): PendingRecording? = getInDir(dir(c), id)

    /** Samples for [id], or null if the blob is gone/unreadable. */
    fun samples(c: Context, id: String): ShortArray? {
        val f = wavFile(c, id)
        return if (f.exists()) WavIo.read(f) else null
    }

    /** Every stored recording, newest first. */
    fun all(c: Context): List<PendingRecording> = runCatching {
        dir(c).listFiles { f -> f.name.endsWith(".json") }
            ?.mapNotNull { runCatching { PendingRecording.fromJson(JSONObject(it.readText())) }.getOrNull() }
            ?.filter { it.id.isNotEmpty() }
            ?.sortedByDescending { it.timestamp }
            .orEmpty()
    }.getOrDefault(emptyList())

    /**
     * Recordings with no result that nothing is currently transcribing — the ones to offer the
     * user a retry for. Derived, never stored.
     */
    fun unfinished(c: Context): List<PendingRecording> =
        all(c).filter { !it.settled && it.id !in inFlight }

    /**
     * Blob first, then the metadata row, so an interrupted prune never leaves a row pointing
     * at audio that isn't there.
     */
    fun prune(c: Context) {
        expired(all(c), keepDays(c), System.currentTimeMillis()).forEach { delete(c, it) }
        sweepOrphans(dir(c))
    }

    /** 대응 메타데이터(.json)가 없는 고아 .wav/.wav.part/.json.tmp 파일을 정리한다. */
    internal fun sweepOrphans(directory: File) {
        runCatching {
            val files = directory.listFiles() ?: return
            val metaIds = files
                .asSequence()
                .filter { it.isFile && it.name.endsWith(".json") }
                .map { it.name.removeSuffix(".json") }
                .toHashSet()
            for (f in files) {
                if (!f.isFile) continue
                val name = f.name
                when {
                    name.endsWith(".wav") -> {
                        val id = name.removeSuffix(".wav")
                        if (id !in metaIds && id !in inFlight) runCatching { f.delete() }
                    }
                    name.endsWith(".wav.part") -> {
                        val id = name.removeSuffix(".wav.part")
                        if (id !in inFlight) runCatching { f.delete() }
                    }
                    name.endsWith(".json.tmp") -> {
                        val id = name.removeSuffix(".json.tmp")
                        if (id !in inFlight) runCatching { f.delete() }
                    }
                }
            }
        }
    }

    /**
     * Retention policy, as a pure function of the rows so it can be pinned by a test.
     *
     * Only ever returns *settled* recordings. An unsettled one is a dictation the user hasn't
     * got their words back from yet, and retention is not allowed to be the thing that finally
     * loses it. [keepDays] of 0 means "keep everything", still bounded by [MAX_KEEP].
     */
    fun expired(records: List<PendingRecording>, keepDays: Int, now: Long): List<String> {
        val settled = records.filter { it.settled }.sortedByDescending { it.timestamp }
        val cutoff = if (keepDays <= 0) Long.MIN_VALUE else now - keepDays * 24L * 60L * 60L * 1000L
        return settled.filterIndexed { i, rec -> rec.timestamp < cutoff || i >= MAX_KEEP }.map { it.id }
    }

    /**
     * Remove everything. Used when the user turns "Keep history" off — the promise there is
     * "nothing is saved to disk", and retained audio would quietly break it.
     */
    fun purgeAll(c: Context) {
        all(c).forEach { delete(c, it.id) }
        sweepOrphans(dir(c))
    }

    /** Blob first, then the row — never the other way round. */
    private fun delete(c: Context, id: String) {
        runCatching { wavFile(c, id).delete() }
        runCatching { metaFile(c, id).delete() }
    }
}
