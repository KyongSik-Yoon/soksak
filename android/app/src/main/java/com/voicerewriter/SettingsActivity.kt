package com.voicerewriter

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Settings as SettingsIcon
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import com.voicerewriter.ui.MarkLight
import com.voicerewriter.ui.MonoEyebrow
import com.voicerewriter.ui.statusColors
import com.voicerewriter.ui.trackedFor
import com.voicerewriter.ui.SoksakTheme
import com.voicerewriter.ui.DuskBrush
import com.voicerewriter.ui.Wordmark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings: an index of grouped rows (Dictation, Bubble & PC, Personalization, App) that opens
 * one page per section ([SettingsPage]); rows that already have their own screen (dictionary,
 * Compare models) open it straight from the index. Changes persist immediately.
 */
class SettingsActivity : ComponentActivity() {
    companion object {
        const val EXTRA_PAGE = "settings_page"

        internal fun parsePage(raw: String?): SettingsPage? = when (raw?.trim()?.lowercase()) {
            "models" -> SettingsPage.MODELS
            "dictation", "recording" -> SettingsPage.DICTATION
            "voice_lock", "voicelock" -> SettingsPage.VOICE_LOCK
            "bubble" -> SettingsPage.BUBBLE
            "send_to_pc", "pc" -> SettingsPage.PC
            "privacy" -> SettingsPage.PRIVACY
            "updates" -> SettingsPage.UPDATES
            "trouble", "troubleshooting" -> SettingsPage.TROUBLE
            "general" -> SettingsPage.GENERAL
            else -> null
        }
    }

