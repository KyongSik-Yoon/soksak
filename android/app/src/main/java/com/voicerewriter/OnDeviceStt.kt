package com.voicerewriter

import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Process
import android.util.Log
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Resolves the stored [Settings.sttModel] to a concrete on-device Whisper model and runs
 * whisper.cpp ([LocalWhisperStt]) with it. Keeps call sites (RewriteActivity, HeadlessDictation,
 * BubbleService) independent of how a stale or blank model id is handled.
 */
object OnDeviceStt {

    private const val TAG = "OnDeviceStt"

    /** 유휴 상태 STT 모델을 자동 언로드하기까지의 대기 시간(10분). */
    internal const val IDLE_UNLOAD_MS = 10 * 60 * 1000L

    /**
     * 녹음 시작 직후 버블 모핑·초기 발화 캡처·보조 모델 로드와의 CPU/NPU 경합을 줄이기 위한
     * 백그라운드 STT 사전 예열 지연 시간(ms).
     */
    internal const val WARM_ASYNC_DELAY_MS = 380L

    /** 백그라운드 예열 전용 스레드 이름. */
    internal const val WARM_THREAD_NAME = "OnDeviceStt-warm"

    /** 프로세스 전역 `ADSP_LIBRARY_PATH` `setenv` 호출 직렬화용 공통 락. */
    internal val adspEnvLock = Any()

    /** 직전 전사에서 NPU 오류로 CPU 자동 폴백이 발생했을 때 사용된 CPU 모델 ID(정상 전사 시 null). */
    @Volatile
    var lastFallbackModel: String? = null
        private set

    internal fun resetFallbackState() {
        lastFallbackModel = null
    }

