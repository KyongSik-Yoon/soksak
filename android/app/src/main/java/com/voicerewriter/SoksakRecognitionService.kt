package com.voicerewriter

import android.content.Context
import android.content.ContextParams
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.RemoteException
import android.os.SystemClock
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.annotation.RequiresApi
import com.voicerewriter.textproc.VocabCorrector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 인식 요청의 결과를 부른 앱에 어떻게 알릴지. 안드로이드 없이 시험할 수 있게 따로 둔다. */
internal object RecognitionPolicy {
    /** 글이 나오지 않은 요청에 돌려줄 오류: 화자 게이트가 남의 목소리로 본 말은 "못 알아들음", 말이 없었으면 "말 없음". */
    fun emptyError(gateRejected: Boolean): Int =
        if (gateRejected) SpeechRecognizer.ERROR_NO_MATCH else SpeechRecognizer.ERROR_SPEECH_TIMEOUT

    /** 마이크 최고 진폭(0..32767)을 듣는 쪽에 알리는 dB 값으로. 무음은 -90. */
    fun rmsDb(peak: Int): Float =
        (20.0 * kotlin.math.log10(peak.coerceIn(1, 32767) / 32768.0)).toFloat().coerceAtLeast(-90f)

    /**
     * 디지털 0(무음)만 이어질 때 백그라운드 마이크 차단으로 판단하기까지의 유예 시간(ms).
     * 차량·블루투스(HFP/SCO) 등 외부 마이크는 폰에서 연결이 보고된 뒤에도 헤드유닛이
     * 실제 오디오 채널을 열기까지 1.0~1.5초 더 걸릴 수 있어 넉넉한 유예를 둔다.
     */
    fun silentProbeMs(externalOrBluetoothMic: Boolean): Long =
        if (externalOrBluetoothMic) EXTERNAL_SILENT_PROBE_MS else BUILTIN_SILENT_PROBE_MS

    internal const val BUILTIN_SILENT_PROBE_MS = 700L
    internal const val EXTERNAL_SILENT_PROBE_MS = 2_500L
}

/**
 * 다른 앱이 [SpeechRecognizer]로 부르는 속삭의 음성 인식. 버블 받아쓰기와 같은 녹음기·모델·단어장을 쓰고,
 * 받아쓴 글을 **부른 앱에만** 돌려준다 — 입력창에 넣지 않고, PC 로 보내지 않고, 기록에 남기지 않는다.
 *
 * 한 번에 하나만 듣는다. 버블 받아쓰기가 진행 중이면 바쁘다고 답한다.
 *
 * 설정의 "다른 앱에서 받아쓰기"가 켜져 있을 때만 다른 앱에 보인다([OtherAppsDictation]). 기본은 꺼짐이다.
 *
 * 마이크는 부른 앱에 귀속된 컨텍스트로 연다(Android 12+). 이때 시스템은 부른 앱과 속삭 양쪽의 마이크 자격을 본다:
 * 둘 다 화면에 없는 채로 일하므로, 어느 쪽이든 자격이 없으면 마이크는 열리되 무음 처리된다(0 만 온다 → ERROR_AUDIO).
 * 속삭 쪽 자격이 생기는 길로 확인한 것은 셋이다 — 시스템의 기본 음성 인식 서비스로 지정됨, 속삭의 접근성 서비스(자동 입력)가
 * 켜져 있음(시스템이 그 서비스를 묶으면서 프로세스에 마이크 자격을 얹는다), 버블이 마이크 종류의 포그라운드 서비스로 떠 있음.
 * 본 것(2026-12-07):
 * - API 35 에뮬레이터, 지정 없음, 부른 앱이 어시스턴트: 접근성·버블 모두 꺼짐 → 곧바로 무음(두 번). 접근성만 켬 → 무음 처리되지 않음(두 번).
 *   버블만 켬(앱 화면에서 시작) → 7초 내내 열림.
 * - Galaxy SM-S948N(Android 17): 지정 없음·부른 앱이 어시스턴트 아님 → 곧바로 무음. 지정됨·부른 앱이 어시스턴트 아님 → 5초 뒤 무음.
 *   지정됨·부른 앱이 어시스턴트 → 정상. 지정 없음·접근성 켜짐·부른 앱이 어시스턴트 → 2.6초 듣기 정상(한 번).
 * 아직 보지 못한 것: 실제 폰에서 버블만 켠 경우와 접근성만으로 긴 듣기, 재부팅 뒤처럼 버블이 마이크 종류 없이 되살아난 경우.
 */