    private var pendingPage by mutableStateOf<SettingsPage?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        pendingPage = parsePage(intent?.getStringExtra(EXTRA_PAGE))
        val repo = SettingsRepository(applicationContext)
        setContent {
            SoksakTheme {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) {
                        SettingsScreen(
                            repo = repo,
                            initialPage = pendingPage,
                            onInitialPageConsumed = { pendingPage = null },
                        ) { lifecycleScope.launch { it() } }
                    }
                    AppBottomBar(
                        AppTab.SETTINGS,
                        onHome = { AppNav.home(this@SettingsActivity) },
                        onTalk = { AppNav.talk(this@SettingsActivity) },
                        onSettings = {},
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        parsePage(intent.getStringExtra(EXTRA_PAGE))?.let { pendingPage = it }
    }
}

@Composable
internal fun SettingsScreen(
    repo: SettingsRepository,
    initialPage: SettingsPage? = null,
    onInitialPageConsumed: () -> Unit = {},
    launch: (suspend () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    // 화면 이탈(dispose) 시 자동 중단되어야 하는 단기 UI 작업용 스코프(다운로드·영구 저장은 launch 사용).
    val uiScope = rememberCoroutineScope()
    val installedVersion = remember { appVersion(context) }
    val prettyInstalledVersion = remember(installedVersion) { prettyVersion(installedVersion) }
    var loaded by remember { mutableStateOf(false) }
    // null is the index: a short grouped list. Every section lives on its own page, but all of
    // them stay in this one composable because snapshot() rebuilds Settings from its state.
    // Saveable so the language switch (which recreates the activity) comes back to its page.
    var page by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    BackHandler(enabled = page != null) { page = null }

    // permissions / setup
    var bubbleOn by remember { mutableStateOf(BubbleService.isRunning || BubblePrefs.enabled(context)) }
    var a11yEnabled by remember { mutableStateOf(false) }
    var showA11yConsent by remember { mutableStateOf(false) }
    var notifOn by remember { mutableStateOf(true) }
    var micGranted by remember { mutableStateOf(false) }

    // STT
    var sttModel by remember { mutableStateOf("") }
    var sttLanguage by remember { mutableStateOf(DictationLanguage.forDevice()) }
    var vadAutoStop by remember { mutableStateOf(true) }
    var autoStopSeconds by remember { mutableStateOf(AUTO_STOP_CHOICES.first()) }
    var autoEnterSeconds by remember { mutableStateOf(0.0) }
    var headlessRecording by remember { mutableStateOf(true) }
    var promptExample by remember { mutableStateOf(DEFAULT_PROMPT_EXAMPLE) }
    var pipelinedWhisper by remember { mutableStateOf(true) }
    var quietMode by remember { mutableStateOf(false) }
    var quietModel by remember { mutableStateOf(WhisperModelManager.SMALL_ACFT_MODEL) }
    var npuDiagnostics by remember { mutableStateOf(false) }
    var uiLanguage by remember { mutableStateOf(I18n.mode) }
    var pcSend by remember { mutableStateOf(PcLink.OFF) }
    var pcHost by remember { mutableStateOf("") }
    var pcCode by remember { mutableStateOf("") }
    var pcType by remember { mutableStateOf(false) }
    var pcEnter by remember { mutableStateOf(false) }
    var pcProfiles by remember { mutableStateOf("") }
    var pcActiveProfile by remember { mutableStateOf("") }
    var pcTestStatus by remember { mutableStateOf("") }
    var showSaveProfileDialog by remember { mutableStateOf(false) }
    var profileNameDraft by remember { mutableStateOf("") }
    var updateStatus by remember { mutableStateOf("") }
    val latestBuild = UpdateCheck.available // shared with Home's banner and dialog
    var updateProgress by remember { mutableStateOf<Float?>(null) }
    var reviewBeforeInsert by remember { mutableStateOf(false) }
    var bubbleOnlyOnFields by remember { mutableStateOf(true) }
    var keepHistory by remember { mutableStateOf(DictationHistory.keepHistory(context)) }
    var audioKeepDays by remember { mutableStateOf(PendingAudio.keepDays(context)) }
    var audioFocusMode by remember { mutableStateOf(AUDIO_FOCUS_OFF) }
    var preferExternalMic by remember { mutableStateOf(false) }
    var externalMicExcludeDevices by remember { mutableStateOf("") }
    var autoEnterExcludePackages by remember { mutableStateOf("") }

    // download tracking (a single in-flight download at a time)
    var dlId by remember { mutableStateOf<String?>(null) }
    var dlProgress by remember { mutableFloatStateOf(0f) }
    var modelsRev by remember { mutableStateOf(0) } // bump to recompute readiness after a download
    // 메인 스레드 컴포지션 중 디스크 isReady() syscall 반복을 막기 위한 모델 준비 상태 캐시
    var readyModelIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val parsedPcProfiles = remember(pcProfiles) { PcLink.parseProfiles(pcProfiles) }
    val activePcProfile = remember(parsedPcProfiles, pcActiveProfile) {
        parsedPcProfiles.firstOrNull { it.id == pcActiveProfile }
    }
    var pendingDebounceJob by remember { mutableStateOf<Job?>(null) }
    var hasPendingDebouncedSave by remember { mutableStateOf(false) }
    var pendingSyncPcProfile by remember { mutableStateOf(false) }

    // Voice lock (내 목소리 학습 · 상시 화자 게이팅 · 수동 VoxLock 분리 — 내장/외부 마이크 2슬롯)
    var speakerGate by remember { mutableStateOf(true) }
    var voiceIsolation by remember { mutableStateOf(false) }
    var vlModelsReady by remember { mutableStateOf(false) }
    var vlBuiltinReady by remember { mutableStateOf(false) }
    var vlExternalReady by remember { mutableStateOf(false) }
    val vlProfileReady = vlBuiltinReady || vlExternalReady
    var vlSelectedSlot by remember { mutableStateOf(VoiceLockManager.ProfileSlot.BUILTIN) }
    var vlExtMicName by remember { mutableStateOf<String?>(null) }
    var vlDownloading by remember { mutableStateOf(false) }
    var vlProgress by remember { mutableFloatStateOf(0f) }
    var vlEnrollRecording by remember { mutableStateOf(false) }
    var vlEnrolling by remember { mutableStateOf(false) }
    var vlEnrollSec by remember { mutableFloatStateOf(0f) }
    var vlEnrollLevel by remember { mutableFloatStateOf(0f) }
    // Enrollment takes one recording per VoiceEnrollment.activePhrases() entry; a null slot is still to record.
    var vlEnrollActive by remember { mutableStateOf(false) }
    val vlClips = remember { mutableStateListOf<VoiceLockManager.EnrollClip?>(*arrayOfNulls(VoiceEnrollment.activePhrases().size)) }
    var vlErrorMsg by remember { mutableStateOf<String?>(null) }
    var pendingDeleteVl by remember { mutableStateOf(false) }
    var pendingClearAll by remember { mutableStateOf(false) }
    val enrollRecorder = remember { AudioRecorder(context.applicationContext) }
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

    // Voice lock 실시간 테스트 미터 & 현재 환경 샘플 보강 상태
    var vlLiveActive by remember { mutableStateOf(false) }
    var vlLiveStopper by remember { mutableStateOf<(() -> Unit)?>(null) }
    var vlLiveSim by remember { mutableFloatStateOf(0f) }
    var vlLiveRmsDb by remember { mutableFloatStateOf(-60f) }
    var vlLiveClipped by remember { mutableStateOf(false) }
    var vlLiveSpeech by remember { mutableStateOf(false) }
    var vlLiveRoutedDevice by remember { mutableStateOf("") }
    var vlLiveHasReading by remember { mutableStateOf(false) }
    var vlLiveError by remember { mutableStateOf<String?>(null) }
    var vlAppendRecording by remember { mutableStateOf(false) }
    var vlAppending by remember { mutableStateOf(false) }
    var vlAppendSec by remember { mutableFloatStateOf(0f) }
    var vlAppendStatus by remember { mutableStateOf<String?>(null) }

    fun stopLiveVoiceTest() {
        vlLiveStopper?.invoke()
        vlLiveStopper = null
        vlLiveActive = false
    }

    fun snapshot() = Settings(
        sttModel = sttModel.trim(), sttLanguage = sttLanguage,
        vadAutoStop = vadAutoStop, autoStopSeconds = autoStopSeconds, autoEnterSeconds = autoEnterSeconds, headlessRecording = headlessRecording, promptExample = promptExample, pipelinedWhisper = pipelinedWhisper, quietMode = quietMode, quietModel = quietModel, npuDiagnostics = npuDiagnostics, uiLanguage = uiLanguage, bubbleOnlyOnFields = bubbleOnlyOnFields,
        pcSend = pcSend, pcHost = pcHost.trim(), pcCode = pcCode.trim(), pcType = pcType, pcEnter = pcEnter,
        pcProfiles = pcProfiles, pcActiveProfile = pcActiveProfile,
        reviewBeforeInsert = reviewBeforeInsert,
        hasCompletedOnboarding = true,
        speakerGate = speakerGate, voiceIsolation = voiceIsolation,
        audioFocusMode = audioFocusMode,
        preferExternalMic = preferExternalMic,
        externalMicExcludeDevices = externalMicExcludeDevices,
        autoEnterExcludePackages = autoEnterExcludePackages,
    )

    // Persist silently on every change (the design saves immediately).
    fun persist() {
        pendingDebounceJob?.cancel()
        pendingDebounceJob = null
        hasPendingDebouncedSave = false
        if (pendingSyncPcProfile) {
            pendingSyncPcProfile = false
            pcProfiles = PcLink.syncActiveProfileFields(snapshot()).pcProfiles
        }
        val snap = snapshot()
        launch {
            repo.save(snap)
            BubbleService.instance?.refreshGating()
        }
    }

    /** 디바운스 대기 중인 텍스트 입력 변경이 있으면 화면 이탈/일시정지 시 즉시 저장한다. */
    fun flushPendingPersist() {
        if (!loaded || !hasPendingDebouncedSave) return
        persist()
    }

    /** 자유 텍스트 입력의 키스트로크마다 DataStore/JSON 쓰기가 폭주하지 않도록 350ms 디바운스한다. */
    fun persistDebounced(syncPcProfile: Boolean = false) {
        if (syncPcProfile) pendingSyncPcProfile = true
        hasPendingDebouncedSave = true
        pendingDebounceJob?.cancel()
        pendingDebounceJob = uiScope.launch {
            delay(350L)
            persist()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            flushPendingPersist()
            stopLiveVoiceTest()
            enrollRecorder.cancel()
        }
    }

    DisposableEffect(page) {
        onDispose {
            flushPendingPersist()
            if (page == SettingsPage.VOICE_LOCK) {
                stopLiveVoiceTest()
                if (vlEnrollRecording || vlAppendRecording) {
                    vlEnrollRecording = false
                    vlAppendRecording = false
                    enrollRecorder.cancel()
                }
            }
        }
    }

    val overlayLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (android.provider.Settings.canDrawOverlays(context)) { SetupUtils.startBubble(context); bubbleOn = true }
        else Toast.makeText(context, tr("Permission needed to show the bubble"), Toast.LENGTH_SHORT).show()
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> notifOn = granted }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> micGranted = granted }
    var btConnectGranted by remember { mutableStateOf(AudioRecorder.hasBluetoothConnectPermission(context)) }
    val btConnectLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        btConnectGranted = granted
        if (!granted) {
            vlErrorMsg = tr("Bluetooth permission is required to record from a Bluetooth mic.")
        }
    }
    val a11yLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        a11yEnabled = SetupUtils.accessibilityEnabled(context)
    }
    fun openA11ySettings() = a11yLauncher.launch(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))

    fun enableBubble() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notifOn) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (!android.provider.Settings.canDrawOverlays(context)) {
            overlayLauncher.launch(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
        } else { SetupUtils.startBubble(context); bubbleOn = true }
    }

    LaunchedEffect(Unit) {
        val s = repo.get()
        sttModel = s.sttModel
        // A blank id, or one a previous build offered (Parakeet, the Hinglish fine-tune), shows
        // here as the downloaded Whisper model that will actually run, so the list has an active
        // row. Only when that model is on disk: an "Active" row hides its own Get button.
        val readySet = withContext(Dispatchers.IO) {
            WhisperModelManager.MODELS.filter { WhisperModelManager.isReady(context, it.id) }.map { it.id }.toSet()
        }
        readyModelIds = readySet
        if (OnDeviceStt.resolveModel(sttModel) != sttModel) {
            val running = withContext(Dispatchers.IO) { OnDeviceStt.resolveModel(context, sttModel) }
            if (running in readySet) sttModel = running
        }
        sttLanguage = DictationLanguage.normalize(s.sttLanguage)
        vadAutoStop = s.vadAutoStop; autoStopSeconds = s.autoStopSeconds; autoEnterSeconds = s.autoEnterSeconds; headlessRecording = s.headlessRecording; promptExample = s.promptExample; pipelinedWhisper = s.pipelinedWhisper; quietMode = s.quietMode; quietModel = s.quietModel; npuDiagnostics = s.npuDiagnostics; bubbleOnlyOnFields = s.bubbleOnlyOnFields
        speakerGate = s.speakerGate; voiceIsolation = s.voiceIsolation
        audioFocusMode = s.audioFocusMode; preferExternalMic = s.preferExternalMic; externalMicExcludeDevices = s.externalMicExcludeDevices; autoEnterExcludePackages = s.autoEnterExcludePackages
        pcSend = s.pcSend; pcHost = s.pcHost; pcCode = s.pcCode; pcType = s.pcType; pcEnter = s.pcEnter
        pcProfiles = s.pcProfiles; pcActiveProfile = s.pcActiveProfile
        reviewBeforeInsert = s.reviewBeforeInsert
        uiLanguage = s.uiLanguage
        vlModelsReady = withContext(Dispatchers.IO) { VoiceLockManager.isModelsReady(context) }
        vlBuiltinReady = withContext(Dispatchers.IO) { VoiceLockManager.hasProfile(context, VoiceLockManager.ProfileSlot.BUILTIN) }
        vlExternalReady = withContext(Dispatchers.IO) { VoiceLockManager.hasProfile(context, VoiceLockManager.ProfileSlot.EXTERNAL) }
        vlExtMicName = AudioRecorder.connectedExternalInputName(context)
        // The screen was composed with whatever language was active before the setting was
        // read; redraw it once if the saved choice differs.
        if (I18n.mode != s.uiLanguage) {
            I18n.mode = s.uiLanguage
            (context as? android.app.Activity)?.recreate()
        }
        a11yEnabled = SetupUtils.accessibilityEnabled(context)
        notifOn = SetupUtils.notificationsGranted(context)
        micGranted = SetupUtils.micGranted(context)
        loaded = true
    }

    // 모델 다운로드·가져오기·삭제 후 백그라운드에서 준비 상태 맵만 갱신한다.
    LaunchedEffect(modelsRev) {
        if (modelsRev > 0) {
            readyModelIds = withContext(Dispatchers.IO) {
                WhisperModelManager.MODELS.filter { WhisperModelManager.isReady(context, it.id) }.map { it.id }.toSet()
            }
        }
    }

    // 딥링크(soksak://pair) 등으로 특정 설정 페이지를 열어야 할 때 최신 PC 상태를 반영해 진입한다.
    LaunchedEffect(initialPage) {
        if (initialPage != null) {
            if (initialPage == SettingsPage.PC) {
                val s = repo.get()
                pcSend = s.pcSend
                pcHost = s.pcHost
                pcCode = s.pcCode
                pcType = s.pcType
                pcEnter = s.pcEnter
                pcProfiles = s.pcProfiles
                pcActiveProfile = s.pcActiveProfile
                pcTestStatus = ""
            }
            page = initialPage
            onInitialPageConsumed()
        }
    }

    // The bubble's menu writes these while this screen stays composed (it is a tab on Home, and
    // stays alive behind other apps). Read once, the rows went stale, and the next change made
    // here saved the whole stale snapshot over what the bubble had set. Only the fields the bubble
    // writes are followed, and only when the stored value moves: text being typed here is saved
    // on every keystroke, and re-applying an older save would eat characters.
    LaunchedEffect(Unit) {
        var last: Settings? = null
        repo.settings.collect { s ->
            val prev = last
            last = s
            if (prev == null) return@collect
            SettingsSync.changedByOthers(prev, s).let { c ->
                if (c.quietMode != null) quietMode = c.quietMode
                if (c.quietModel != null) quietModel = c.quietModel
                if (c.sttModel != null) sttModel = c.sttModel
                if (c.pcSend != null) pcSend = c.pcSend
                if (c.pcType != null) pcType = c.pcType
                if (c.pcEnter != null) pcEnter = c.pcEnter
                if (c.pcActiveProfile != null) {
                    pcActiveProfile = c.pcActiveProfile
                    pcProfiles = s.pcProfiles
                    pcHost = s.pcHost
                    pcCode = s.pcCode
                    pcType = s.pcType
                    pcEnter = s.pcEnter
                    pcTestStatus = ""
                }
                if (c.voiceIsolation != null) voiceIsolation = c.voiceIsolation
                if (c.autoEnterSeconds != null) autoEnterSeconds = c.autoEnterSeconds
            }
        }
    }

    // Re-check the permission rows every time the screen resumes. None of these grants deliver a
    // result callback (see SetupUtils' header), and accessibility in particular gets revoked out
    // from under the app by OEM battery managers and Play Protect's restricted settings — so a
    // row read once at first composition goes stale and tells the user auto-insert is on when it
    // isn't. This is also where the bubble self-heals if its service was killed.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> {
                    a11yEnabled = SetupUtils.accessibilityEnabled(context)
                    notifOn = SetupUtils.notificationsGranted(context)
                    micGranted = SetupUtils.micGranted(context)
                    btConnectGranted = AudioRecorder.hasBluetoothConnectPermission(context)
                    val wanted = BubblePrefs.enabled(context) && SetupUtils.canDrawOverlays(context)
                    if (!BubbleService.isRunning && wanted) SetupUtils.startBubble(context)
                    // `isRunning` only flips in the service's onCreate, which hasn't happened yet on
                    // the line after startForegroundService — so trust the intent we just acted on
                    // rather than reading back a flag that is still false.
                    bubbleOn = BubbleService.isRunning || wanted
                }
                // 백그라운드 전환·화면 꺼짐 시 실시간 음성 테스트·등록 녹음을 즉시 중지해 블루투스 통신 모드 잔류를 막는다.
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    stopLiveVoiceTest()
                    if (vlEnrollRecording || vlAppendRecording) {
                        vlEnrollRecording = false
                        vlAppendRecording = false
                        enrollRecorder.cancel()
                    }
                    flushPendingPersist()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    // Fill the screen while settings load: as a tab on Home this sits in an AnimatedContent, and a
    // zero-size first frame made it shrink the content area and spring back (seen on the phone).
    if (!loaded) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { HeroHeader() }
        return
    }

    // Device-fit inputs for the on-device model list below. Computed once per screen: reading
    // ActivityManager and free space on every recomposition would be wasteful, and neither
    // answer changes while Settings is open.
    val fit = remember { DeviceFit.plan(context) }
    val recommendedId = fit.sttModel
    val deviceHint = remember(I18n.korean) { DeviceFit.recommendationLabel(context) }

    // Issue #53: a downloaded model you no longer want. Holds what's pending while the
    // confirmation is up; null when nothing is.
    var pendingDelete by remember { mutableStateOf<DeletableModel?>(null) }

    // Language picker (issue: params.language was hardcoded to "en" in the JNI).
    var pickingLanguage by remember { mutableStateOf(false) }

    val modelOptions = remember(recommendedId) { sttModelOptions(recommendedId) }

    fun sttModelState(id: String): String = when {
        sttModel == id -> "active"
        dlId == id -> "downloading"
        id in readyModelIds -> "downloaded"
        else -> "idle"
    }

    // Backup of the dictionary + settings (no secrets), to move them to another install.
    val backupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        launch {
            val msg = try {
                val extra = Backup.ExtraPrefs(
                    keepHistory = DictationHistory.keepHistory(context),
                    pendingKeepDays = PendingAudio.keepDays(context),
                    bubbleEnabled = BubblePrefs.enabled(context),
                    bubbleX = BubblePrefs.x(context).takeIf { it != BubblePrefs.UNSET },
                    bubbleY = BubblePrefs.y(context).takeIf { it != BubblePrefs.UNSET },
                )
                val json = Backup.encode(snapshot(), VocabRepository(context).rawJson() ?: "[]", extra)
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(json.toByteArray()) }
                }
                tr("Backup saved.")
            } catch (e: Exception) { e.message ?: tr("Backup failed.") }
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
                }
                val restored = Backup.decode(text, repo.get())
                restored.vocabJson?.let { VocabRepository(context).replaceJson(it) }
                repo.save(restored.settings)
                withContext(Dispatchers.IO) {
                    restored.extraPrefs.keepHistory?.let { keep ->
                        DictationHistory.setKeepHistory(context, keep)
                        if (!keep) PendingAudio.purgeAll(context)
                    }
                    restored.extraPrefs.pendingKeepDays?.let { days ->
                        PendingAudio.setKeepDays(context, days)
                    }
                    restored.extraPrefs.bubbleEnabled?.let { enabled ->
                        BubblePrefs.setEnabled(context, enabled)
                    }
                    val bx = restored.extraPrefs.bubbleX
                    val by = restored.extraPrefs.bubbleY
                    if (bx != null && by != null) {
                        BubblePrefs.setPosition(context, bx, by)
                    }
                }
                BubbleService.instance?.refreshGating()
                I18n.mode = restored.settings.uiLanguage
                Toast.makeText(context, tr("Backup restored."), Toast.LENGTH_LONG).show()
                // Every field on this screen is state read once at start; reread them all.
                (context as? android.app.Activity)?.recreate()
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: tr("Restore failed."), Toast.LENGTH_LONG).show()
            }
        }
    }

    // Import-only models (no public URL): the user picks the ggml file the convert-model
    // workflow published, and it is copied into the model slot.
    var importTarget by remember { mutableStateOf<String?>(null) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = importTarget
        importTarget = null
        if (uri == null || id == null) return@rememberLauncherForActivityResult
        dlId = id; dlProgress = 0f
        launch {
            try {
                WhisperModelManager.importFrom(context, id, uri) { p -> dlProgress = p }
                sttModel = id; dlId = null; readyModelIds = readyModelIds + id; modelsRev++; persist()
            } catch (e: Exception) {
                dlId = null
                Toast.makeText(context, e.message ?: tr("Import failed"), Toast.LENGTH_LONG).show()
            }
        }
    }

    fun checkUpdate() {
        updateStatus = tr("Checking…")
        AppUpdater.lastResult.value = null // a stale "Installer opened" must not hide the answer
        uiScope.launch {
            updateStatus = try {
                val r = AppUpdater.latest()
                val cur = AppUpdater.installedVersionCode(context)
                UpdateCheck.offer(r, cur, prompt = false)
                if (r.versionCode > cur) trf("Build %s is available.", r.run)
                else trf("Up to date (build %s).", r.run)
            } catch (e: Exception) { e.message ?: tr("Check failed.") }
        }
    }

    fun installUpdate(r: AppUpdater.Release) {
        if (!AppUpdater.canInstall(context, r)) {
            updateStatus = tr("Allow Soksak to install updates, then tap Update again.")
            context.startActivity(AppUpdater.installPermissionIntent(context))
            return
        }
        updateProgress = 0f
        launch {
            try {
                AppUpdater.downloadAndInstall(context, r) { p -> updateProgress = p }
                updateStatus = if (r.canApplyCodePatch) tr("Code patch applied. Restarting…")
                else tr("Installing… confirm if Android asks.")
            } catch (e: Exception) {
                updateStatus = e.message ?: tr("Update failed.")
            } finally {
                updateProgress = null
            }
        }
    }

    // 탭 전환마다 GitHub API를 반복 호출하지 않도록 10분 쓰로틀(UpdateCheck.due)을 적용한다.
    LaunchedEffect(loaded) {
        if (loaded && UpdateCheck.due()) checkUpdate()
    }

    fun needsImport(id: String): Boolean = WhisperModelManager.model(id).importOnly

    fun downloadStt(id: String) {
        dlId = id; dlProgress = 0f
        launch {
            try {
                WhisperModelManager.download(context, id) { p -> dlProgress = p }
                sttModel = id; dlId = null; readyModelIds = readyModelIds + id; modelsRev++; persist()
            } catch (e: Exception) {
                dlId = null; Toast.makeText(context, e.message ?: tr("Download failed"), Toast.LENGTH_LONG).show()
            }
        }
    }
    /**
     * Delete a downloaded model and refresh the list. Never called for the active model — the
     * row only offers it on a downloaded, inactive one — so nothing the app is about to load
     * can disappear underneath it.
     */
    fun deleteModel(target: DeletableModel) {
        launch {
            val freed = WhisperModelManager.delete(context, target.id)
            readyModelIds = readyModelIds - target.id
            modelsRev++
            val mb = freed / (1024 * 1024)
            Toast.makeText(
                context,
                if (mb > 0) trf("Deleted %s — %sMB freed", target.label, mb) else trf("Deleted %s", target.label),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    // The index keeps its place while a page is open; each page starts at its top.
    val indexScroll = rememberScrollState()
    // Index and page slide past each other the way Home and Settings do. `shown` is the page
    // this pane draws: during the slide the outgoing and incoming panes are both composed.
    AnimatedContent(
        targetState = page,
        transitionSpec = {
            val forward = targetState != null
            slideInHorizontally(tween(250)) { if (forward) it else -it } togetherWith
                slideOutHorizontally(tween(250)) { if (forward) -it else it }
        },
        label = "settings page",
    ) { shown ->
    val paneScroll = if (shown == null) indexScroll else rememberScrollState()
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).verticalScroll(paneScroll)) {
        HeroHeader(shown?.let { tr(it.title) }, onBack = if (shown != null) ({ page = null }) else null)

        Column(
            Modifier.fillMaxWidth().padding(16.dp), // the bottom bar keeps clear of the navigation bar
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            // ---------------- SETUP STATUS ----------------
            if (shown == null) UpdateBanner { page = SettingsPage.UPDATES }
            val setupComplete = bubbleOn && a11yEnabled && micGranted
            if (shown == null) SetupStatusCard(setupComplete) {
                if (!setupComplete) {
                    StatusRow(tr("Microphone"), if (micGranted) tr("On") else tr("Needed to hear you"), micGranted) {
                        if (!micGranted) PillButton(tr("Enable")) { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                    }
                    StatusRow(tr("Floating bubble"), if (bubbleOn) tr("On") else tr("Tap-to-talk over any app"), bubbleOn) {
                        if (!bubbleOn) PillButton(tr("Enable")) { enableBubble() }
                    }
                    StatusRow(tr("Auto-insert"), if (a11yEnabled) tr("On") else tr("Types text into the field you're in"), a11yEnabled) {
                        PillButton(if (a11yEnabled) tr("Manage") else tr("Enable")) {
                            // Enabling is a first-time grant → show the required disclosure first.
                            // "Manage" (already enabled) goes straight to system settings.
                            if (a11yEnabled) openA11ySettings() else showA11yConsent = true
                        }
                    }
                }
            }

            if (pickingLanguage) {
                LanguageDialog(
                    current = sttLanguage,
                    onPick = { code ->
                        sttLanguage = code
                        pickingLanguage = false
                        persist()
                    },
                    onDismiss = { pickingLanguage = false },
                )
            }

            pendingDelete?.let { target ->
                DeleteModelDialog(
                    target = target,
                    onConfirm = { deleteModel(target); pendingDelete = null },
                    onDismiss = { pendingDelete = null },
                )
            }

            if (pendingDeleteVl) {
                DeleteModelDialog(
                    target = DeletableModel(
                        "voicelock",
                        tr("Voice lock models"),
                        if (NpuSupport.available) "~93MB" else "~105MB",
                    ),
                    onConfirm = {
                        pendingDeleteVl = false
                        launch {
                            val freed = VoiceLockManager.deleteModels(context)
                            vlModelsReady = false
                            voiceIsolation = false
                            persist()
                            val mb = freed / (1024 * 1024)
                            Toast.makeText(
                                context,
                                if (mb > 0) trf("Deleted %s — %sMB freed", tr("Voice lock models"), mb)
                                else trf("Deleted %s", tr("Voice lock models")),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                    onDismiss = { pendingDeleteVl = false },
                )
            }

            if (showA11yConsent) {
                AccessibilityConsentDialog(
                    onConfirm = {
                        showA11yConsent = false
                        AccessibilityConsent.record(context)
                        openA11ySettings()
                    },
                    onDismiss = { showA11yConsent = false },
                )
            }

            if (showSaveProfileDialog) {
                AlertDialog(
                    onDismissRequest = { showSaveProfileDialog = false },
                    title = { Text(tr("Save PC profile")) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                tr("Give this computer a short name so you can switch between PCs quickly."),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            KeyField(profileNameDraft, tr("e.g. Work laptop")) { profileNameDraft = it }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            val updated = PcLink.saveCurrentAsProfile(snapshot(), profileNameDraft)
                            pcProfiles = updated.pcProfiles
                            pcActiveProfile = updated.pcActiveProfile
                            pcHost = updated.pcHost
                            pcCode = updated.pcCode
                            showSaveProfileDialog = false
                            persist()
                        }) { Text(tr("Save")) }
                    },
                    dismissButton = {
                        TextButton(onClick = { showSaveProfileDialog = false }) { Text(tr("Cancel")) }
                    },
                )
            }

            if (pendingClearAll) {
                AlertDialog(
                    onDismissRequest = { pendingClearAll = false },
                    title = { Text(tr("Clear all data?")) },
                    text = {
                        Text(
                            tr("This permanently deletes your dictation history, stats, saved recordings, personal dictionary, and voice profile on this device. This cannot be undone."),
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            pendingClearAll = false
                            launch {
                                withContext(Dispatchers.IO) {
                                    DictationHistory.clearFeed(context)
                                    DictationHistory.clearStats(context)
                                    LastDictation.set(context, "")
                                    runCatching { java.io.File(context.applicationContext.filesDir, "last_dictation.txt").delete() }
                                    PendingAudio.purgeAll(context)
                                    VocabRepository(context).clear()
                                    VoiceLockManager.clearAllProfiles(context)
                                }
                                vlBuiltinReady = false
                                vlExternalReady = false
                                if (voiceIsolation) {
                                    voiceIsolation = false
                                    persist()
                                }
                                Toast.makeText(context, tr("All on-device data cleared"), Toast.LENGTH_SHORT).show()
                            }
                        }) { Text(tr("Clear"), color = statusColors().danger) }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingClearAll = false }) { Text(tr("Cancel")) }
                    },
                )
            }

            // ---------------- INDEX ----------------
            if (shown == null) {
                fun open(p: SettingsPage): () -> Unit = { page = p }
                fun start(c: Class<*>): () -> Unit = { context.startActivity(Intent(context, c)) }
                val modelLabel = WhisperModelManager.MODELS.firstOrNull { it.id == sttModel }?.label
                val modelsSub = if (modelLabel != null) {
                    "${ModelPicker.compactModelLabel(modelLabel)} · ${DictationLanguage.displayLabel(sttLanguage)}"
                } else {
                    tr("Model, dictation language, style example")
                }
                val dictationSub = dictationIndexSummary(
                    quietMode = quietMode,
                    autoEnterSeconds = autoEnterSeconds,
                    vadAutoStop = vadAutoStop,
                    autoStopSeconds = autoStopSeconds,
                )
                val voiceLockSub = voiceLockIndexSummary(
                    profileReady = vlProfileReady,
                    speakerGate = speakerGate,
                    voiceIsolation = voiceIsolation,
                )
                Section(tr("Dictation")) {
                    Card {
                        IndexRow(Icons.Outlined.GraphicEq, tr(SettingsPage.MODELS.title), modelsSub, open(SettingsPage.MODELS))
                        Divider()
                        IndexRow(Icons.Outlined.Tune, tr(SettingsPage.DICTATION.title), dictationSub, open(SettingsPage.DICTATION))
                        Divider()
                        IndexRow(Icons.Outlined.RecordVoiceOver, tr(SettingsPage.VOICE_LOCK.title), voiceLockSub, open(SettingsPage.VOICE_LOCK))
                        Divider()
                        IndexRow(Icons.Outlined.Science, tr("Compare models"), tr("Re-run a recent dictation on every model"), start(CompareActivity::class.java))
                    }
                }
                Section(tr("Bubble & PC")) {
                    Card {
                        IndexRow(Icons.Outlined.ChatBubbleOutline, tr(SettingsPage.BUBBLE.title), if (bubbleOn) tr("On") else tr("Off"), open(SettingsPage.BUBBLE))
                        Divider()
                        val snapPc = snapshot()
                        val pcModeIdx = PcLink.mode(snapPc)
                        val activePcName = activePcProfile?.name?.takeIf { it.isNotBlank() }
                        val pcSub = if (pcModeIdx != PcLink.OFF && activePcName != null) {
                            "${tr(PcLink.label(pcModeIdx))} · $activePcName"
                        } else {
                            tr(PcLink.label(pcModeIdx))
                        }
                        IndexRow(Icons.Outlined.Computer, tr(SettingsPage.PC.title), pcSub, open(SettingsPage.PC))
                    }
                }
                Section(tr("Personalization")) {
                    Card {
                        IndexRow(Icons.Outlined.Book, tr("Personal dictionary"), tr("Names & terms you taught it"), start(VocabActivity::class.java))
                        Divider()
                        IndexRow(Icons.Outlined.AutoFixHigh, tr("Learned from edits"), tr("Corrections it remembered"), start(LearnedVocabActivity::class.java))
                        Divider()
                        IndexRow(Icons.Outlined.Contacts, tr("Import from contacts"), tr("Matched on-device · never uploaded"), start(ContactsImportActivity::class.java))
                    }
                }
                Section(tr("App")) {
                    Card {
                        IndexRow(
                            Icons.Outlined.Lock,
                            tr(SettingsPage.PRIVACY.title),
                            privacyIndexSummary(keepHistory = keepHistory, audioKeepDays = audioKeepDays),
                            open(SettingsPage.PRIVACY),
                        )
                        Divider()
                        IndexRow(
                            Icons.Outlined.SystemUpdate, tr(SettingsPage.UPDATES.title),
                            latestBuild?.let { trf("Build %s is available.", it.run) } ?: trf("Installed: %s", prettyInstalledVersion),
                            open(SettingsPage.UPDATES), highlight = latestBuild != null,
                        )
                        Divider()
                        IndexRow(Icons.Outlined.BugReport, tr(SettingsPage.TROUBLE.title), tr("Debug log, report a problem"), open(SettingsPage.TROUBLE))
                        Divider()
                        IndexRow(Icons.Outlined.SettingsIcon, tr(SettingsPage.GENERAL.title), tr("Language, backup, licenses"), open(SettingsPage.GENERAL))
                    }
                }
            }

            // ---------------- MODELS & LANGUAGE ----------------
            if (shown == SettingsPage.MODELS) Section {
                Card {
                    Padded {
                        Text(tr("Models download once, then run fully offline."),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(6.dp))
                        // Which model suits *this* phone, not which is biggest. The list
                        // below shows every option regardless — this is the hint that keeps
                        // someone on a 3GB device from picking the 488MB one and hitting an
                        // out-of-memory failure they have no way to diagnose.
                        Text(deviceHint,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(12.dp))
                        modelOptions.forEach { m ->
                            ModelRow(
                                name = m.name, meta = m.meta, recommended = m.recommended,
                                state = sttModelState(m.id), progress = dlProgress,
                                getLabel = if (needsImport(m.id)) tr("Import") else tr("Get"),
                                onGet = {
                                    if (needsImport(m.id)) {
                                        importTarget = m.id
                                        importLauncher.launch(arrayOf("*/*"))
                                    } else downloadStt(m.id)
                                },
                                onUse = { NpuLoadGuard.reset(context, m.id); sttModel = m.id; persist() },
                                onDelete = {
                                    pendingDelete = DeletableModel(m.id, m.name, m.meta)
                                },
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                    }
                    Divider()
                    LanguageRow(current = sttLanguage) { pickingLanguage = true }
                    Divider()
                    Padded {
                        Label(tr("Style example"))
                        Spacer(Modifier.height(6.dp))
                        Text(tr("A sentence the way you usually dictate. Whisper copies its style: English terms stay in English, punctuation matches. Leave blank to turn off."),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        // Wraps: on one line the default sentence was cut off after "…정리한 다음".
                        KeyField(promptExample, tr("e.g. GitLab에 MR 올려줘."), singleLine = false) { promptExample = it.replace('\n', ' '); persistDebounced() }
                    }
                }
            }

            // ---------------- RECORDING & INSERTING ----------------
            if (shown == SettingsPage.DICTATION) Section {
                Card {
                    ToggleRow(
                        tr("Transcribe while you talk"),
                        tr("Whisper models start on what you've said at each pause, so only the last few seconds are left when you stop. Also keeps long dictations from losing sentences."),
                        pipelinedWhisper,
                    ) { pipelinedWhisper = it; persist() }
                    Divider()
                    ToggleRow(tr("Auto-stop on pause"), tr("End recording when you stop talking"), vadAutoStop) { vadAutoStop = it; persist() }
                    if (vadAutoStop) {
                        Divider()
                        // Tap cycles 1.6s → 2.2s → 3s → 5s.
                        NavRow(tr("Auto-stop wait"), trf("Stops after %ss of silence · tap to change", "%.1f".format(autoStopSeconds).removeSuffix(".0"))) {
                            val i = AUTO_STOP_CHOICES.indexOf(autoStopSeconds)
                            autoStopSeconds = AUTO_STOP_CHOICES[(i + 1).mod(AUTO_STOP_CHOICES.size)]
                            persist()
                        }
                    }
                    Divider()
                    // Tap cycles off → 1s → 2s → 3s → 5s.
                    NavRow(
                        tr("Auto Enter"),
                        if (autoEnterSeconds <= 0.0) tr("Off · tap to change")
                        else trf("Presses Enter %ss after inserting; tap the bubble to stop it · tap to change", "%.1f".format(autoEnterSeconds).removeSuffix(".0")),
                    ) {
                        autoEnterSeconds = nextAutoEnter(autoEnterSeconds)
                        persist()
                    }
                    Divider()
                    Padded {
                        val excludedCount = remember(autoEnterExcludePackages) {
                            Settings(autoEnterExcludePackages = autoEnterExcludePackages).excludedPackageSet().size
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Label(tr("Auto Enter excluded apps"))
                            if (excludedCount > 0) {
                                Badge(
                                    trf("%s excluded", excludedCount),
                                    MaterialTheme.colorScheme.primary,
                                    MaterialTheme.colorScheme.primaryContainer,
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            tr("Package names where Auto Enter is skipped (comma or newline separated, e.g. com.kakao.talk, com.Slack)."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        KeyField(
                            value = autoEnterExcludePackages,
                            placeholder = "com.kakao.talk, com.Slack",
                            singleLine = false,
                        ) {
                            autoEnterExcludePackages = it
                            persistDebounced()
                        }
                    }
                    Divider()
                    Padded {
                        Label(tr("Audio focus while recording"))
                        Spacer(Modifier.height(4.dp))
                        Text(
                            tr("Choose what happens to music or videos playing on your phone while you dictate."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(11.dp))
                        Segment(
                            options = listOf(
                                AUDIO_FOCUS_OFF to tr("Off"),
                                AUDIO_FOCUS_DUCK to tr("Lower volume"),
                                AUDIO_FOCUS_PAUSE to tr("Pause"),
                            ),
                            selected = audioFocusMode,
                            onSelect = { mode ->
                                audioFocusMode = mode
                                persist()
                            },
                        )
                    }
                    Divider()
                    ToggleRow(
                        tr("Prefer Bluetooth or external mic"),
                        tr("Route recording to a connected Bluetooth or wired microphone when available"),
                        preferExternalMic,
                    ) { on ->
                        preferExternalMic = on
                        persist()
                        if (on && !btConnectGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            btConnectLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                        }
                    }
                    if (preferExternalMic) {
                        Divider()
                        Padded {
                            val excludedMics = remember(externalMicExcludeDevices) {
                                Settings(externalMicExcludeDevices = externalMicExcludeDevices).excludedExternalMicSet()
                            }
                            val connectedExtProduct = remember(shown, preferExternalMic, btConnectGranted) {
                                AudioRecorder.connectedExternalInputProductName(context)
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Label(tr("Excluded external mics"))
                                if (excludedMics.isNotEmpty()) {
                                    Badge(
                                        trf("%s excluded", excludedMics.size),
                                        MaterialTheme.colorScheme.primary,
                                        MaterialTheme.colorScheme.primaryContainer,
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                tr("Devices listed here (e.g. car Bluetooth name) skip call-mode routing and use the phone mic instead (comma or newline separated)."),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            KeyField(
                                value = externalMicExcludeDevices,
                                placeholder = "MY CAR, Genesis",
                                singleLine = false,
                            ) {
                                externalMicExcludeDevices = it
                                persistDebounced()
                            }
                            if (connectedExtProduct != null && !AudioRecorder.isDeviceExcluded(connectedExtProduct, excludedMics)) {
                                Spacer(Modifier.height(8.dp))
                                PillOutline(trf("Exclude %s", connectedExtProduct)) {
                                    externalMicExcludeDevices = if (externalMicExcludeDevices.isBlank()) {
                                        connectedExtProduct
                                    } else {
                                        "${externalMicExcludeDevices.trimEnd()}, $connectedExtProduct"
                                    }
                                    persist()
                                }
                            }
                        }
                    }
                    Divider()
                    ToggleRow(
                        tr("Quiet mode"),
                        tr("For whispering in a quiet office: keeps the whole recording, stops on your own voice level instead of the speech detector, and uses its own model. Also in the bubble's menu (hold or flick up on the bubble)."),
                        quietMode,
                    ) { quietMode = it; persist() }
                    if (quietMode) {
                        Divider()
                        // Tap cycles through downloaded models; Small ACFT hears whispers best.
                        val ready = remember(readyModelIds) {
                            WhisperModelManager.MODELS.filter { it.id in readyModelIds }
                        }
                        val label = WhisperModelManager.MODELS.firstOrNull { it.id == quietModel }?.label ?: quietModel
                        NavRow(tr("Quiet mode model"), trf("%s · tap to change", label)) {
                            if (ready.isNotEmpty()) {
                                val i = ready.indexOfFirst { it.id == quietModel }
                                quietModel = ready[(i + 1).mod(ready.size)].id
                                persist()
                            }
                        }
                    }
                    Divider()
                    ToggleRow(
                        tr("Record without the sheet"),
                        tr("Keep the app you're typing in focused. On-device only; open Soksak once after a reboot"),
                        headlessRecording,
                    ) { headlessRecording = it; persist() }
                    Divider()
                    ToggleRow(
                        tr("Review before inserting"),
                        tr("Show the text and wait, instead of typing it straight into the field"),
                        reviewBeforeInsert,
                    ) { reviewBeforeInsert = it; persist() }
                }
                // 저장하는 설정 필드가 아니라 인식 서비스 구성요소의 켜짐 상태다(OtherAppsDictation).
                var otherAppsDictation by remember { mutableStateOf(OtherAppsDictation.isOn(context)) }
                Card {
                    ToggleRow(
                        tr("Dictation for other apps"),
                        tr("Let apps that use Android's speech recognizer ask Soksak to transcribe. The text goes only to the app that asked and is not kept in history. If no sound arrives when Soksak is called off screen, turn on the floating bubble or Auto-insert."),
                        otherAppsDictation,
                    ) {
                        OtherAppsDictation.set(context, it)
                        otherAppsDictation = OtherAppsDictation.isOn(context)
                    }
                }
            }

            // ---------------- VOICE LOCK ----------------
            // Enrollment is one recording per phrase (short, medium, long). The existing profile stays
            // in use until all of them are in and saved.
            val vlSelectedReady = if (vlSelectedSlot == VoiceLockManager.ProfileSlot.EXTERNAL) vlExternalReady else vlBuiltinReady

            fun routingMismatchMessage(slot: VoiceLockManager.ProfileSlot): String =
                if (slot == VoiceLockManager.ProfileSlot.EXTERNAL) {
                    tr("Recording fell back to the built-in mic and was cancelled. Check your headset connection and try again.")
                } else {
                    tr("Recording routed to an external mic and was cancelled. Disconnect the external mic and try again.")
                }

            fun clearVoiceClips() {
                for (i in vlClips.indices) vlClips[i] = null
            }

            fun saveVoiceProfile(slot: VoiceLockManager.ProfileSlot) {
                vlEnrolling = true
                launch {
                    try {
                        VoiceLockManager.enrollFromClips(context, vlClips.filterNotNull(), slot = slot)
                        if (slot == VoiceLockManager.ProfileSlot.EXTERNAL) vlExternalReady = true else vlBuiltinReady = true
                        vlEnrollActive = false
                        clearVoiceClips()
                        val readyMsg = if (slot == VoiceLockManager.ProfileSlot.EXTERNAL) {
                            tr("External voice profile is ready.")
                        } else {
                            tr("Your voice profile is ready.")
                        }
                        Toast.makeText(context, readyMsg, Toast.LENGTH_SHORT).show()
                    } catch (e: VoiceLockManager.InconsistentClipException) {
                        vlClips[e.index] = null
                        vlErrorMsg = trf("Phrase %s didn't sound like the others. Please read it again.", e.index + 1)
                    } catch (e: Exception) {
                        vlErrorMsg = tr(e.message ?: "Failed to save voice profile.")
                    } finally {
                        vlEnrolling = false
                    }
                }
            }

            fun finishVoiceEnroll() {
                if (!vlEnrollRecording) return
                vlEnrollRecording = false
                vlEnrolling = true
                vlErrorMsg = null
                val slot = vlSelectedSlot
                launch {
                    val samples = withContext(Dispatchers.IO) { enrollRecorder.stop() }
                    val routedExternal = enrollRecorder.lastRoutedExternal
                    val step = vlClips.indexOfFirst { it == null }
                    val clip = when {
                        AudioRecorder.isProfileSlotRoutingMismatch(slot, routedExternal) -> {
                            vlErrorMsg = routingMismatchMessage(slot)
                            null
                        }
                        samples == null || step < 0 -> {
                            vlErrorMsg = tr("Didn't catch enough of your voice. Please read the phrase again.")
                            null
                        }
                        else -> {
                            try {
                                VoiceLockManager.prepareClip(context, samples)
                            } catch (e: Exception) {
                                vlErrorMsg = tr(e.message ?: "Failed to save voice profile.")
                                null
                            }
                        }
                    }
                    vlEnrolling = false
                    if (clip != null) {
                        vlClips[step] = clip
                        if (vlClips.none { it == null }) saveVoiceProfile(slot)
                    }
                }
            }

            fun recordVoiceClip() {
                if (!micGranted) {
                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    return
                }
                if (vlEnrollRecording || vlEnrolling) return
                val slot = vlSelectedSlot
                val requireExternal = slot == VoiceLockManager.ProfileSlot.EXTERNAL
                if (requireExternal) {
                    if (!btConnectGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        btConnectLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                        return
                    }
                    val ext = AudioRecorder.connectedExternalInputName(context)
                    vlExtMicName = ext
                    if (ext == null) {
                        vlErrorMsg = tr("No Bluetooth or external microphone connected. Connect your earphones or headset and try again.")
                        return
                    }
                }
                vlErrorMsg = null
                vlEnrollSec = 0f
                vlEnrollLevel = 0f
                vlEnrollRecording = true
                uiScope.launch {
                    val startErr = withContext(Dispatchers.IO) {
                        runCatching {
                            enrollRecorder.start(
                                vadAutoStop = true,
                                hangoverSeconds = VoiceEnrollment.CLIP_AUTO_STOP_S,
                                rawCaptureOnly = true,
                                preferExternalMic = requireExternal,
                                preferBuiltinMic = !requireExternal,
                                onAutoStop = { finishVoiceEnroll() },
                            )
                        }.exceptionOrNull()
                    }
                    if (!vlEnrollRecording) {
                        if (startErr == null) withContext(Dispatchers.IO) { enrollRecorder.cancel() }
                        return@launch
                    }
                    if (startErr != null) {
                        vlEnrollRecording = false
                        vlErrorMsg = startErr.message ?: tr("Couldn't start the mic.")
                        return@launch
                    }
                    if (enrollRecorder.lastRoutedDevice.isNotEmpty() &&
                        AudioRecorder.isProfileSlotRoutingMismatch(slot, enrollRecorder.lastRoutedExternal)
                    ) {
                        vlEnrollRecording = false
                        withContext(Dispatchers.IO) { enrollRecorder.cancel() }
                        vlErrorMsg = routingMismatchMessage(slot)
                        return@launch
                    }
                    val startedAt = System.currentTimeMillis()
                    while (vlEnrollRecording && enrollRecorder.isRecording) {
                        if (enrollRecorder.lastRoutedDevice.isNotEmpty() &&
                            AudioRecorder.isProfileSlotRoutingMismatch(slot, enrollRecorder.lastRoutedExternal)
                        ) {
                            vlEnrollRecording = false
                            withContext(Dispatchers.IO) { enrollRecorder.cancel() }
                            vlErrorMsg = routingMismatchMessage(slot)
                            break
                        }
                        val sec = (System.currentTimeMillis() - startedAt) / 1000f
                        vlEnrollSec = sec
                        vlEnrollLevel = AudioRecorder.level(enrollRecorder.amplitude())
                        if (sec >= VoiceEnrollment.CLIP_MAX_S) {
                            finishVoiceEnroll()
                            break
                        }
                        delay(55)
                    }
                }
            }

            fun startVoiceEnroll() {
                if (vlEnrollRecording || vlEnrolling) return
                stopLiveVoiceTest()
                clearVoiceClips()
                vlEnrollActive = true
                recordVoiceClip()
            }

            fun cancelVoiceEnroll() {
                if (vlEnrollRecording) {
                    vlEnrollRecording = false
                    enrollRecorder.cancel()
                }
                vlEnrollActive = false
                clearVoiceClips()
                vlErrorMsg = null
            }

            fun selectVoiceSlot(slot: VoiceLockManager.ProfileSlot) {
                if (vlSelectedSlot == slot) {
                    if (slot == VoiceLockManager.ProfileSlot.EXTERNAL) {
                        vlExtMicName = AudioRecorder.connectedExternalInputName(context)
                    }
                    return
                }
                cancelVoiceEnroll()
                stopLiveVoiceTest()
                vlSelectedSlot = slot
                vlErrorMsg = null
                vlAppendStatus = null
                vlLiveError = null
                vlLiveHasReading = false
                vlLiveRoutedDevice = ""
                vlExtMicName = AudioRecorder.connectedExternalInputName(context)
            }

            if (shown == SettingsPage.VOICE_LOCK) Section {
                LaunchedEffect(shown) {
                    vlExtMicName = AudioRecorder.connectedExternalInputName(context)
                }
                Card {
                    Padded {
                        Text(
                            tr("Learn your voice once on this device to keep TV or nearby voices out and unlock voice isolation for noisy cafes."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        val vlState = when {
                            vlDownloading -> "downloading"
                            vlModelsReady && vlProfileReady -> "active"
                            vlModelsReady -> "downloaded"
                            else -> "idle"
                        }
                        ModelRow(
                            name = tr("Voice lock models"),
                            meta = trf("%s · speaker gate + voice isolation", if (NpuSupport.available) "~93MB" else "~105MB"),
                            recommended = false,
                            state = vlState,
                            progress = vlProgress,
                            onGet = {
                                if (vlDownloading) return@ModelRow
                                vlDownloading = true
                                vlProgress = 0f
                                vlErrorMsg = null
                                launch {
                                    try {
                                        VoiceLockManager.downloadModels(context) { p -> vlProgress = p }
                                        vlModelsReady = true
                                    } catch (e: Exception) {
                                        Toast.makeText(context, e.message ?: tr("Download failed"), Toast.LENGTH_LONG).show()
                                    } finally {
                                        vlDownloading = false
                                    }
                                }
                            },
                            onUse = { startVoiceEnroll() },
                            onDelete = if (vlModelsReady && !vlDownloading && !voiceIsolation) {
                                { pendingDeleteVl = true }
                            } else null,
                        )

                        if (vlModelsReady) {
                            Spacer(Modifier.height(12.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                listOf(
                                    Triple(VoiceLockManager.ProfileSlot.BUILTIN, tr("Built-in mic"), vlBuiltinReady),
                                    Triple(VoiceLockManager.ProfileSlot.EXTERNAL, tr("Bluetooth / external"), vlExternalReady),
                                ).forEach { (slot, label, ready) ->
                                    val selected = vlSelectedSlot == slot
                                    val bg = if (selected) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                    }
                                    val fg = if (selected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                    Column(
                                        Modifier.weight(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(bg)
                                            .clickable { selectVoiceSlot(slot) }
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            label,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                            color = fg,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            if (ready) tr("Registered") else tr("Not set"),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (ready) statusColors().good else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            if (vlSelectedSlot == VoiceLockManager.ProfileSlot.EXTERNAL) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    tr("Used automatically when dictating with a Bluetooth or external mic. Falls back to the built-in profile if empty."),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(4.dp))
                                val extMicLine = vlExtMicName?.let { trf("Connected external mic: %s", it) } ?: tr("No external mic connected")
                                Text(
                                    extMicLine,
                                    style = MonoEyebrow.trackedFor(extMicLine),
                                    color = if (vlExtMicName != null) statusColors().good else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            Column(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                    .padding(13.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                val vlStep = vlClips.indexOfFirst { it == null }
                                val activePhrases = VoiceEnrollment.activePhrases()
                                val phraseCount = activePhrases.size
                                val registeredText = if (vlSelectedSlot == VoiceLockManager.ProfileSlot.EXTERNAL) {
                                    tr("External voice profile is registered.")
                                } else {
                                    tr("Your voice is registered.")
                                }
                                Text(
                                    when {
                                        vlEnrollActive && vlStep >= 0 -> trf("Phrase %s of %s — read it at your normal pace:", vlStep + 1, phraseCount)
                                        vlEnrollActive && vlEnrolling -> tr("Saving voice signature…")
                                        vlEnrollActive -> tr("Failed to save voice profile.")
                                        vlSelectedReady -> registeredText
                                        else -> trf("In a quiet spot, read %s short phrases one at a time. Each recording stops by itself when you pause.", phraseCount)
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                if (vlEnrollActive && vlStep >= 0) {
                                    Text(
                                        "\"${activePhrases[vlStep]}\"",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                if (vlEnrollRecording) {
                                    LinearProgressIndicator(
                                        progress = { vlEnrollLevel.coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(3.dp)),
                                    )
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            trf("Listening… %ss", "%.1f".format(vlEnrollSec)),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                        PillButton(tr("Done")) { finishVoiceEnroll() }
                                    }
                                } else if (vlEnrolling) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                        Text(
                                            if (vlStep >= 0) tr("Checking…") else tr("Saving voice signature…"),
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                } else if (vlEnrollActive) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (vlStep >= 0) {
                                            PillButton(trf("Record phrase %s", vlStep + 1)) { recordVoiceClip() }
                                        } else {
                                            PillButton(tr("Start over")) { startVoiceEnroll() }
                                        }
                                        PillOutline(tr("Cancel")) { cancelVoiceEnroll() }
                                    }
                                } else {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        PillButton(if (vlSelectedReady) tr("Re-record") else tr("Record my voice")) {
                                            startVoiceEnroll()
                                        }
                                        if (vlSelectedReady) {
                                            PillOutline(tr("Clear voice")) {
                                                val targetSlot = vlSelectedSlot
                                                stopLiveVoiceTest()
                                                if (targetSlot == VoiceLockManager.ProfileSlot.EXTERNAL) {
                                                    vlExternalReady = false
                                                } else {
                                                    vlBuiltinReady = false
                                                }
                                                val anyRemaining = if (targetSlot == VoiceLockManager.ProfileSlot.EXTERNAL) vlBuiltinReady else vlExternalReady
                                                val disableIsolation = !anyRemaining && voiceIsolation
                                                if (disableIsolation) voiceIsolation = false
                                                launch {
                                                    withContext(Dispatchers.IO) { VoiceLockManager.clearProfile(context, targetSlot) }
                                                    if (disableIsolation) persist()
                                                }
                                            }
                                        }
                                    }
                                }
                                vlErrorMsg?.let { msg ->
                                    Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                    if (vlModelsReady && vlProfileReady) {
                        Divider()
                        ToggleRow(
                            tr("Speaker gate"),
                            tr("Always-on lightweight guard (~7% 1 core): ignores TV or other people between sentences and keeps auto-stop working"),
                            speakerGate,
                        ) { speakerGate = it; persist() }
                        Divider()
                        ToggleRow(
                            tr("Isolate my voice"),
                            if (NpuSupport.available) {
                                tr("Deep neural extraction on NPU when others talk over you at the same time (recommended only in noisy places). You can also toggle it from the bubble menu.")
                            } else {
                                tr("Deep neural extraction when others talk over you at the same time (uses more CPU). You can also toggle it from the bubble menu.")
                            },
                            voiceIsolation,
                        ) { on ->
                            voiceIsolation = on
                            if (on) {
                                if (quietMode) quietMode = false
                                VoiceLockManager.resetNpuGuard(context)
                            }
                            persist()
                        }
                    }
                }
            }
            if (shown == SettingsPage.VOICE_LOCK && vlModelsReady && vlSelectedReady) Section(tr("Voice test & tuning")) {
                fun startLiveVoiceTest() {
                    if (!micGranted) {
                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        return
                    }
                    if (vlEnrollRecording || vlEnrolling || vlAppendRecording || vlAppending) return
                    val slot = vlSelectedSlot
                    if (slot == VoiceLockManager.ProfileSlot.EXTERNAL && !btConnectGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        btConnectLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                        return
                    }
                    vlLiveError = null
                    vlLiveHasReading = false
                    vlLiveSim = 0f
                    vlLiveRmsDb = -60f
                    vlLiveClipped = false
                    vlLiveSpeech = false
                    vlLiveRoutedDevice = ""
                    vlLiveActive = true
                    vlLiveStopper = VoiceLockManager.startLiveTest(
                        context = context,
                        slot = slot,
                        preferExternalMic = (slot == VoiceLockManager.ProfileSlot.EXTERNAL),
                        onReading = { reading ->
                            mainHandler.post {
                                vlLiveSim = reading.similarity.coerceIn(0f, 1f)
                                vlLiveRmsDb = reading.rmsDb
                                vlLiveClipped = reading.clipped
                                vlLiveSpeech = reading.speech
                                vlLiveRoutedDevice = reading.routedDevice
                                vlLiveHasReading = true
                            }
                        },
                        onError = { err ->
                            mainHandler.post {
                                vlLiveActive = false
                                vlLiveStopper = null
                                vlLiveError = tr(err.ifBlank { "Couldn't start live voice test." })
                            }
                        },
                    )
                }

                fun startRoomSampleAppend() {
                    if (!micGranted) {
                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        return
                    }
                    if (vlEnrollRecording || vlEnrolling || vlAppendRecording || vlAppending) return
                    stopLiveVoiceTest()
                    val slot = vlSelectedSlot
                    val requireExternal = slot == VoiceLockManager.ProfileSlot.EXTERNAL
                    if (requireExternal) {
                        if (!btConnectGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            btConnectLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                            return
                        }
                        val ext = AudioRecorder.connectedExternalInputName(context)
                        vlExtMicName = ext
                        if (ext == null) {
                            vlAppendStatus = tr("No Bluetooth or external microphone connected. Connect your earphones or headset and try again.")
                            return
                        }
                    }
                    vlAppendStatus = null
                    vlAppendSec = 0f
                    vlAppendRecording = true
                    uiScope.launch {
                        val startErr = withContext(Dispatchers.IO) {
                            runCatching {
                                enrollRecorder.start(
                                    vadAutoStop = false,
                                    rawCaptureOnly = true,
                                    preferExternalMic = requireExternal,
                                    preferBuiltinMic = !requireExternal,
                                )
                            }.exceptionOrNull()
                        }
                        if (!vlAppendRecording) {
                            if (startErr == null) withContext(Dispatchers.IO) { enrollRecorder.cancel() }
                            return@launch
                        }
                        if (startErr != null) {
                            vlAppendRecording = false
                            vlAppendStatus = startErr.message ?: tr("Couldn't start the mic.")
                            return@launch
                        }
                        if (enrollRecorder.lastRoutedDevice.isNotEmpty() &&
                            AudioRecorder.isProfileSlotRoutingMismatch(slot, enrollRecorder.lastRoutedExternal)
                        ) {
                            vlAppendRecording = false
                            withContext(Dispatchers.IO) { enrollRecorder.cancel() }
                            vlAppendStatus = routingMismatchMessage(slot)
                            return@launch
                        }
                        val startedAt = System.currentTimeMillis()
                        while (vlAppendRecording && enrollRecorder.isRecording) {
                            if (enrollRecorder.lastRoutedDevice.isNotEmpty() &&
                                AudioRecorder.isProfileSlotRoutingMismatch(slot, enrollRecorder.lastRoutedExternal)
                            ) {
                                vlAppendRecording = false
                                withContext(Dispatchers.IO) { enrollRecorder.cancel() }
                                vlAppendStatus = routingMismatchMessage(slot)
                                return@launch
                            }
                            val sec = (System.currentTimeMillis() - startedAt) / 1000f
                            vlAppendSec = sec.coerceAtMost(3f)
                            if (sec >= 3f) break
                            delay(55)
                        }
                        if (!vlAppendRecording) return@launch
                        vlAppendRecording = false
                        vlAppending = true
                        val samples = withContext(Dispatchers.IO) { enrollRecorder.stop() }
                        val routedExternal = enrollRecorder.lastRoutedExternal
                        if (AudioRecorder.isProfileSlotRoutingMismatch(slot, routedExternal)) {
                            vlAppendStatus = routingMismatchMessage(slot)
                        } else if (samples == null || samples.isEmpty()) {
                            vlAppendStatus = tr("Didn't catch enough of your voice. Please read the phrase again.")
                        } else {
                            val result = withContext(Dispatchers.IO) {
                                VoiceLockManager.appendProfileSample(context, samples, slot = slot)
                            }
                            result.onSuccess { sim ->
                                vlAppendStatus = trf("Profile updated (similarity %s).", "%.2f".format(sim))
                                Toast.makeText(context, vlAppendStatus, Toast.LENGTH_SHORT).show()
                            }.onFailure { err ->
                                vlAppendStatus = tr(err.message ?: "Failed to save voice profile.")
                            }
                        }
                        vlAppending = false
                    }
                }

                Card {
                    Padded {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Label(tr("Live voice test"))
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    tr("Speak normally to check your CAM++ match score and microphone level in real time."),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (vlLiveActive) {
                                PillOutline(tr("Stop")) { stopLiveVoiceTest() }
                            } else {
                                PillButton(tr("Start")) { startLiveVoiceTest() }
                            }
                        }

                        if (vlLiveActive || vlLiveHasReading) {
                            Spacer(Modifier.height(14.dp))
                            val threshold = SpeakerGate.SIM_THRESHOLD
                            val matched = vlLiveSpeech && vlLiveSim >= threshold
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    trf("Similarity %s", "%.2f".format(vlLiveSim)),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = when {
                                        !vlLiveSpeech -> MaterialTheme.colorScheme.onSurfaceVariant
                                        matched -> statusColors().good
                                        else -> statusColors().danger
                                    },
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (vlLiveClipped) {
                                        Badge(tr("Clipping"), statusColors().danger, statusColors().dangerContainer)
                                    }
                                    val inputLine = trf("Input %s dB", vlLiveRmsDb.toInt())
                                    Text(
                                        inputLine,
                                        style = MonoEyebrow.trackedFor(inputLine),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            val trackColor = MaterialTheme.colorScheme.surfaceVariant
                            val barColor = when {
                                !vlLiveSpeech -> MaterialTheme.colorScheme.outline
                                matched -> statusColors().good
                                else -> statusColors().danger
                            }
                            val markerColor = MaterialTheme.colorScheme.onSurface
                            Canvas(Modifier.fillMaxWidth().height(16.dp)) {
                                val barH = 8.dp.toPx()
                                val barTop = (size.height - barH) / 2f
                                val r = CornerRadius(barH / 2f, barH / 2f)
                                drawRoundRect(
                                    color = trackColor,
                                    topLeft = Offset(0f, barTop),
                                    size = Size(size.width, barH),
                                    cornerRadius = r,
                                )
                                val fillW = size.width * vlLiveSim.coerceIn(0f, 1f)
                                if (fillW > 0f) {
                                    drawRoundRect(
                                        color = barColor,
                                        topLeft = Offset(0f, barTop),
                                        size = Size(fillW, barH),
                                        cornerRadius = r,
                                    )
                                }
                                val thresholdX = size.width * threshold.coerceIn(0f, 1f)
                                drawLine(
                                    color = markerColor,
                                    start = Offset(thresholdX, 0f),
                                    end = Offset(thresholdX, size.height),
                                    strokeWidth = 2.dp.toPx(),
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    when {
                                        !vlLiveSpeech -> tr("Silence")
                                        matched -> tr("Matched your voice")
                                        else -> tr("Below threshold")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val thresholdLine = trf("Threshold %s", "%.2f".format(threshold))
                                Text(
                                    thresholdLine,
                                    style = MonoEyebrow.trackedFor(thresholdLine),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (vlLiveRoutedDevice.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                val micLine = trf("Mic: %s", vlLiveRoutedDevice)
                                Text(
                                    micLine,
                                    style = MonoEyebrow.trackedFor(micLine),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        vlLiveError?.let { err ->
                            Spacer(Modifier.height(8.dp))
                            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    Divider()
                    Padded {
                        Label(tr("Reinforce with current room sample"))
                        Spacer(Modifier.height(4.dp))
                        Text(
                            tr("Record 3 seconds of your voice here to adapt your profile to this environment."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        when {
                            vlAppendRecording -> {
                                LinearProgressIndicator(
                                    progress = { (vlAppendSec / 3f).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(3.dp)),
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    trf("Recording sample… %ss / 3.0s", "%.1f".format(vlAppendSec)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            vlAppending -> {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Text(tr("Updating voice profile…"), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            else -> {
                                PillOutline(tr("Add room sample")) { startRoomSampleAppend() }
                            }
                        }
                        vlAppendStatus?.let { status ->
                            Spacer(Modifier.height(8.dp))
                            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            // ---------------- BUBBLE ----------------
            if (shown == SettingsPage.BUBBLE) Section {
                Card {
                    ToggleRow(tr("Show bubble"), tr("The floating tap-to-talk button"), bubbleOn) { want ->
                        if (want) enableBubble() else { SetupUtils.stopBubble(context); bubbleOn = false }
                    }
                    Divider()
                    // Field gating is driven by the accessibility service (BubbleService.gateActive
                    // needs it to know what's focused). With the grant revoked the toggle keeps
                    // reading "on" while the bubble is in fact always visible, which looks like the
                    // setting broke. Say so instead.
                    ToggleRow(
                        tr("Only on text fields"),
                        if (bubbleOnlyOnFields && !a11yEnabled) tr("Needs auto-insert. The bubble stays visible until you turn it back on.")
                        else if (bubbleOnlyOnFields) tr("Appear only when you can type")
                        else tr("Always shown. With the keyboard down, the text goes into the field on screen."),
                        bubbleOnlyOnFields,
                    ) { bubbleOnlyOnFields = it; persist() }
                }
            }

            // ---------------- SEND TO PC ----------------
            if (shown == SettingsPage.PC) Section {
                Card {
                    Padded {
                        Text(tr("Copies each dictation to the clipboard of your computer, directly over Tailscale. The computer runs soksak-daemon; `soksak-daemon pair` there shows the address and code. Nothing is sent while this is set to this phone only."),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            PillOutline(tr("Paste pairing link")) {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                val parsed = PcLink.parsePairUri(clip)
                                if (parsed == null) {
                                    pcTestStatus = tr("No soksak://pair link found on clipboard.")
                                } else {
                                    val updated = PcLink.applyPairInfo(snapshot(), parsed)
                                    pcHost = updated.pcHost
                                    pcCode = updated.pcCode
                                    pcType = updated.pcType
                                    pcEnter = updated.pcEnter
                                    pcProfiles = updated.pcProfiles
                                    pcActiveProfile = updated.pcActiveProfile
                                    pcTestStatus = trf("Filled from pairing link (%s).", parsed.name.ifBlank { parsed.host })
                                    persist()
                                }
                            }
                            if (pcHost.isNotBlank() && PcLink.normalizeCode(pcCode).isNotEmpty()) {
                                PillOutline(tr("Save profile")) {
                                    val active = activePcProfile
                                    profileNameDraft = if (active != null && active.host.equals(pcHost.trim(), ignoreCase = true)) {
                                        active.name
                                    } else {
                                        pcHost.trim()
                                    }
                                    showSaveProfileDialog = true
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Label(tr("PC address"))
                        Spacer(Modifier.height(6.dp))
                        KeyField(pcHost, "100.x.y.z:${PcLink.DEFAULT_PORT}") {
                            pcHost = it
                            pcTestStatus = ""
                            val active = activePcProfile
                            if (active != null && !active.host.equals(it.trim(), ignoreCase = true)) {
                                pcActiveProfile = ""
                            }
                            persistDebounced()
                        }
                        Spacer(Modifier.height(12.dp))
                        Label(tr("Pairing code"))
                        Spacer(Modifier.height(6.dp))
                        KeyField(pcCode, "ABCDE-FGHJK", secret = true) {
                            pcCode = it
                            pcTestStatus = ""
                            persistDebounced(syncPcProfile = true)
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(pcTestStatus.ifBlank { tr("Check that the computer answers.") },
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f))
                            PillOutline(tr("Test")) {
                                if (pcHost.isBlank() || PcLink.normalizeCode(pcCode).isEmpty()) {
                                    pcTestStatus = tr("Enter the PC address and pairing code first.")
                                } else {
                                    pcTestStatus = tr("Connecting…")
                                    uiScope.launch {
                                        val sent = PcLink.send(pcHost, pcCode, "", pcType, pcEnter)
                                        pcTestStatus = tr(sent.error
                                            ?: when {
                                                sent.clipboardOnly -> "Connected. This computer only allows its clipboard; typing needs allow_type = true in its soksak-daemon config."
                                                sent.typedOnly -> "Connected. Typing works, but this computer did not allow Auto Enter (set allow_enter = true in its soksak-daemon config)."
                                                else -> "Connected."
                                            })
                                    }
                                }
                            }
                        }
                    }
                    Divider()
                    // Tap cycles phone only → phone and PC → PC only. Also on the bubble's menu.
                    val pcMode = PcLink.mode(snapshot())
                    NavRow(
                        tr("Send dictations to"),
                        trf("%s · tap to change", tr(PcLink.label(pcMode))) +
                            if (pcMode == PcLink.PC_ONLY) "\n" + tr("The bubble stays visible everywhere, and the text is typed on this phone only if the computer can't be reached.") else "",
                    ) {
                        if (pcHost.isBlank() || PcLink.normalizeCode(pcCode).isEmpty()) {
                            pcTestStatus = tr("Enter the PC address and pairing code first.")
                        } else {
                            pcSend = PcLink.next(pcMode); persist()
                        }
                    }
                    Divider()
                    // Also on the bubble's menu. The PC has the last word: see PcLink.
                    NavRow(
                        tr("On the PC"),
                        trf("%s · tap to change", tr(PcLink.actionLabel(pcType))) + "\n" +
                            tr(if (pcType) "Typed into the window that has focus there, and copied too. The computer must allow it: allow_type = true in its soksak-daemon config."
                               else "Copied to its clipboard; paste it where you want it."),
                    ) {
                        pcType = !pcType
                        pcTestStatus = ""
                        pcProfiles = PcLink.syncActiveProfileFields(snapshot()).pcProfiles
                        persist()
                    }
                    if (pcType) {
                        Divider()
                        ToggleRow(
                            tr("PC Auto Enter"),
                            tr("Presses Enter on the PC after typing. Only works when allow_enter = true is set in soksak-daemon config."),
                            pcEnter,
                        ) {
                            pcEnter = it
                            pcTestStatus = ""
                            pcProfiles = PcLink.syncActiveProfileFields(snapshot()).pcProfiles
                            persist()
                        }
                    }
                }
            }
            val savedPcProfiles = if (shown == SettingsPage.PC) parsedPcProfiles else emptyList()
            if (shown == SettingsPage.PC && savedPcProfiles.isNotEmpty()) Section(tr("Saved PCs")) {
                Card {
                    savedPcProfiles.forEachIndexed { idx, profile ->
                        if (idx > 0) Divider()
                        val selected = profile.id == pcActiveProfile
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    val switched = PcLink.selectProfile(snapshot(), profile.id)
                                    pcActiveProfile = switched.pcActiveProfile
                                    pcHost = switched.pcHost
                                    pcCode = switched.pcCode
                                    pcType = switched.pcType
                                    pcEnter = switched.pcEnter
                                    pcTestStatus = ""
                                    persist()
                                }
                                .padding(16.dp, 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        profile.name.ifBlank { profile.host },
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    )
                                    if (selected) Badge(tr("Active"), statusColors().good, statusColors().goodContainer)
                                }
                                Text(
                                    profile.host,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = {
                                    val updated = PcLink.deleteProfile(snapshot(), profile.id)
                                    pcProfiles = updated.pcProfiles
                                    pcActiveProfile = updated.pcActiveProfile
                                    pcHost = updated.pcHost
                                    pcCode = updated.pcCode
                                    pcType = updated.pcType
                                    pcEnter = updated.pcEnter
                                    pcTestStatus = ""
                                    persist()
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = trf("Delete %s", profile.name.ifBlank { profile.host }),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        }
                    }
                }
            }

            // ---------------- PRIVACY ----------------
            if (shown == SettingsPage.PRIVACY) Section {
                Card {
                    ToggleRow(tr("Keep history"), tr("Stored on this device · powers personalization"), keepHistory) {
                        keepHistory = it
                        DictationHistory.setKeepHistory(context, it)
                        // "Nothing is saved to disk" has to include the audio, so turning
                        // history off takes the retained recordings with it.
                        if (!it) launch { withContext(Dispatchers.IO) { PendingAudio.purgeAll(context) } }
                    }
                    if (keepHistory) {
                        Divider()
                        Padded {
                            Label(tr("Keep audio"))
                            Text(
                                tr("Recordings stay on this device so a dictation that fails can be run again. Never uploaded."),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(11.dp))
                            Segment(
                                options = listOf("7" to tr("7 days"), "30" to tr("30 days"), "90" to tr("90 days"), "0" to tr("Forever")),
                                selected = audioKeepDays.toString(),
                                onSelect = { d ->
                                    audioKeepDays = d.toInt()
                                    val days = audioKeepDays
                                    launch { withContext(Dispatchers.IO) { PendingAudio.setKeepDays(context, days) } }
                                },
                            )
                        }
                    }
                    Divider()
                    NavRow(tr("Clear all data"), danger = true, icon = Icons.Default.Delete) {
                        pendingClearAll = true
                    }
                }
            }

            // ---------------- RELIABILITY ----------------
            if (shown == SettingsPage.TROUBLE) Section(tr("Reliability")) {
                Card {
                    // Why the last dictation went to the clipboard instead of the field, so a
                    // screenshot of Settings is enough to diagnose it.
                    OpenWisprAccessibilityService.lastFallback(context)?.let { last ->
                        NavRow(tr("Last clipboard fallback"), last) {}
                        Divider()
                    }
                    if (NpuSupport.available) {
                        ToggleRow(
                            tr("NPU diagnostics"),
                            tr("Adds step-by-step NPU timings to the debug log. Can slow the NPU, so leave it off normally"),
                            npuDiagnostics,
                        ) { npuDiagnostics = it; persist() }
                        Divider()
                    }
                    NavRow(tr("Copy debug log"), tr("This app's recent log, for reporting a problem")) {
                        uiScope.launch {
                            val log = withContext(Dispatchers.IO) { DebugLog.recent() }
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                                .setPrimaryClip(android.content.ClipData.newPlainText("soksak log", log))
                            android.widget.Toast.makeText(context, trf("Copied %s lines", log.lines().size.toString()), android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                    Divider()
                    NavRow(tr("Auto-start helper"), tr("For Samsung, Xiaomi, OnePlus, Oppo")) {
                        val intent = SetupUtils.oemAutoStartIntents().firstOrNull { it.resolveActivity(context.packageManager) != null }
                            ?: SetupUtils.appInfoIntent(context)
                        runCatching { context.startActivity(intent) }
                    }
                }
            }

            // ---------------- GENERAL ----------------
            // ---------------- FEEDBACK ----------------
            // Prefills version/device details and hands off to the browser; nothing is sent by us.
            if (shown == SettingsPage.TROUBLE) Section(tr("Feedback")) {
                Card {
                    NavRow(tr("Report a problem"), tr("Open an issue on GitHub")) {
                        launchOrNotify(context, Feedback.issueIntent(context), tr("Couldn't open a browser."))
                    }
                }
            }

            if (shown == SettingsPage.UPDATES) Section {
                Card {
                    Padded {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val installResult by AppUpdater.lastResult.collectAsState()
                            // Newest first: an available build, then the last action's result,
                            // then the check result, then just what's installed.
                            val statusText = latestBuild?.takeIf { updateProgress == null && installResult == null }
                                ?.let { trf("Build %s is available (installed: %s).", it.run, prettyInstalledVersion) }
                                ?: installResult
                                ?: updateStatus.ifBlank { trf("Installed: %s", prettyInstalledVersion) }
                            Text(statusText,
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f))
                            val avail = latestBuild
                            when {
                                updateProgress != null -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp)
                                avail != null -> PillButton(if (avail.canApplyCodePatch) tr("Patch") else tr("Update")) { installUpdate(avail) }
                                else -> PillOutline(tr("Check")) { checkUpdate() }
                            }
                        }
                        latestBuild?.let { avail ->
                            val modeHint = if (avail.canApplyCodePatch) {
                                val sz = AppUpdater.formatSize(avail.patch?.gzSize ?: avail.compatiblePatch?.gzSize ?: 0L)
                                if (sz.isNotEmpty()) trf("Quick code patch (%s · restarts app)", sz) else tr("Quick code patch (restarts app)")
                            } else {
                                val sz = AppUpdater.formatSize(avail.size)
                                if (sz.isNotEmpty()) trf("Full app update (%s · Android installer)", sz) else tr("Full app update (Android installer)")
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(modeHint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        updateProgress?.let { p ->
                            Spacer(Modifier.height(10.dp))
                            LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    val activePatch = com.voicerewriter.patch.CodePatchRuntime.activeRun
                    val rolledBack = com.voicerewriter.patch.CodePatchRuntime.rolledBackRun
                    if (activePatch > 0) {
                        Divider()
                        val baseRun = com.voicerewriter.patch.CodePatchRuntime.apkRun
                        val sub = if (baseRun > 0) trf("Base APK: build %s · Tap to revert to base APK", baseRun)
                        else tr("Tap to revert to base APK")
                        NavRow(trf("Code patch active (build %s)", activePatch), sub) {
                            launch {
                                withContext(Dispatchers.IO) { com.voicerewriter.patch.CodePatchRuntime.clearPatch(context) }
                                com.voicerewriter.patch.CodePatchRuntime.restartApp(context)
                            }
                        }
                    } else if (rolledBack > 0) {
                        Divider()
                        Padded {
                            Text(
                                trf("Code patch build %s rolled back after a startup crash.", rolledBack),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }

            if (shown == SettingsPage.GENERAL) Section {
                Card {
                    NavRow(tr("Replay onboarding"), tr("Walk through setup again")) { context.startActivity(OnboardingActivity.intent(context)) }
                    Divider()
                    // Settings language: phone → 한국어 → English → phone …
                    val phoneKo = java.util.Locale.getDefault().language == "ko"
                    val langLabel = when (uiLanguage) {
                        "ko" -> "한국어"
                        "en" -> "English"
                        else -> trf("Follow phone (%s)", if (phoneKo) "한국어" else "English")
                    }
                    NavRow(tr("Language"), langLabel + " · " + tr("Tap to change")) {
                        uiLanguage = when (uiLanguage) { "auto" -> "ko"; "ko" -> "en"; else -> "auto" }
                        I18n.mode = uiLanguage
                        // Saved before redrawing: the recreated screen reads the setting back and
                        // would otherwise switch to the old language again.
                        launch {
                            repo.save(snapshot())
                            (context as? android.app.Activity)?.recreate()
                        }
                    }
                    Divider()
                    NavRow(tr("Back up dictionary & settings"), tr("Save a file to move them to another install (no tokens or keys)")) {
                        backupLauncher.launch("soksak-backup-" + java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date()) + ".json")
                    }
                    Divider()
                    NavRow(tr("Restore from backup"), tr("Replaces the dictionary and settings with the file's")) {
                        restoreLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                    }
                    Divider()
                    NavRow(tr("Open source licenses"), tr("Libraries, fonts and models this app uses")) {
                        context.startActivity(Intent(context, LicensesActivity::class.java))
                    }
                    Divider()
                    // Label never wraps ("Versio/n"); the value takes what's left and ellipsizes.
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("Version"), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1, softWrap = false)
                        Spacer(Modifier.width(16.dp))
                        Text(
                            prettyInstalledVersion, style = MonoEyebrow.trackedFor(prettyInstalledVersion), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            textAlign = TextAlign.End, modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }
    StatusBarScrim(paneScroll)
    } // Box
    } // AnimatedContent
}


/* --------------------------- dictation language --------------------------- */

/** The dictation language row. */
@Composable
private fun LanguageRow(current: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(tr("Dictation language"), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(
                tr("The language you speak while dictating"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            DictationLanguage.displayLabel(current),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Picker over whisper.cpp's own language table. Long (100 entries), so it scrolls in a
 * LazyColumn rather than pretending to be a short menu. English sits first because it is the
 * default; the rest are alphabetical.
 */
@Composable
private fun LanguageDialog(current: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Dictation language")) },
        text = {
            Column {
                Text(
                    tr("Speech is transcribed in this language, never translated."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                LazyColumn(Modifier.fillMaxWidth().height(320.dp)) {
                    items(DictationLanguage.listed()) { lang ->
                        val selected = lang.code == current
                        Row(
                            Modifier.fillMaxWidth().clickable { onPick(lang.code) }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                DictationLanguage.displayLabel(lang.code),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            if (selected) Badge(tr("Selected"), statusColors().good, statusColors().goodContainer)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Done")) } },
    )
}

/* ------------------------ deleting a downloaded model (issue #53) ------------------------ */

private data class DeletableModel(
    val id: String,
    val label: String,
    val size: String,
)

/**
 * Confirmation before removing a downloaded model. Worth a dialog rather than an instant
 * delete: the file is hundreds of megabytes and getting it back means a download, which on a
 * metered connection is a real cost. The copy says exactly that instead of "are you sure?".
 */
@Composable
private fun DeleteModelDialog(target: DeletableModel, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(trf("Delete %s?", target.label)) },
        text = {
            Text(
                trf(
                    "This frees %s on this device. The model stays available — you can download it again from this screen whenever you want it, which needs a connection.",
                    target.size.removePrefix("~"),
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(tr("Delete"), color = statusColors().danger) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Keep")) } },
    )
}

/* ------------------------ model option tables ------------------------ */

private data class SttModelOption(val id: String, val name: String, val meta: String, val recommended: Boolean)

/**
 * Every on-device Whisper model, with the "recommended" badge on whichever one [DeviceFit]
 * picked for this phone. The list itself never shrinks — a budget device can still choose the
 * large model deliberately, it just isn't told to.
 */
private fun sttModelOptions(recommendedId: String): List<SttModelOption> =
    WhisperModelManager.available().map { SttModelOption(it.id, it.label, localizedModelNote(it.sizeLabel), it.id == recommendedId) }

/* ------------------------ reusable pieces ------------------------ */

/** The pages behind the Settings index. [title] is the English key for [tr]. */
internal enum class SettingsPage(val title: String) {
    MODELS("Models & language"),
    DICTATION("Recording & inserting"),
    VOICE_LOCK("Voice lock"),
    BUBBLE("Bubble"),
    PC("Send to PC"),
    PRIVACY("Privacy"),
    UPDATES("Updates"),
    TROUBLE("Troubleshooting"),
    GENERAL("General"),
}

/**
 * The dusk header scrolls with the page, and it is what sits under the status bar. Once it has
 * gone the rows ran straight under the clock and battery icons and both were unreadable. This
 * lays the page colour over the status bar as the header leaves: nothing at the top of the page,
 * solid by the time the first row gets there. Alpha is read in the draw phase, so scrolling
 * does not recompose.
 */
@Composable
private fun StatusBarScrim(scroll: androidx.compose.foundation.ScrollState) {
    val bg = MaterialTheme.colorScheme.background
    val density = androidx.compose.ui.platform.LocalDensity.current
    val startPx = with(density) { 22.dp.toPx() }
    val spanPx = with(density) { 56.dp.toPx() }
    Box(
        Modifier.fillMaxWidth()
            .windowInsetsTopHeight(WindowInsets.statusBars)
            .graphicsLayer { alpha = ((scroll.value - startPx) / spanPx).coerceIn(0f, 1f) }
            .background(bg),
    )
}

/** The index shows the mark and "Settings"; a page shows a back arrow and its own name. */
@Composable
internal fun HeroHeader(pageTitle: String? = null, onBack: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().background(DuskBrush).statusBarsPadding().padding(24.dp, 22.dp, 24.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            // The whole title is the back target: the arrow alone is a small thing to hit.
            if (onBack != null) Modifier.fillMaxWidth().clickable { onBack() } else Modifier,
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (onBack != null) Icon(Icons.Filled.ChevronLeft, tr("Back"), tint = MarkLight, modifier = Modifier.size(40.dp))
            else Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_mark), null, tint = MarkLight, modifier = Modifier.size(40.dp))
            // Page names are longer than "Settings": at the wordmark's 26sp "Recording & inserting"
            // does not fit a 360dp screen.
            Text(pageTitle ?: tr("Settings"), color = MarkLight, style = if (pageTitle != null) Wordmark.copy(fontSize = 21.sp) else Wordmark, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

/** [title] is null on a page that holds one section: the header already names it. */
@Composable
private fun Section(title: String? = null, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        if (title != null) Text(title.uppercase(), style = MonoEyebrow.trackedFor(title), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
        content()
    }
}

/** One line of the index: icon, name, and what is set there now. */
@Composable
private fun IndexRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, onClick: () -> Unit, highlight: Boolean = false) {
    Row(Modifier.fillMaxWidth().clickable { onClick() }.padding(16.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(
                subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(Icons.Filled.ChevronRight, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun Card(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp)),
        content = content,
    )
}

@Composable
private fun Padded(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp), content = content)
}

@Composable
private fun Divider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outline))
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun SetupStatusCard(complete: Boolean, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(if (complete) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.primaryContainer)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            // The green tick is for "all set" only: it used to sit beside "Finish setup" too.
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(if (complete) statusColors().goodContainer else MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center,
            ) {
                if (complete) Icon(Icons.Default.Check, null, tint = statusColors().good, modifier = Modifier.size(20.dp))
                else Icon(Icons.Outlined.Tune, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(if (complete) tr("You're all set") else tr("Finish setup"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                Text(if (complete) tr("Microphone · Bubble · Auto-insert all active") else tr("A couple of quick permissions"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        content()
    }
}

@Composable
private fun StatusRow(title: String, subtitle: String, on: Boolean, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

@Composable
private fun Segment(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEach { (id, label) ->
            val sel = id == selected
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                    .background(if (sel) MaterialTheme.colorScheme.surface else Color.Transparent)
                    .clickable { onSelect(id) }.padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (sel) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * One model in a download list. [onDelete] is only rendered when the model is downloaded and
 * not the active one (issue #53: a second model you no longer want had no way off the device —
 * only "Use"). Deleting the active model is deliberately not offered: switch first, then delete.
 */
@Composable
private fun ModelRow(
    name: String, meta: String, recommended: Boolean, state: String, progress: Float,
    onGet: () -> Unit, onUse: () -> Unit, onDelete: (() -> Unit)? = null, getLabel: String = tr("Get"),
) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(1.dp, cs.outline, RoundedCornerShape(12.dp)).padding(13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                // Name and badge on separate lines: side by side, a long name ("Small ACFT
                // (FUTO)") squeezed the badge to one character wide and it wrapped vertically.
                Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                if (recommended) {
                    Spacer(Modifier.height(4.dp))
                    Badge(tr("Recommended"), statusColors().good, statusColors().goodContainer)
                    Spacer(Modifier.height(4.dp))
                }
                Text(meta, style = MonoEyebrow.trackedFor(meta), fontSize = 11.sp, color = cs.onSurfaceVariant)
            }
            when (state) {
                "active" -> Badge(tr("Active"), statusColors().good, statusColors().goodContainer)
                "downloaded" -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onDelete != null) {
                        IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = trf("Delete %s", name),
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                    PillOutline(tr("Use"), onUse)
                }
                "downloading" -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp, color = cs.primary)
                else -> PillButton(getLabel, onGet)
            }
        }
        if (state == "downloading") {
            Spacer(Modifier.height(11.dp))
            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(cs.outline)) {
                Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(cs.primary))
            }
        }
    }
}

@Composable
private fun Badge(text: String, fg: Color, bg: Color) {
    Box(Modifier.clip(RoundedCornerShape(20.dp)).background(bg).padding(horizontal = 10.dp, vertical = 5.dp)) {
        Text(text.uppercase(), style = MonoEyebrow.trackedFor(text), fontSize = 10.sp, color = fg, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun NavRow(title: String, subtitle: String? = null, danger: Boolean = false, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    val color = if (danger) statusColors().danger else MaterialTheme.colorScheme.onSurface
    Row(Modifier.fillMaxWidth().clickable { onClick() }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = color)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(icon ?: Icons.Filled.ChevronRight, null, tint = if (danger) color else MaterialTheme.colorScheme.outline, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun KeyField(
    value: String,
    placeholder: String,
    secret: Boolean = false,
    singleLine: Boolean = true,
    onChange: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(cs.surface).border(1.5.dp, cs.outline, RoundedCornerShape(11.dp)).padding(13.dp)) {
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = singleLine,
            visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation()
                else androidx.compose.ui.text.input.VisualTransformation.None,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface),
            cursorBrush = SolidColor(cs.primary),
            decorationBox = { inner ->
                if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
                inner()
            },
        )
    }
}

@Composable
private fun PillButton(label: String, onClick: () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(9.dp)).background(MaterialTheme.colorScheme.primary).clickable { onClick() }.padding(horizontal = 14.dp, vertical = 7.dp)) {
        Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onPrimary)
    }
}

@Composable
private fun PillOutline(label: String, onClick: () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(9.dp)).border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(9.dp)).clickable { onClick() }.padding(horizontal = 14.dp, vertical = 7.dp)) {
        Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
}

/**
 * The installed version, for the Settings footer. This used to be the string literal "1.0", which
 * had been wrong since 1.0.1 and told anyone reporting a bug the wrong version to report against.
 *
 * Read from PackageManager rather than BuildConfig so it reflects the APK actually on the device,
 * and because BuildConfig generation is off by default in AGP 8 and would need a new build flag
 * for one string.
 */
/**
 * Start [intent], or say why it didn't work. A phone with no mail client (or no browser) is
 * unusual but real, and an unhandled ActivityNotFoundException would crash the whole Settings
 * screen for a tap on a feedback row.
 */
private fun launchOrNotify(context: Context, intent: Intent, fallback: String) {
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
        Toast.makeText(context, fallback, Toast.LENGTH_LONG).show()
    }
}

private val VERSION_BUILD_RE = Regex("""^(.+?)(?:-dev\.|\+)(\d+)$""")

/** "1.0.0+208" 또는 구 "1.6.0-dev.15" -> "1.0.0 · build 208"; 그 외 원문 유지. */
internal fun prettyVersion(raw: String): String =
    VERSION_BUILD_RE.find(raw)?.let { "${it.groupValues[1]} · build ${it.groupValues[2]}" } ?: raw

private fun appVersion(context: Context): String = try {
    val raw = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
    com.voicerewriter.patch.CodePatchRuntime.effectiveVersionName(raw)
} catch (_: Exception) {
    // Can only really happen if the package is being replaced out from under us.
    "unknown"
}

/** 설정 목록의 '녹음 · 입력' 행 실시간 상태 요약을 만든다. */
internal fun dictationIndexSummary(
    quietMode: Boolean,
    autoEnterSeconds: Double,
    vadAutoStop: Boolean,
    autoStopSeconds: Double,
): String {
    val parts = buildList {
        if (quietMode) add(tr("Quiet mode"))
        if (autoEnterSeconds > 0.0) {
            add(trf("Auto Enter %ss", "%.1f".format(java.util.Locale.US, autoEnterSeconds).removeSuffix(".0")))
        }
        if (vadAutoStop) {
            add(trf("Auto-stop %ss", "%.1f".format(java.util.Locale.US, autoStopSeconds).removeSuffix(".0")))
        } else {
            add(tr("Auto-stop off"))
        }
    }
    return parts.joinToString(" · ")
}

/** 설정 목록의 '내 목소리 학습 · 차단' 행 실시간 상태 요약을 만든다. */
internal fun voiceLockIndexSummary(
    profileReady: Boolean,
    speakerGate: Boolean,
    voiceIsolation: Boolean,
): String {
    if (!profileReady) return tr("Not enrolled yet")
    val active = when {
        voiceIsolation -> tr("Isolate my voice")
        speakerGate -> tr("Speaker gate")
        else -> tr("Off")
    }
    return "${tr("Registered")} · $active"
}

/** 설정 목록의 '개인정보' 행 실시간 상태 요약을 만든다. */
internal fun privacyIndexSummary(keepHistory: Boolean, audioKeepDays: Int): String {
    if (!keepHistory) return tr("History off")
    val keepLabel = when (audioKeepDays) {
        7 -> tr("7 days")
        30 -> tr("30 days")
        90 -> tr("90 days")
        else -> tr("Forever")
    }
    return trf("Keep history · %s", keepLabel)
}
