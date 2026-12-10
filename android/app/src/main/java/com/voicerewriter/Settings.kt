package com.voicerewriter

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** The app's default settings. */
data class Settings(
    // --- Speech-to-text (Whisper) ---
    val sttModel: String = "",
    // Dictation language handed to whisper.cpp (non-English also switches on beam search).
    val sttLanguage: String = DictationLanguage.DEFAULT,
    // --- Dictation behavior ---
    val vadAutoStop: Boolean = true, // Silero VAD: auto-stop when the speaker pauses
    /** Silence before auto-stop ends the take: one of [AUTO_STOP_CHOICES]. */
    val autoStopSeconds: Double = AUTO_STOP_CHOICES.first(),
    /**
     * Press Enter this many seconds after a dictation is inserted on the phone, so a prompt is
     * sent without touching the screen. 0 is off; one of [AUTO_ENTER_CHOICES]. See [AutoEnter].
     */
    val autoEnterSeconds: Double = 0.0,
    /**
     * Record from the bubble's foreground service instead of opening the dictation sheet, so
     * the app being typed into keeps focus and its keyboard. Needs on-device STT and
     * accessibility; falls back to the sheet whenever it can't run. See [HeadlessDictation].
     */
    val headlessRecording: Boolean = true,
    /**
     * A sentence in the user's own dictation style, fed to Whisper as preceding context after
     * the glossary. Whisper continues the style of its prompt, so a mixed Korean/English dev
     * sentence nudges it to keep English terms in Latin script and to punctuate the same way.
     * Blank disables it.
     */
    val promptExample: String = DEFAULT_PROMPT_EXAMPLE,
    /** Decode Whisper dictations in pieces at pauses while still recording ([StreamingWhisper]). */
    val pipelinedWhisper: Boolean = true,
    /**
     * Quiet mode, for whispering where others are working: [quietModel] instead of [sttModel],
     * no Silero trimming, auto-stop by loudness over the room ([QuietSpeechDetector]).
     */
    val quietMode: Boolean = false,
    val quietModel: String = WhisperModelManager.SMALL_ACFT_MODEL,
    /** sherpa's QNN debug output and per-execution profiling, for Copy debug log. Costs NPU time. */
    val npuDiagnostics: Boolean = false,
    /** Settings screen language: "auto" (phone), "ko" or "en". See [I18n]. */
    val uiLanguage: String = "auto",
    /** Where a finished dictation goes: one of [PcLink.MODES]. See [PcLink]. */
    val pcSend: String = PcLink.OFF,
    /** The computer running soksak-daemon: `host` or `host:port`. */
    val pcHost: String = "",
    /** Ask the PC to type the text into its focused window, not only copy it. See [PcLink]. */
    val pcType: Boolean = false,
    /** PC에서 바로 입력 직후 Enter 키 전송 요청 여부(데몬의 `allow_enter = true` 필요). */
    val pcEnter: Boolean = false,
    /** That daemon's pairing code. A secret: kept out of backups. */
    val pcCode: String = "",
    /** 저장된 멀티 PC 프로필 목록(JSON 배열, 연동 코드 포함 — 백업 제외). */
    val pcProfiles: String = "",
    /** 현재 활성화된 PC 프로필 ID. */
    val pcActiveProfile: String = "",
    /**
     * Show the result and wait before inserting it. Off by default: the field the user is
     * already looking at is a better place to read new text than a sheet showing it out of
     * context, and the review step cost every dictation 2-6s. On restores the old flow.
     */
    val reviewBeforeInsert: Boolean = false,
    val bubbleOnlyOnFields: Boolean = true, // show the bubble only while a text field is focused (needs accessibility)
    val hasCompletedOnboarding: Boolean = false, // first-run onboarding shown once; re-launchable from Settings
    /** 평상시 상시 초경량 화자 게이팅 (내 목소리 등록 시 자동 중지 보호 및 타인 구간 마스킹). */
    val speakerGate: Boolean = true,
    /** 시끄러운 환경에서 실시간 VoxLock 음성 분리 ON/OFF (버블 메뉴 수동 토글). */
    val voiceIsolation: Boolean = false,
    /** 녹음 중 오디오 포커스 정책: "off" / "duck" / "pause". */
    val audioFocusMode: String = AUDIO_FOCUS_OFF,
    /** 블루투스/유선 외부 마이크가 연결돼 있으면 우선 라우팅. */
    val preferExternalMic: Boolean = false,
    /** 외부 마이크 우선 라우팅에서 제외할 기기명 목록(차량 블루투스 등, 쉼표·줄바꿈 구분). */
    val externalMicExcludeDevices: String = "",
    /** 자동 엔터를 적용하지 않을 앱 패키지 목록(줄바꿈·쉼표 구분). */
    val autoEnterExcludePackages: String = "",
) {
    /** The settings a dictation runs with: Quiet mode swaps in its own model and bypasses speaker lock. */
    fun forDictation(): Settings =
        if (quietMode) copy(
            sttModel = quietModel.ifBlank { sttModel },
            speakerGate = false,
            voiceIsolation = false,
        ) else this

    /**
     * The settings a widget take runs with: sent to the PC whatever the PC-send setting says
     * (there is no field to type into), recorded as in Quiet mode (the user whispers there), and
     * ended after [autoStop] seconds of silence. It runs on the model the bubble is using right
     * now — the one already loaded — and not on Quiet mode's own model, which meant a model load
     * of several seconds at the start of a take whenever the two differed. Nothing is saved.
     */
    fun forWidgetTake(autoStop: Double): Settings = copy(
        pcSend = PcLink.PC_ONLY,
        quietMode = true,
        quietModel = forDictation().sttModel,
        autoStopSeconds = autoStop,
        // The phone is locked and the text is not shown: nothing on screen to check or cancel.
        autoEnterSeconds = 0.0,
    )

    /**
     * Milliseconds to wait before pressing Enter after a phone insert, 0 for never. Never when
     * the phone only gets the text because the PC could not take it ("PC only"): the user was
     * not looking at a phone field and did not ask for anything to be sent from it.
     */
    fun autoEnterMs(): Long =
        if (PcLink.mode(this) == PcLink.PC_ONLY) 0L else (autoEnterSeconds * 1000).toLong().coerceAtLeast(0L)

    /**
     * Whether a phone insert with no field selected may go into the text field on screen. Only with
     * the bubble always shown (the user taps it with the keyboard down), and not for "PC only",
     * where the phone gets the text only because the PC failed (the widget on a locked phone).
     * The setting, not [PcLink.mode]: a widget take with no PC address is "PC only" too.
     */
    fun fieldOnScreen(): Boolean = !bubbleOnlyOnFields && pcSend != PcLink.PC_ONLY

    /** [packageName]이 자동 엔터 제외 목록에 포함되는지 판정한다. */
    fun isAutoEnterExcluded(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase().orEmpty()
        if (pkg.isEmpty() || autoEnterExcludePackages.isBlank()) return false
        return excludedPackageSet().contains(pkg)
    }

    /** 자동 엔터 제외 패키지 목록을 소문자 정규화 집합으로 파싱한다. */
    fun excludedPackageSet(): Set<String> = autoEnterExcludePackages
        .split(',', '\n', ';', ' ')
        .map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }
        .toSet()

    /** 외부 마이크 제외 기기 목록을 소문자 정규화 집합으로 파싱한다(기기명 내 공백 보존). */
    fun excludedExternalMicSet(): Set<String> = externalMicExcludeDevices
        .split(',', '\n', ';')
        .map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }
        .toSet()

    /** [deviceName]이 외부 마이크 제외 기기 목록에 대소문자 무시로 매칭되는지 판정한다. */
    fun isExternalMicExcluded(deviceName: String?): Boolean =
        AudioRecorder.isDeviceExcluded(deviceName, excludedExternalMicSet())
}

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class SettingsRepository(context: Context) {

    // Activity Context 참조 누수를 막기 위해 항상 applicationContext로 정규화한다.
    private val appContext: Context = context.applicationContext

    private companion object {
        val DEFAULT_SETTINGS = Settings()
    }

    private object Keys {
        val STT_MODEL = stringPreferencesKey("sttModel")
        val STT_LANGUAGE = stringPreferencesKey("sttLanguage")
        val VAD_AUTO_STOP = booleanPreferencesKey("vadAutoStop")
        val AUTO_STOP_SECONDS = doublePreferencesKey("autoStopSeconds")
        val AUTO_ENTER_SECONDS = doublePreferencesKey("autoEnterSeconds")
        val HEADLESS_RECORDING = booleanPreferencesKey("headlessRecording")
        val PROMPT_EXAMPLE = stringPreferencesKey("promptExample")
        val PIPELINED_WHISPER = booleanPreferencesKey("pipelinedWhisper")
        val UI_LANGUAGE = stringPreferencesKey("uiLanguage")
        val QUIET_MODE = booleanPreferencesKey("quietMode")
        val QUIET_MODEL = stringPreferencesKey("quietModel")
        val NPU_DIAGNOSTICS = booleanPreferencesKey("npuDiagnostics")
        val PC_SEND = stringPreferencesKey("pcSend")
        val PC_HOST = stringPreferencesKey("pcHost")
        val PC_CODE = stringPreferencesKey("pcCode")
        val PC_TYPE = booleanPreferencesKey("pcType")
        val PC_ENTER = booleanPreferencesKey("pcEnter")
        val PC_PROFILES = stringPreferencesKey("pcProfiles")
        val PC_ACTIVE_PROFILE = stringPreferencesKey("pcActiveProfile")
        val REVIEW_BEFORE_INSERT = booleanPreferencesKey("reviewBeforeInsert")
        val BUBBLE_ONLY_ON_FIELDS = booleanPreferencesKey("bubbleOnlyOnFields")
        val HAS_COMPLETED_ONBOARDING = booleanPreferencesKey("hasCompletedOnboarding")
        val SPEAKER_GATE = booleanPreferencesKey("speakerGate")
        val VOICE_ISOLATION = booleanPreferencesKey("voiceIsolation")
        val AUDIO_FOCUS_MODE = stringPreferencesKey("audioFocusMode")
        val PREFER_EXTERNAL_MIC = booleanPreferencesKey("preferExternalMic")
        val EXTERNAL_MIC_EXCLUDE_DEVICES = stringPreferencesKey("externalMicExcludeDevices")
        val AUTO_ENTER_EXCLUDE_PACKAGES = stringPreferencesKey("autoEnterExcludePackages")

        /**
         * Preferences of features this build no longer has (LLM polish/rewrite, rule-based
         * cleanup, Parakeet). Dropped on the next save so a stale LLM API key doesn't linger.
         */
        val RETIRED_STRINGS = listOf(
            "widgetModel", // one build (2026-11-11) let the widget have its own model
            "provider", "model", "customEndpoint", "apiKey", "voice", "defaultMode", "polishLevel",
            "githubToken", "sttProvider", "sttEndpoint", "sttKey",
        ).map { stringPreferencesKey(it) }
        val RETIRED_BOOLEANS = listOf("antiAI", "deterministicCleanup", "parakeetHotwordsExperimental")
            .map { booleanPreferencesKey(it) }
        val RETIRED_TEMPERATURE = doublePreferencesKey("temperature")
    }

    val settings: Flow<Settings> = appContext.dataStore.data.map { p ->
        val defaults = DEFAULT_SETTINGS
        Settings(
            sttModel = p[Keys.STT_MODEL] ?: defaults.sttModel,
            sttLanguage = DictationLanguage.normalize(p[Keys.STT_LANGUAGE] ?: DictationLanguage.forDevice()),
            vadAutoStop = p[Keys.VAD_AUTO_STOP] ?: defaults.vadAutoStop,
            autoStopSeconds = p[Keys.AUTO_STOP_SECONDS] ?: defaults.autoStopSeconds,
            autoEnterSeconds = p[Keys.AUTO_ENTER_SECONDS] ?: defaults.autoEnterSeconds,
            headlessRecording = p[Keys.HEADLESS_RECORDING] ?: defaults.headlessRecording,
            promptExample = p[Keys.PROMPT_EXAMPLE] ?: defaults.promptExample,
            pipelinedWhisper = p[Keys.PIPELINED_WHISPER] ?: defaults.pipelinedWhisper,
            uiLanguage = p[Keys.UI_LANGUAGE] ?: defaults.uiLanguage,
            quietMode = p[Keys.QUIET_MODE] ?: defaults.quietMode,
            quietModel = p[Keys.QUIET_MODEL] ?: defaults.quietModel,
            npuDiagnostics = p[Keys.NPU_DIAGNOSTICS] ?: defaults.npuDiagnostics,
            pcSend = p[Keys.PC_SEND] ?: defaults.pcSend,
            pcHost = p[Keys.PC_HOST] ?: defaults.pcHost,
            pcCode = p[Keys.PC_CODE] ?: defaults.pcCode,
            pcType = p[Keys.PC_TYPE] ?: defaults.pcType,
            pcEnter = p[Keys.PC_ENTER] ?: defaults.pcEnter,
            pcProfiles = p[Keys.PC_PROFILES] ?: defaults.pcProfiles,
            pcActiveProfile = p[Keys.PC_ACTIVE_PROFILE] ?: defaults.pcActiveProfile,
            reviewBeforeInsert = p[Keys.REVIEW_BEFORE_INSERT] ?: defaults.reviewBeforeInsert,
            bubbleOnlyOnFields = p[Keys.BUBBLE_ONLY_ON_FIELDS] ?: defaults.bubbleOnlyOnFields,
            hasCompletedOnboarding = p[Keys.HAS_COMPLETED_ONBOARDING] ?: defaults.hasCompletedOnboarding,
            speakerGate = p[Keys.SPEAKER_GATE] ?: defaults.speakerGate,
            voiceIsolation = p[Keys.VOICE_ISOLATION] ?: defaults.voiceIsolation,
            audioFocusMode = (p[Keys.AUDIO_FOCUS_MODE] ?: defaults.audioFocusMode)
                .takeIf { it in AUDIO_FOCUS_MODES } ?: defaults.audioFocusMode,
            preferExternalMic = p[Keys.PREFER_EXTERNAL_MIC] ?: defaults.preferExternalMic,
            externalMicExcludeDevices = p[Keys.EXTERNAL_MIC_EXCLUDE_DEVICES] ?: defaults.externalMicExcludeDevices,
            autoEnterExcludePackages = p[Keys.AUTO_ENTER_EXCLUDE_PACKAGES] ?: defaults.autoEnterExcludePackages,
        )
    }

    suspend fun get(): Settings = settings.first()

    suspend fun save(s: Settings) {
        appContext.dataStore.edit { p ->
            p[Keys.STT_MODEL] = s.sttModel
            p[Keys.STT_LANGUAGE] = DictationLanguage.normalize(s.sttLanguage)
            p[Keys.VAD_AUTO_STOP] = s.vadAutoStop
            p[Keys.AUTO_STOP_SECONDS] = s.autoStopSeconds
            p[Keys.AUTO_ENTER_SECONDS] = s.autoEnterSeconds
            p[Keys.HEADLESS_RECORDING] = s.headlessRecording
            p[Keys.PROMPT_EXAMPLE] = s.promptExample
            p[Keys.PIPELINED_WHISPER] = s.pipelinedWhisper
            p[Keys.UI_LANGUAGE] = s.uiLanguage
            p[Keys.QUIET_MODE] = s.quietMode
            p[Keys.QUIET_MODEL] = s.quietModel
            p[Keys.NPU_DIAGNOSTICS] = s.npuDiagnostics
            p[Keys.PC_SEND] = s.pcSend
            p[Keys.PC_HOST] = s.pcHost
            p[Keys.PC_CODE] = s.pcCode
            p[Keys.PC_TYPE] = s.pcType
            p[Keys.PC_ENTER] = s.pcEnter
            p[Keys.PC_PROFILES] = s.pcProfiles
            p[Keys.PC_ACTIVE_PROFILE] = s.pcActiveProfile
            p[Keys.REVIEW_BEFORE_INSERT] = s.reviewBeforeInsert
            p[Keys.BUBBLE_ONLY_ON_FIELDS] = s.bubbleOnlyOnFields
            p[Keys.HAS_COMPLETED_ONBOARDING] = s.hasCompletedOnboarding
            p[Keys.SPEAKER_GATE] = s.speakerGate
            p[Keys.VOICE_ISOLATION] = s.voiceIsolation
            p[Keys.AUDIO_FOCUS_MODE] = s.audioFocusMode.takeIf { it in AUDIO_FOCUS_MODES } ?: AUDIO_FOCUS_OFF
            p[Keys.PREFER_EXTERNAL_MIC] = s.preferExternalMic
            p[Keys.EXTERNAL_MIC_EXCLUDE_DEVICES] = s.externalMicExcludeDevices
            p[Keys.AUTO_ENTER_EXCLUDE_PACKAGES] = s.autoEnterExcludePackages
            Keys.RETIRED_STRINGS.forEach { p.remove(it) }
            Keys.RETIRED_BOOLEANS.forEach { p.remove(it) }
            p.remove(Keys.RETIRED_TEMPERATURE)
        }
    }

    /** Persist just the onboarding-complete flag without disturbing other prefs. */
    suspend fun setOnboardingComplete(complete: Boolean) {
        appContext.dataStore.edit { it[Keys.HAS_COMPLETED_ONBOARDING] = complete }
    }
}