    private val maintenanceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val warmDispatcher: CoroutineDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            applyWarmThreadPriority()
            runnable.run()
        }, WARM_THREAD_NAME).apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }.asCoroutineDispatcher()
    internal val warmScope = CoroutineScope(SupervisorJob() + warmDispatcher)
    private val scheduleLock = Any()
    private val warmLock = Any()
    @Volatile private var activeEngine: SpeechEngine? = null
    @Volatile private var idleUnloadJob: Job? = null
    private val inFlightWarmKeys = HashSet<String>()

    internal data class TrimHooks(
        val releaseWhisper: suspend (minIdleMs: Long) -> Unit = { LocalWhisperStt.releaseIfIdle(it) },
        val releaseSherpa: suspend (minIdleMs: Long) -> Unit = { LocalSherpaStt.releaseIfIdle(it) },
        val releaseCohereQnn: suspend (minIdleMs: Long) -> Unit = { CohereQnn.releaseIfIdle(it) },
        val trimVoiceLock: () -> Unit = { VoiceLockManager.trimMemory() },
        val trimSileroVad: () -> Unit = { SileroVad.trimMemory() },
        val trimAudioRecorder: () -> Unit = { AudioRecorder.trimMemory() },
    )

    private val defaultTrimHooks = TrimHooks()

    /** 백그라운드 STT 예열 스레드 우선순위를 [Process.THREAD_PRIORITY_BACKGROUND]로 best-effort 지정한다. */
    internal fun applyWarmThreadPriority(
        setter: (Int) -> Unit = { Process.setThreadPriority(it) },
    ): Boolean = runCatching {
        setter(Process.THREAD_PRIORITY_BACKGROUND)
    }.isSuccess

    /**
     * Resolve a stored [Settings.sttModel] to a known on-device model id. A blank or unrecognized
     * value (a fresh install, or a model a previous build offered and this one dropped) falls
     * back to the default model.
     */
    fun resolveModel(modelId: String): String =
        if (WhisperModelManager.MODELS.any { it.id == modelId }) modelId
        else WhisperModelManager.DEFAULT_MODEL

    /**
     * Same as [resolveModel] but able to see what is actually on disk: when the stored model is
     * not downloaded — an id a previous build offered, or a model this install never fetched
     * (a backup restored from another install names the model that one used) — the largest
     * downloaded model runs instead, so dictation keeps working without a new download. Falls
     * back to the registry id when nothing is present; the caller still handles "not downloaded".
     */
    fun resolveModel(context: Context, modelId: String): String =
        pick(modelId) { WhisperModelManager.isReady(context, it) }

    /** [resolveModel] with the disk check passed in, for tests. */
    internal fun pick(modelId: String, ready: (String) -> Boolean): String {
        val id = resolveModel(modelId)
        if (ready(id)) return id
        // MODELS is ordered smallest -> largest, and accuracy tracks size.
        return WhisperModelManager.MODELS.lastOrNull { ready(it.id) }?.id ?: id
    }

    /** 기기에 다운로드된 CPU(WHISPER) 폴백 모델 ID를 반환한다. 없으면 null. */
    fun findCpuFallbackModel(context: Context): String? =
        pickCpuFallbackModel(preferFast = false) { WhisperModelManager.isReady(context, it) }

    /**
     * 다운로드된 CPU(WHISPER) 모델 후보를 선택하는 순수 헬퍼.
     * - `preferFast = false`: NPU 전체 폴백용(정확도 높은 큰 CPU 모델 우선).
     * - `preferFast = true`: `echoRetry` 등 단일 윈도우 재시도용(`small-acft` 우선, 미설치 시 타 CPU 모델).
     */
    internal fun pickCpuFallbackModel(
        preferFast: Boolean = false,
        ready: (String) -> Boolean,
    ): String? {
        val cpuModels = WhisperModelManager.MODELS.filter { it.engine == SpeechEngine.WHISPER }
        return if (preferFast) {
            cpuModels.firstOrNull { ready(it.id) }?.id
        } else {
            cpuModels.lastOrNull { ready(it.id) }?.id
        }
    }

    /** Is the model this user would actually transcribe with downloaded? */
    fun isReady(context: Context, modelId: String): Boolean =
        WhisperModelManager.isReady(context, resolveModel(context, modelId))

    suspend fun transcribe(
        context: Context,
        settings: Settings,
        samples: FloatArray,
        biasPrompt: String? = null,
        previousText: String? = null,
    ): String {
        val id = resolveModel(context, settings.sttModel)
        val s = if (id != settings.sttModel) settings.copy(sttModel = id) else settings
        val engine = WhisperModelManager.model(id).engine
        activateEngine(engine)
        return try {
            when (engine) {
                SpeechEngine.WHISPER -> {
                    lastFallbackModel = null
                    LocalWhisperStt.transcribe(context, s, samples, biasPrompt, previousText = previousText)
                }
                SpeechEngine.SHERPA_COHERE -> {
                    lastFallbackModel = null
                    LocalSherpaStt.transcribe(context, s, samples, biasPrompt = null)
                }
                SpeechEngine.QNN_WHISPER -> {
                    transcribeWithNpuFallback(
                        modelId = id,
                        runNpu = { LocalSherpaStt.transcribe(context, s, samples, biasPrompt = biasPrompt) },
                        findCpuFallback = { findCpuFallbackModel(context) },
                        runCpuFallback = { cpuId ->
                            activateEngine(SpeechEngine.WHISPER)
                            LocalWhisperStt.transcribe(
                                context,
                                s.copy(sttModel = cpuId),
                                samples,
                                biasPrompt = biasPrompt,
                                previousText = previousText,
                            )
                        },
                        onFallback = { from, to, cause ->
                            Log.w(TAG, "NPU 전사 실패($from) → CPU 모델($to)로 1회 자동 폴백: ${cause.message}", cause)
                        },
                    )
                }
                SpeechEngine.QNN_COHERE -> {
                    transcribeWithNpuFallback(
                        modelId = id,
                        runNpu = { CohereQnn.transcribe(context, s, samples) },
                        findCpuFallback = { findCpuFallbackModel(context) },
                        runCpuFallback = { cpuId ->
                            activateEngine(SpeechEngine.WHISPER)
                            LocalWhisperStt.transcribe(
                                context,
                                s.copy(sttModel = cpuId),
                                samples,
                                biasPrompt = biasPrompt,
                                previousText = previousText,
                            )
                        },
                        onFallback = { from, to, cause ->
                            Log.w(TAG, "Cohere NPU 전사 실패($from) → CPU 모델($to)로 1회 자동 폴백: ${cause.message}", cause)
                        },
                    )
                }
            }
        } finally {
            scheduleIdleUnload()
        }
    }

    /**
     * NPU 전사 중 [NpuLoadGuard] 차단 또는 런타임 예외 발생 시 다운로드된 CPU 모델로 1회 자동 폴백한다.
     * 코루틴 취소([CancellationException])와 OOM은 폴백하지 않고 그대로 전파한다.
     */
    internal suspend fun transcribeWithNpuFallback(
        modelId: String,
        runNpu: suspend () -> String,
        findCpuFallback: () -> String?,
        runCpuFallback: suspend (String) -> String,
        onFallback: (fromModel: String, toModel: String, cause: Throwable) -> Unit = { _, _, _ -> },
    ): String {
        lastFallbackModel = null
        return try {
            runNpu()
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw e
        } catch (e: Throwable) {
            val fallbackId = findCpuFallback() ?: throw e
            onFallback(modelId, fallbackId, e)
            try {
                runCpuFallback(fallbackId).also { lastFallbackModel = fallbackId }
            } catch (fallbackErr: Throwable) {
                lastFallbackModel = null
                throw fallbackErr
            }
        }
    }

    suspend fun warm(context: Context, modelId: String) {
        val id = resolveModel(context, modelId)
        val engine = WhisperModelManager.model(id).engine
        val settings = if (engine == SpeechEngine.WHISPER) {
            Settings(sttModel = id)
        } else {
            SettingsRepository(context.applicationContext).get().copy(sttModel = id)
        }
        warm(context, settings)
    }

    /**
     * 이미 확보한 [settings]로 STT 모델을 동기 예열한다(DataStore 재조회 생략).
     * 모델이 미설치 상태면 조용히 건너뛴다.
     */
    suspend fun warm(context: Context, settings: Settings) {
        val app = context.applicationContext
        val id = resolveModel(app, settings.sttModel)
        if (!WhisperModelManager.isReady(app, id)) return
        val effective = if (id != settings.sttModel) settings.copy(sttModel = id) else settings
        val engine = WhisperModelManager.model(id).engine
        activateEngine(engine)
        try {
            when (engine) {
                SpeechEngine.WHISPER -> LocalWhisperStt.warm(app, id)
                SpeechEngine.QNN_COHERE -> CohereQnn.warm(app, effective)
                SpeechEngine.QNN_WHISPER, SpeechEngine.SHERPA_COHERE -> LocalSherpaStt.warm(app, effective)
            }
        } finally {
            scheduleIdleUnload()
        }
    }

    /**
     * 녹음 시작 직후 백그라운드에서 STT 모델을 비동기 예열한다.
     * 버블 모핑·초기 발화 캡처·QNN NPU/CPU 경합을 피하기 위해 [WARM_ASYNC_DELAY_MS] 지연 후
     * [Process.THREAD_PRIORITY_BACKGROUND] 전용 단일 스레드 실행기([warmScope])에서 실행한다.
     * 이미 로드돼 있으면 즉시 끝나며, 같은 키 예열이 진행 중이면 중복 실행하지 않는다.
     */
    fun warmAsync(context: Context, settings: Settings) {
        val app = context.applicationContext
        val key = warmKeyFor(settings)
        launchWarmDedup(key, warmScope, delayMs = WARM_ASYNC_DELAY_MS) {
            runCatching { warm(app, settings) }
                .onFailure { Log.w(TAG, "background warm failed", it) }
        }
    }

    internal fun warmKeyFor(settings: Settings): String =
        "${settings.sttModel}|${DictationLanguage.normalize(settings.sttLanguage)}|${settings.npuDiagnostics}"

    internal fun launchWarmDedup(
        key: String,
        scope: CoroutineScope,
        delayMs: Long = 0L,
        block: suspend () -> Unit,
    ): Boolean {
        synchronized(warmLock) {
            if (!inFlightWarmKeys.add(key)) return false
        }
        scope.launch {
            try {
                if (delayMs > 0L) delay(delayMs)
                block()
            } finally {
                synchronized(warmLock) {
                    inFlightWarmKeys.remove(key)
                }
            }
        }
        return true
    }

    internal fun resetWarmStateForTest() {
        synchronized(warmLock) { inFlightWarmKeys.clear() }
    }

    /**
     * 메모리 압박 수준이 활성 엔진·VAD·VoiceLock까지 즉시 회수할 단계인지 판별한다.
     * - 실행 중 심각 압박([ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL])
     * - 백그라운드 중간 이상 압박([ComponentCallbacks2.TRIM_MEMORY_MODERATE], COMPLETE)
     */
    @Suppress("DEPRECATION")
    internal fun isAggressiveTrimLevel(level: Int): Boolean =
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE

    /** 메모리 회수를 수행해야 하는 최소 수준([ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW] 이상)인지 판별한다. */
    @Suppress("DEPRECATION")
    internal fun shouldTrimMemory(level: Int): Boolean =
        level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW

    /** 시스템 [ComponentCallbacks2.onTrimMemory] 신호를 받아 수준에 맞게 유휴 네이티브 리소스를 회수한다. */
    fun onTrimMemory(level: Int) {
        if (!shouldTrimMemory(level)) return
        trimMemory(aggressive = isAggressiveTrimLevel(level))
    }

    /**
     * 메모리 압박 시 상주 STT 및 보조 네이티브 리소스를 정리한다.
     * - `aggressive = false`: 비활성 엔진과 [IDLE_UNLOAD_MS] 이상 유휴한 STT 모델만 언로드한다(방금 로드한 활성 모델은 유지).
     * - `aggressive = true`: 현재 유휴 상태인 활성 엔진과 VoiceLock/VAD 리소스까지 모두 정리한다.
     */
    fun trimMemory(aggressive: Boolean = false) {
        val active = activeEngine
        maintenanceScope.launch {
            performTrimMemory(aggressive = aggressive, active = active)
        }
    }

    internal suspend fun performTrimMemory(
        aggressive: Boolean,
        active: SpeechEngine?,
        hooks: TrimHooks = defaultTrimHooks,
    ) {
        if (aggressive) {
            runCatching { hooks.releaseWhisper(0L) }
            runCatching { hooks.releaseSherpa(0L) }
            runCatching { hooks.releaseCohereQnn(0L) }
            runCatching { hooks.trimVoiceLock() }
            runCatching { hooks.trimSileroVad() }
            runCatching { hooks.trimAudioRecorder() }
        } else {
            when (active) {
                SpeechEngine.WHISPER -> {
                    runCatching { hooks.releaseSherpa(0L) }
                    runCatching { hooks.releaseCohereQnn(0L) }
                    runCatching { hooks.releaseWhisper(IDLE_UNLOAD_MS) }
                }
                SpeechEngine.QNN_WHISPER, SpeechEngine.SHERPA_COHERE -> {
                    runCatching { hooks.releaseWhisper(0L) }
                    runCatching { hooks.releaseCohereQnn(0L) }
                    runCatching { hooks.releaseSherpa(IDLE_UNLOAD_MS) }
                }
                SpeechEngine.QNN_COHERE -> {
                    runCatching { hooks.releaseWhisper(0L) }
                    runCatching { hooks.releaseSherpa(0L) }
                    runCatching { hooks.releaseCohereQnn(IDLE_UNLOAD_MS) }
                }
                null -> {
                    runCatching { hooks.releaseWhisper(IDLE_UNLOAD_MS) }
                    runCatching { hooks.releaseSherpa(IDLE_UNLOAD_MS) }
                    runCatching { hooks.releaseCohereQnn(IDLE_UNLOAD_MS) }
                }
            }
        }
    }

    /**
     * 10분 유휴 언로드 동작: 수백 MB STT 모델과 VoiceLock은 해제하되,
     * 초경량 Silero VAD(공용·보조)는 첫 터치 콜드 스타트 지연을 줄이기 위해 유지한다.
     */
    internal suspend fun performIdleUnload(hooks: TrimHooks = defaultTrimHooks) {
        runCatching { hooks.releaseWhisper(IDLE_UNLOAD_MS) }
        runCatching { hooks.releaseSherpa(IDLE_UNLOAD_MS) }
        runCatching { hooks.releaseCohereQnn(IDLE_UNLOAD_MS) }
        runCatching { hooks.trimVoiceLock() }
    }

    private suspend fun activateEngine(engine: SpeechEngine) {
        val prev = activeEngine
        activeEngine = engine
        if (prev != null && prev != engine) {
            // 엔진 전환(whisper.cpp ↔ sherpa-onnx): 새 모델을 올리기 전에 비활성 엔진 메모리를 먼저 반납한다.
            when (engine) {
                SpeechEngine.WHISPER -> {
                    LocalSherpaStt.release()
                    CohereQnn.release()
                }
                SpeechEngine.QNN_WHISPER, SpeechEngine.SHERPA_COHERE -> {
                    LocalWhisperStt.release()
                    CohereQnn.release()
                }
                SpeechEngine.QNN_COHERE -> {
                    LocalWhisperStt.release()
                    LocalSherpaStt.release()
                }
            }
        } else {
            // echoRetry 등으로 임시 로드됐던 반대 엔진이 유휴 상태면 정리한다.
            when (engine) {
                SpeechEngine.WHISPER -> {
                    LocalSherpaStt.releaseIfIdle()
                    CohereQnn.releaseIfIdle()
                }
                SpeechEngine.QNN_WHISPER, SpeechEngine.SHERPA_COHERE -> {
                    LocalWhisperStt.releaseIfIdle()
                    CohereQnn.releaseIfIdle()
                }
                SpeechEngine.QNN_COHERE -> {
                    LocalWhisperStt.releaseIfIdle()
                    LocalSherpaStt.releaseIfIdle()
                }
            }
        }
    }

    private fun scheduleIdleUnload() {
        synchronized(scheduleLock) {
            idleUnloadJob?.cancel()
            idleUnloadJob = maintenanceScope.launch {
                delay(IDLE_UNLOAD_MS)
                performIdleUnload()
            }
        }
    }
}