class SoksakRecognitionService : RecognitionService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var take: Take? = null

    private class Take(val callback: Callback) {
        var recorder: AudioRecorder? = null
        var settings: Settings? = null
        var job: Job? = null
        var finishing = false
        val startedAt = SystemClock.elapsedRealtime()
    }

    override fun onStartListening(intent: Intent, callback: Callback) {
        if (take != null || HeadlessDictation.active || BubbleService.recordingStopper != null) {
            Log.i(TAG, "busy: another take is running")
            callback.safely { error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY) }
            return
        }
        // 귀속 컨텍스트는 이 콜백 안에서 만들어야 한다: 기반 클래스가 이 콜백이 끝나는 순간 그것을 만들었는지 보고,
        // 만들지 않았으면 부른 앱의 마이크 사용을 스스로 기록하려 든다. 그 길로는 API 35 에뮬레이터에서 요청이
        // INSUFFICIENT_PERMISSIONS 로 끝났다(로그로는 속삭에게 부른 앱이 보이지 않는 패키지 가시성 문제로 보인다).
        val micContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) attributionContext(callback) else null
        val t = Take(callback)
        take = t
        Log.i(TAG, "start: caller uid ${callback.callingUid}")
        t.job = scope.launch { listen(t, micContext) }
    }

    override fun onStopListening(callback: Callback) {
        take?.takeIf { it.callback === callback }?.let { finish(it) }
    }

    override fun onCancel(callback: Callback) {
        take?.takeIf { it.callback === callback }?.let { drop(it, "cancelled by the caller") }
    }

    override fun onDestroy() {
        take?.let { drop(it, "service destroyed") }
        scope.cancel()
        super.onDestroy()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun attributionContext(callback: Callback): Context =
        createContext(ContextParams.Builder().setNextAttributionSource(callback.callingAttributionSource).build())

    private suspend fun listen(t: Take, micContext: Context?) {
        val app = applicationContext
        val s = SettingsRepository(app).get().forDictation()
        if (take !== t) return
        if (!OnDeviceStt.isReady(app, s.sttModel)) {
            fail(t, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, "no speech model is downloaded")
            return
        }
        t.settings = s
        val rec = AudioRecorder(app)
        // start() 내부 블루투스 SCO 연결 대기 중 onCancel/onDestroy가 와도 cancel()이 전달되도록 선등록한다.
        t.recorder = rec
        val started = try {
            withContext(Dispatchers.IO) {
                runCatching {
                    rec.start(
                        // 부른 앱은 말이 끝나면 결과를 기다린다: 사용자의 자동 중지 설정이 꺼져 있어도 여기서는 켠다.
                        vadAutoStop = true,
                        hangoverSeconds = s.autoStopSeconds,
                        quiet = s.quietMode,
                        speakerGate = s.speakerGate,
                        voiceIsolation = s.voiceIsolation,
                        onAutoStop = { finish(t) },
                        audioFocusMode = s.audioFocusMode,
                        preferExternalMic = s.preferExternalMic,
                        excludedExternalMics = s.excludedExternalMicSet(),
                        onSilenced = {
                            scope.launch {
                                fail(t, SpeechRecognizer.ERROR_AUDIO, "the system silenced the microphone: another app took it, or Soksak or the caller may not record right now")
                            }
                        },
                        micContext = micContext,
                    )
                }.onFailure { Log.w(TAG, "recorder failed to start", it) }.isSuccess
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable + Dispatchers.Default) { runCatching { rec.cancel() } }
            throw e
        }
        if (take !== t) {
            withContext(NonCancellable + Dispatchers.Default) { runCatching { rec.cancel() } }
            return
        }
        if (!started || !rec.isRecording) {
            fail(t, SpeechRecognizer.ERROR_AUDIO, "the microphone did not open")
            return
        }
        OnDeviceStt.warmAsync(app, s)
        t.callback.safely { readyForSpeech(Bundle()) }

        var spoke = false
        while (currentCoroutineContext().isActive && take === t && rec.isRecording) {
            val peak = rec.amplitude()
            t.callback.safely { rmsChanged(RecognitionPolicy.rmsDb(peak)) }
            if (!spoke && rec.micDeliveredNonZero && peak >= SPEECH_PEAK) {
                spoke = true
                t.callback.safely { beginningOfSpeech() }
            }
            // 살아 있는 마이크는 이만큼 오래 디지털 0 일 수 없다. 백그라운드라 막힌 마이크는 0 만 준다.
            // 블루투스 SCO(특히 차량 헤드유닛)는 HFP 오디오 개통이 1.0~1.5초 늦을 수 있어 유예를 넓힌다.
            val silentProbeMs = RecognitionPolicy.silentProbeMs(
                externalOrBluetoothMic = rec.isBluetoothCommActive || rec.lastRoutedExternal,
            )
            if (!rec.micDeliveredNonZero && rec.openForMs > silentProbeMs) {
                fail(
                    t,
                    SpeechRecognizer.ERROR_AUDIO,
                    "the microphone delivered only zeros for ${rec.openForMs}ms (limit=${silentProbeMs}ms, routed=${rec.lastRoutedDevice}, btComm=${rec.isBluetoothCommActive}, silenced=${rec.isClientSilenced})",
                )
                return
            }
            delay(POLL_MS)
        }
    }

    /** 듣기를 끝내고 받아쓴다. 자동 중지와 부른 앱의 stopListening 이 여기로 온다. */
    private fun finish(t: Take) {
        if (take !== t || t.finishing) return
        val rec = t.recorder
        val s = t.settings
        if (rec == null || s == null) {
            // 조용히 버리면 부른 쪽은 결과를 끝없이 기다린다.
            fail(t, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, "stopped before the microphone opened")
            return
        }
        t.finishing = true
        t.recorder = null
        t.job?.cancel()
        t.callback.safely { endOfSpeech() }
        val app = applicationContext
        val stoppedAt = SystemClock.elapsedRealtime()
        t.job = scope.launch {
            try {
                val samples = withContext(Dispatchers.Default) { rec.stop() }
                if (take !== t) return@launch
                if (samples == null) {
                    val rejected = rec.gateRejection != null
                    fail(t, RecognitionPolicy.emptyError(rejected), if (rejected) "the speaker gate matched none of the speech" else "no speech")
                    return@launch
                }
                val vocab = VocabRepository(app).get()
                val bias = if (vocab.isEmpty()) null else VocabCorrector.biasPrompt(vocab).ifBlank { null }
                val raw = OnDeviceStt.transcribe(app, s, WavIo.toFloats(samples), bias)
                val text = if (vocab.isEmpty()) raw else VocabCorrector.correct(raw, vocab)
                if (take !== t) return@launch
                if (text.isBlank()) {
                    fail(t, SpeechRecognizer.ERROR_NO_MATCH, "empty transcript")
                    return@launch
                }
                take = null
                // 받아쓴 글은 로그에 남기지 않는다. 길이만.
                Log.i(
                    TAG,
                    "done: ${"%.1f".format(samples.size / AudioRecorder.SAMPLE_RATE.toFloat())}s audio, " +
                        "${text.length} chars, ${SystemClock.elapsedRealtime() - stoppedAt} ms after stop, model ${OnDeviceStt.resolveModel(app, s.sttModel)}",
                )
                t.callback.safely {
                    results(
                        Bundle().apply {
                            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
                            putFloatArray(SpeechRecognizer.CONFIDENCE_SCORES, floatArrayOf(1f))
                        },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "transcription failed", e)
                fail(t, SpeechRecognizer.ERROR_SERVER, "transcription failed: ${e.message}")
            }
        }
    }

    /** 요청을 오류로 끝낸다. 부른 쪽에 알리고 마이크를 닫는다. */
    private fun fail(t: Take, error: Int, why: String) {
        if (take !== t) return
        take = null
        Log.w(TAG, "error $error: $why (${SystemClock.elapsedRealtime() - t.startedAt} ms in)")
        closeRecorder(t)
        t.callback.safely { error(error) }
    }

    /** 요청을 결과 없이 버린다(부른 쪽이 취소했거나 서비스가 내려간다). */
    private fun drop(t: Take, why: String) {
        if (take !== t) return
        take = null
        Log.i(TAG, "dropped: $why")
        t.job?.cancel()
        closeRecorder(t)
    }

    private fun closeRecorder(t: Take) {
        val rec = t.recorder ?: return
        t.recorder = null
        // cancel() 은 녹음 스레드가 끝나기를 기다린다. 서비스가 내려간 뒤에도 끝까지 돌아야 해서 scope 밖에서 돌린다.
        Thread({ runCatching { rec.cancel() } }, "soksak-recognition-close").start()
    }

    private inline fun Callback.safely(block: Callback.() -> Unit) {
        try {
            block()
        } catch (e: RemoteException) {
            Log.w(TAG, "the caller is gone: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "SoksakRecognition"
        const val POLL_MS = 60L

        /** 이 진폭을 넘으면 말이 시작된 것으로 알린다. 듣는 쪽 표시용이고 자동 중지와는 무관하다. */
        const val SPEECH_PEAK = 1500
    }
}