/** Default style example: Korean dictation with English dev terms kept in Latin script. */
/**
 * Auto-stop waits, shortest first. 1.6s was the only option and cut people off while they
 * thought mid-dictation; longer waits suit long, considered prompts.
 */
val AUTO_STOP_CHOICES = listOf(1.6, 2.2, 3.0, 5.0)

/**
 * Auto Enter delays, off first. The wait is the user's chance to read the text and tap the
 * bubble to stop it; how long that takes depends on how much was said and how much it matters.
 */
val AUTO_ENTER_CHOICES = listOf(0.0, 1.0, 2.0, 3.0, 5.0)

/** The choice after [current] in [AUTO_ENTER_CHOICES], wrapping round to off. */
fun nextAutoEnter(current: Double): Double {
    val i = AUTO_ENTER_CHOICES.indexOf(current)
    return AUTO_ENTER_CHOICES[(i + 1).mod(AUTO_ENTER_CHOICES.size)]
}

const val AUDIO_FOCUS_OFF = "off"
const val AUDIO_FOCUS_DUCK = "duck"
const val AUDIO_FOCUS_PAUSE = "pause"
val AUDIO_FOCUS_MODES = listOf(AUDIO_FOCUS_OFF, AUDIO_FOCUS_DUCK, AUDIO_FOCUS_PAUSE)

const val DEFAULT_PROMPT_EXAMPLE = "GitLab에 MR 올리고, worktree 정리한 다음 Claude Code로 테스트 돌려줘."
