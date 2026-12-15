package com.voicerewriter

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import com.voicerewriter.textproc.VocabCorrector
import com.voicerewriter.ui.BrandLavender
import com.voicerewriter.ui.BrandViolet
import com.voicerewriter.ui.BrandDusk
import com.voicerewriter.ui.MarkLight
import com.voicerewriter.ui.SoksakTheme
import com.voicerewriter.ui.DuskBrush
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch

class RewriteActivity : ComponentActivity() {

    companion object {
        /** How long a dictation waits on an in-flight model download before giving up. */
        private const val MODEL_WAIT_TIMEOUT_MS = 25_000L

        const val EXTRA_AUTO_RECORD = "com.voicerewriter.AUTO_RECORD"

        /** Re-transcribe a saved recording instead of opening the mic (see [PendingAudio]). */
        const val EXTRA_RETRY_ID = "com.voicerewriter.RETRY_ID"

        /** Optional model override when retrying a saved recording from Home. */
        const val EXTRA_RETRY_MODEL = "com.voicerewriter.RETRY_MODEL"

        /** Launch straight into a retry of the saved recording [id], optionally on [modelId]. */
        fun retryIntent(context: Context, id: String, modelId: String? = null): Intent =
            Intent(context, RewriteActivity::class.java)
                .putExtra(EXTRA_RETRY_ID, id)
                .apply { if (!modelId.isNullOrBlank()) putExtra(EXTRA_RETRY_MODEL, modelId) }

        private val WHITESPACE_RE = Regex("\\s+")
        /** Activity 종료 직후에도 완료되어야 하는 디스크 기록(정산·이력·학습·폐기)용 공용 IO 스코프. */
        private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /**
         * How long the corrected text is shown before it auto-inserts — scaled to the
         * text length so there's always time to read it. Min 2s, up to 6s.
         */
        private fun editWindowMs(text: String): Long {
            val words = text.trim().split(WHITESPACE_RE).count { it.isNotEmpty() }
            return (2000L + words * 110L).coerceIn(2000L, 6000L)
        }
    }

    private lateinit var repo: SettingsRepository
    private lateinit var audioRecorder: AudioRecorder
    private var autoRecord: Boolean = false        // start recording on open (dictation)
    private var retryId: String? = null            // re-transcribe this saved recording instead
    private var retryModelId: String? = null       // optional model override for retry

    /**
     * The durable recording this sheet is working on, if any. Compose state so the error
     * screen can offer a retry the moment one exists; an activity field (not `remember`) so
     * [onDestroy] can hand it back for retry rather than stranding it as "in flight".
     */
    private var pendingId by mutableStateOf<String?>(null)

    /**
     * True when this dictation runs with no sheet at all — the bubble carries listening and
     * in-progress, and the text goes straight into the field. Resolved in [onCreate] rather
     * than from the async settings load, because the sheet's first frame would otherwise
     * appear before the setting arrived, which is the flash this is meant to remove.
     */
    private var chromeless = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = SettingsRepository(applicationContext)
        audioRecorder = AudioRecorder(applicationContext)

        autoRecord = intent.getBooleanExtra(EXTRA_AUTO_RECORD, false)
        retryId = intent.getStringExtra(EXTRA_RETRY_ID)
        retryModelId = intent.getStringExtra(EXTRA_RETRY_MODEL)

        // A retry from Home keeps its sheet: there is no focused field behind it, so with no
        // sheet the result would land on the clipboard with nothing on screen to say so.
        chromeless = autoRecord && retryId == null &&
            runCatching { kotlinx.coroutines.runBlocking { !repo.get().reviewBeforeInsert } }
                .getOrDefault(false)

        // The theme dims whatever is behind the sheet. With no sheet that's a grey wash over
        // the user's app with nothing on it, so the dictation would look like a glitch.
        if (chromeless) {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            runCatching { window.setDimAmount(0f) }
        }

        setContent {
            SoksakTheme { VoiceSheet() }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        audioRecorder.cancel()
        // Hand any unsettled recording back: with nothing live working on it, it reads as
        // unfinished and Home offers a retry. Nothing is written — absence of a result is
        // already the truth on disk.
        pendingId?.let { PendingAudio.release(it) }
    }

    /** Voice path: hand the result to the accessibility service (auto-insert) and close. */
    private fun acceptVoice(result: String, s: Settings?) {
        // No toast on the clipboard fallback: users who skipped Accessibility chose the
        // clipboard deliberately, so being told about it after every single dictation (and
        // nudged to grant the permission again) is nagging, not information.
        // Through PcLink: with "PC only" the phone gets the text only if the PC could not take
        // it, which is after this activity has finished, hence the application context.
        val app = applicationContext
        val effective = s ?: Settings()
        PcLink.deliver(effective, result, enter = effective.pcEnter) {
            if (!OpenWisprAccessibilityService.enqueueInsert(result, s?.autoEnterMs() ?: 0L, s?.fieldOnScreen() == true)) {
                (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("rewrite", result))
                // Unlike the chosen clipboard above: the user did turn Accessibility on.
                if (SetupUtils.accessibilityStuck(app)) BubbleService.instance?.showAccessibilityStuck()
            }
        }
        LastDictation.set(this, result)
        // Delivery is confirmed — inserted, or on the clipboard where the user can reach it —
        // and the transcript is already in history. Only now is the recording settled, which
        // is what makes it eligible for retention pruning.
        pendingId?.let { id ->
            val ctx = applicationContext
            pendingId = null
            ioScope.launch { runCatching { PendingAudio.settle(ctx, id, result) } }
        }
        postFixNotification()
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    /**
     * Host app captured the moment recording starts. Read this (not the live
     * [OpenWisprAccessibilityService.lastHostPackage]) downstream — by the time a
     * dictation finishes, transient system windows may have moved focus, which used
     * to mislabel entries as "System UI".
     */
    private var dictationHostPkg: String? = null

    /** Log a finished dictation to the Home feed (off-thread; no-op when history is disabled). */
    private fun recordHistory(before: String, after: String, durationSec: Int, edited: Boolean) {
        if (after.isBlank()) return
        val pkg = (dictationHostPkg ?: OpenWisprAccessibilityService.lastHostPackage).orEmpty()
        val label = appLabel(pkg)
        val words = after.trim().split(WHITESPACE_RE).count { it.isNotBlank() }
        val entry = DictationEntry(
            id = "${System.currentTimeMillis()}-${after.hashCode() and 0xffff}",
            timestamp = System.currentTimeMillis(),
            appPackage = pkg,
            appLabel = label,
            durationSec = durationSec,
            words = words,
            accepted = !edited,
            onDevice = true,
            before = before,
            after = after,
        )
        val ctx = applicationContext
        ioScope.launch { runCatching { DictationHistory.record(ctx, entry) } }
    }

    private fun appLabel(pkg: String): String {
        if (pkg.isBlank()) return tr("Dictation")
        return runCatching {
            val pm = packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() })
    }

    /** Quiet, replace-in-place notification: tap to fix a mis-heard word. */
    private fun postFixNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        // On Android 13+ this silently no-ops without POST_NOTIFICATIONS — skip cleanly.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        val channelId = "dictation_fix"
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val ch = android.app.NotificationChannel(
                channelId, tr("Dictation corrections"), android.app.NotificationManager.IMPORTANCE_LOW,
            ).apply { description = tr("Tap to fix a mis-heard name after dictation.") }
            nm.createNotificationChannel(ch)
        }
        val pi = android.app.PendingIntent.getActivity(
            this,
            0,
            Intent(this, FixDictationActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notif = androidx.core.app.NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle(tr("Dictated ✓"))
            .setContentText(tr("Got a name wrong? Tap to fix."))
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pi)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(42, notif) }
    }

    private fun setClipboard(text: String) {
        val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("rewrite", text))
    }

    /**
     * Teach the dictionary from an inline edit (wrong→right for the words the user
     * fixed). Fire-and-forget on a worker thread so it survives this activity
     * finishing right after insert.
     */
    private fun learnFromEditAsync(original: String, edited: String) {
        if (original == edited) return
        val ctx = applicationContext
        ioScope.launch {
            runCatching { VocabRepository(ctx).learnFromEdit(original, edited) }
        }
    }

    /** Map a raw exception to plain, actionable copy for the sheet. */
    private fun friendlyError(e: Throwable): String = friendlyTranscriptionError(e)

    // ---------------- voice dictation sheet ----------------

    private enum class Stage { IDLE, WAITING_MODEL, RECORDING, TRANSCRIBING, REVIEW, ERROR }

    @Composable
    private fun VoiceSheet() {
        val scope = rememberCoroutineScope()
        val haptics = LocalHapticFeedback.current

        var settings by remember { mutableStateOf<Settings?>(null) }
        var stage by remember { mutableStateOf(Stage.IDLE) }
        var transcript by remember { mutableStateOf("") }   // raw STT (shown immediately)
        var finalText by remember { mutableStateOf("") }    // corrected text to insert
        var error by remember { mutableStateOf<String?>(null) }
        var notice by remember { mutableStateOf<String?>(null) }  // soft, non-blocking note in REVIEW
        var streamJob by remember { mutableStateOf<Job?>(null) }
        var ampJob by remember { mutableStateOf<Job?>(null) }
        var streaming by remember { mutableStateOf<StreamingWhisper?>(null) }
        var transcribeProgress by remember { mutableStateOf(0f) }
        var pendingStart by remember { mutableStateOf(false) }
        var editing by remember { mutableStateOf(false) }
        var editText by remember { mutableStateOf("") }
        var countdown by remember { mutableStateOf(1f) }
        var recStartMs by remember { mutableStateOf(0L) }
        var durationSec by remember { mutableStateOf(0) }
        val amps = remember { mutableStateListOf<Float>() }
        val editFocus = remember { FocusRequester() }

        val micPermission = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) pendingStart = true
            else { error = tr("Microphone permission denied."); stage = Stage.ERROR }
        }

        fun toReview(text: String) {
            // A blank result (e.g. cleanup or polish ate everything) should not leave an empty sheet.
            if (text.isBlank()) { error = tr("Nothing to insert. Try again."); stage = Stage.ERROR; return }
            finalText = text; editText = text; countdown = 1f; editing = false
            // Dictation goes straight into the field unless the user asked to review first.
            // Inserting *is* the review: the text lands where they're already looking, with more
            // context than a sheet can give, and without spending editWindowMs() on every take.
            //
            // Only the voice path. A retry from Home has no focused field to insert into, so its
            // result would vanish onto the clipboard with nothing shown — it keeps the sheet.
            val s = settings
            if (autoRecord && s != null && !s.reviewBeforeInsert) {
                recordHistory(transcript, text, durationSec, edited = false)
                acceptVoice(text, s)
                return
            }
            stage = Stage.REVIEW
        }

        fun process(s: Settings, spoken: String) {
            // Whisper's own punctuation and casing are the output. No rule-based cleanup or LLM
            // polish in this build: both were English-shaped and degraded Korean dictation.
            transcript = spoken; error = null; notice = null
            toReview(spoken)
        }

        /**
         * Transcribe a take and run it through the cleanup pipeline. Shared by the first
         * attempt and every retry — a retry must not be a second, subtly different code path.
         * [recId] names the durable copy, if one could be written.
         */
        fun runTranscription(s: Settings, samples: ShortArray, recId: String?, stream: StreamingWhisper? = null) {
            error = null; notice = null; finalText = ""; transcribeProgress = 0f
            recId?.let { PendingAudio.claim(it) }
            pendingId = recId
            stage = Stage.TRANSCRIBING
            streamJob = scope.launch {
                val ticker = launch {
                    while (isActive) {
                        val f = TranscribeProgress.fraction(android.os.SystemClock.uptimeMillis()) ?: 0f
                        transcribeProgress = f
                        DictationStatus.progress.value = f
                        delay(50L)
                    }
                }
                try {
                    val host = (dictationHostPkg ?: OpenWisprAccessibilityService.lastHostPackage).orEmpty()
                    val vocab = VocabRepository(applicationContext).get()
                    // 앱 컨텍스트에 맞춘 바이어스 프롬프트를 1회 로드된 단어장으로 생성하고, 전사 후 교정을 적용한다.
                    val bias = if (vocab.isEmpty()) null else VocabCorrector.biasPrompt(vocab, packageName = host.ifBlank { null }).ifBlank { null }
                    val raw = try {
                        val streamed = stream?.finish()
                        if (stream == null || HeadlessDictation.shouldFallbackWholeTake(streamed, samples.size)) {
                            val floats = WavIo.toFloats(samples)
                            TranscribeProgress.begin(
                                OnDeviceStt.resolveModel(this@RewriteActivity, s.sttModel),
                                floats.size / AudioRecorder.SAMPLE_RATE.toFloat(),
                                android.os.SystemClock.uptimeMillis(),
                            )
                            OnDeviceStt.transcribe(this@RewriteActivity, s, floats, bias)
                        } else {
                            streamed.orEmpty()
                        }
                    } finally {
                        ticker.cancel()
                        TranscribeProgress.end()
                    }
                    transcribeProgress = 1f
                    DictationStatus.progress.value = 1f
                    val text = if (vocab.isEmpty()) raw else VocabCorrector.correct(raw, vocab)
                    if (text.isBlank()) { error = tr("Empty transcript. Try again."); stage = Stage.ERROR }
                    else process(s, text)
                } catch (e: Exception) {
                    ticker.cancel()
                    TranscribeProgress.end()
                    // Deliberately does not touch the saved recording. This is exactly the
                    // failure the write-ahead copy exists for; deleting it here is what used
                    // to turn a transient error into permanently lost words.
                    error = friendlyError(e); stage = Stage.ERROR
                }
            }
        }

        /** Re-run the saved audio, optionally on a different engine. */
        fun retryTranscription(s: Settings) {
            val id = pendingId ?: return
            error = null; notice = null; finalText = ""
            stage = Stage.TRANSCRIBING
            streamJob?.cancel()
            streamJob = scope.launch {
                val samples = withContext(Dispatchers.IO) { PendingAudio.samples(this@RewriteActivity, id) }
                if (!isActive) return@launch
                if (samples == null) {
                    BubbleService.instance?.showIdle()
                    error = tr("That recording is no longer on this device.")
                    stage = Stage.ERROR
                    return@launch
                }
                runTranscription(s, samples, id)
            }
        }

        fun stopRecording(s: Settings) {
            if (stage != Stage.RECORDING) return
            durationSec = ((System.currentTimeMillis() - recStartMs) / 1000L).toInt().coerceAtLeast(1)
            BubbleService.recordingStopper = null
            ampJob?.cancel()
            val streamRef = streaming
            streaming = null
            transcribeProgress = 0f
            BubbleService.instance?.showIdle()
            stage = Stage.TRANSCRIBING
            val host = (dictationHostPkg ?: OpenWisprAccessibilityService.lastHostPackage).orEmpty()
            streamJob?.cancel()
            streamJob = scope.launch {
                val samples = withContext(Dispatchers.Default) { audioRecorder.stop() }
                if (!isActive) {
                    streamRef?.cancel()
                    return@launch
                }
                if (audioRecorder.isolationFellBack) streamRef?.cancel()
                val activeStream = streamRef.takeUnless { audioRecorder.isolationFellBack }
                val rejected = audioRecorder.gateRejection
                if (samples == null && rejected != null) {
                    activeStream?.cancel()
                    // The speaker gate matched none of it to the enrolled voice. Keep the speech so
                    // Retry (here or from Home) can transcribe it without the gate.
                    val label = appLabel(host)
                    pendingId = withContext(Dispatchers.IO) {
                        PendingAudio.begin(
                            this@RewriteActivity,
                            rejected.samples,
                            durationSec,
                            host,
                            label,
                            s.sttModel,
                            reason = "gate_rejected",
                            quietMode = s.quietMode,
                            voiceIsolation = s.voiceIsolation,
                        )?.id
                    }
                    BubbleService.instance?.showIdle()
                    error = tr("Didn't sound like your registered voice, so nothing was typed. Retry to transcribe it anyway.")
                    stage = Stage.ERROR
                    return@launch
                }
                if (samples == null) {
                    activeStream?.cancel()
                    BubbleService.instance?.showIdle()
                    error = tr("Didn't catch any audio. Tap and speak a little longer.")
                    stage = Stage.ERROR
                    return@launch
                }
                // Write-ahead: the take is on durable storage before the first transcription
                // attempt, so a failure or process death doesn't take the recording with it.
                val label = appLabel(host)
                val rec = withContext(Dispatchers.IO) {
                    PendingAudio.begin(
                        this@RewriteActivity,
                        samples,
                        durationSec,
                        host,
                        label,
                        s.sttModel,
                        reason = "",
                        quietMode = s.quietMode,
                        voiceIsolation = s.voiceIsolation,
                    )
                }
                runTranscription(s, samples, rec?.id, stream = activeStream)
            }
        }

        fun startRecording(s: Settings) {
            error = null; notice = null; transcript = ""; finalText = ""; amps.clear(); transcribeProgress = 0f
            // "Keep history" off promises nothing is saved to disk. Clear anything a previous
            // session left behind (e.g. a crash mid-dictation) before this one writes its own.
            if (!DictationHistory.keepHistory(this@RewriteActivity)) {
                val ctx = applicationContext
                lifecycleScope.launch(Dispatchers.IO) { runCatching { PendingAudio.purgeAll(ctx) } }
            }
            // A previous take in this sheet (they hit "Record again") is no longer live. It
            // keeps its audio and stays retryable from Home; this take gets its own row.
            pendingId?.let { PendingAudio.release(it) }
            pendingId = null
            streaming?.cancel()
            streaming = null
            // Snapshot the target app now, while it still has focus, before our sheet or any
            // system window can steal it (otherwise the entry gets mislabelled, e.g. "System UI").
            dictationHostPkg = OpenWisprAccessibilityService.lastHostPackage
            recStartMs = System.currentTimeMillis()
            try {
                audioRecorder.start(
                    vadAutoStop = s.vadAutoStop,
                    hangoverSeconds = s.autoStopSeconds,
                    quiet = s.quietMode,
                    speakerGate = s.speakerGate,
                    voiceIsolation = s.voiceIsolation,
                    audioFocusMode = s.audioFocusMode,
                    preferExternalMic = s.preferExternalMic,
                    excludedExternalMics = s.excludedExternalMicSet(),
                    onAutoStop = { stopRecording(s) },
                )
            }
            catch (e: Exception) { error = e.message ?: tr("Couldn't start the mic."); stage = Stage.ERROR; return }
            stage = Stage.RECORDING
            // 10분 유휴·메모리 압박으로 내려간 모델을 발화 도중 백그라운드로 미리 올린다.
            OnDeviceStt.warmAsync(applicationContext, s)
            // 시트/리뷰 폴백 경로에서도 온디바이스 스트리밍 디코딩으로 대기 지연을 줄인다.
            val host = dictationHostPkg
            streaming = if (s.pipelinedWhisper && OnDeviceStt.isReady(applicationContext, s.sttModel)) {
                var cached: String? = null
                var loaded = false
                StreamingWhisper(applicationContext, s, audioRecorder, scope) {
                    if (!loaded) {
                        cached = VocabRepository(applicationContext).biasPromptForPackage(host).ifBlank { null }
                        loaded = true
                    }
                    cached
                }.also { it.start() }
            } else null
            BubbleService.instance?.showRecording()
            BubbleService.recordingStopper = { stopRecording(s) }
            ampJob?.cancel()
            ampJob = scope.launch {
                while (isActive && audioRecorder.isRecording) {
                    val raw = audioRecorder.amplitude()
                    BubbleService.instance?.showAmplitude(raw)
                    DictationStatus.silence.value = audioRecorder.silenceProgress()
                    // 시트가 숨겨진 chromeless 경로에서는 미사용 amps 리스트 갱신을 생략한다.
                    if (!chromeless) {
                        amps.add(AudioRecorder.level(raw))
                        if (amps.size > 56) amps.removeAt(0)
                    }
                    delay(55)
                }
            }
        }

        fun requestMicThenRecord(s: Settings) {
            val granted = ContextCompat.checkSelfPermission(
                this, Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) startRecording(s) else micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }

        fun ensurePermissionThenRecord(s: Settings) {
            if (!OnDeviceStt.isReady(this, s.sttModel)) {
                // No model on disk at all. Onboarding starts the download and deliberately
                // doesn't wait for it, so a first dictation can land mid-download: sit on a
                // spinner and start the moment it lands. With no download running there is
                // nothing to wait for, so say so at once.
                if (!WhisperModelManager.anyDownloading) {
                    error = tr("On-device model not downloaded. Open Settings → Models & language.")
                    stage = Stage.ERROR
                    return
                }
                error = null
                stage = Stage.WAITING_MODEL
                scope.launch {
                    val deadline = System.currentTimeMillis() + MODEL_WAIT_TIMEOUT_MS
                    while (System.currentTimeMillis() < deadline) {
                        delay(500)
                        if (OnDeviceStt.isReady(this@RewriteActivity, s.sttModel)) {
                            requestMicThenRecord(s)
                            return@launch
                        }
                    }
                    error = tr("On-device model not downloaded. Open Settings → Models & language.")
                    stage = Stage.ERROR
                }
                return
            }
            requestMicThenRecord(s)
        }

        fun onMicTap() {
            val s = settings ?: return
            when (stage) {
                Stage.RECORDING -> stopRecording(s)
                Stage.IDLE, Stage.REVIEW, Stage.ERROR -> ensurePermissionThenRecord(s)
                else -> {}
            }
        }

        /**
         * [discardAudio] separates the two ways out of this sheet. "Discard" is the user
         * throwing the dictation away — a terminal outcome, so the recording goes with it.
         * Backing out of an error is not: that audio stays on disk, retryable from Home.
         */
        fun cancelAndFinish(discardAudio: Boolean = false) {
            streamJob?.cancel(); ampJob?.cancel()
            streaming?.cancel(); streaming = null
            TranscribeProgress.end()
            BubbleService.recordingStopper = null
            BubbleService.instance?.showIdle()
            audioRecorder.cancel()
            pendingId?.let { id ->
                val ctx = applicationContext
                pendingId = null
                if (discardAudio) ioScope.launch { runCatching { PendingAudio.discard(ctx, id) } }
                else PendingAudio.release(id)
            }
            setResult(Activity.RESULT_CANCELED)
            finish()
        }

        LaunchedEffect(Unit) {
            val s = repo.get().forDictation(); settings = s
            val retry = retryId
            if (retry != null) {
                // Opened from Home to re-run a recording an earlier attempt never finished.
                val rec = withContext(Dispatchers.IO) { PendingAudio.get(this@RewriteActivity, retry) }
                val saved = withContext(Dispatchers.IO) { PendingAudio.samples(this@RewriteActivity, retry) }
                if (rec == null || saved == null) {
                    error = tr("That recording is no longer on this device."); stage = Stage.ERROR
                } else {
                    durationSec = rec.durationSec
                    dictationHostPkg = rec.appPackage.ifBlank { null }
                    val retrySettings = s.copy(
                        sttModel = retryModelId?.takeIf { it.isNotBlank() } ?: s.sttModel,
                        quietMode = rec.quietMode,
                    )
                    settings = retrySettings
                    runTranscription(retrySettings, saved, retry)
                }
            } else if (autoRecord) ensurePermissionThenRecord(s)
        }
        LaunchedEffect(pendingStart) {
            if (pendingStart) { pendingStart = false; settings?.let { startRecording(it) } }
        }
        // Auto-insert after the edit window unless the user is editing.
        LaunchedEffect(stage, editing) {
            if (stage == Stage.REVIEW && !editing && finalText.isNotBlank()) {
                val total = editWindowMs(finalText)
                var e = 0L; val step = 16L
                while (e < total && isActive) {
                    countdown = 1f - e.toFloat() / total
                    delay(step); e += step
                }
                if (isActive && stage == Stage.REVIEW && !editing) {
                    recordHistory(transcript, finalText, durationSec, edited = false)
                    acceptVoice(finalText, settings)
                }
            }
        }
        LaunchedEffect(editing) { if (editing) runCatching { editFocus.requestFocus() } }
        // Gentle cue when the result is ready to review (before it auto-inserts).
        LaunchedEffect(stage) {
            if (stage == Stage.REVIEW) runCatching { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
        }
        DisposableEffect(Unit) {
            onDispose {
                streaming?.cancel()
                streaming = null
                TranscribeProgress.end()
                BubbleService.recordingStopper = null
                ampJob?.cancel()
                BubbleService.instance?.showIdle()
            }
        }

        // On the direct-insert path the bubble *is* the UI. Recording already turns it into a
        // waveform; this carries it through transcribe and polish, which is otherwise a silent
        // gap with nothing on screen at all.
        LaunchedEffect(stage) {
            if (chromeless && (stage == Stage.TRANSCRIBING)) {
                BubbleService.instance?.showWorking()
            }
        }

        // No sheet: listening and working live on the bubble, and the text lands in the field.
        // An error still needs somewhere to be said, so it brings the sheet back rather than
        // failing invisibly. Everything above this point is effects and runs either way; the
        // sheet body below is pure UI, which is what makes returning here safe.
        // Waiting for the model download is said too: with nothing drawn, this transparent
        // window sat over the app taking every touch until Back.
        if (chromeless && stage != Stage.ERROR && stage != Stage.WAITING_MODEL) return

        BottomSheet(onScrimTap = { if (stage == Stage.RECORDING) onMicTap() else cancelAndFinish() }) {
            SheetHeader(
                when (stage) {
                    Stage.WAITING_MODEL -> tr("Finishing setup")
                    Stage.RECORDING -> tr("Listening")
                    Stage.TRANSCRIBING -> tr("Transcribing")
                    Stage.REVIEW -> tr("Ready")
                    else -> tr("Soksak")
                }
            )

            when (stage) {
                Stage.WAITING_MODEL -> {
                    TranscribingRing(tr("Finishing setup"))
                    Text(
                        tr("Your speech model is still downloading. I'll start listening the moment it's ready."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { cancelAndFinish() }) { Text(tr("Cancel")) }
                    }
                }

                Stage.RECORDING -> {
                    ListeningOrb(amps, Modifier.fillMaxWidth().height(132.dp))
                    // Only promise an auto-stop when one can actually happen. The old copy said
                    // "I'll stop when you pause" unconditionally, including when auto-stop was
                    // switched off or the VAD model had failed to load, so the recording just
                    // ran on and looked broken.
                    Text(
                        when {
                            audioRecorder.vadActive -> tr("Speak now. I'll stop when you pause.")
                            else -> tr("Speak now. Tap Done when you're finished.")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { cancelAndFinish() }) { Text(tr("Cancel")) }
                        TextButton(onClick = { onMicTap() }) {
                            Icon(Icons.Default.Check, null, Modifier.size(18.dp)); Text("  " + tr("Done"))
                        }
                    }
                }

                Stage.TRANSCRIBING -> TranscribingRing(tr("Transcribing"), progress = transcribeProgress)

                Stage.REVIEW -> {
                    if (editing) {
                        OutlinedTextField(
                            value = editText,
                            onValueChange = { editText = it },
                            modifier = Modifier.fillMaxWidth().focusRequester(editFocus),
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = {
                                runCatching { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
                                cancelAndFinish(discardAudio = true)
                            }) {
                                Icon(Icons.Default.Close, null, Modifier.size(18.dp)); Text("  " + tr("Discard"))
                            }
                            TextButton(onClick = {
                                runCatching { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
                                learnFromEditAsync(finalText, editText)
                                recordHistory(transcript, editText, durationSec, edited = true)
                                acceptVoice(editText, settings)
                            }) {
                                Icon(Icons.Default.Check, null, Modifier.size(18.dp)); Text("  " + tr("Insert"))
                            }
                        }
                    } else {
                        notice?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutputText(finalText)
                        LinearProgressIndicator(
                            progress = { countdown },
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(3.dp)),
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(onClick = {
                                runCatching { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
                                editing = true
                            }) {
                                Icon(Icons.Default.Edit, null, Modifier.size(18.dp)); Text("  " + tr("Edit"))
                            }
                            Row {
                                TextButton(onClick = {
                                    runCatching { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
                                    cancelAndFinish(discardAudio = true)
                                }) { Text(tr("Discard")) }
                                TextButton(onClick = {
                                    runCatching { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
                                    recordHistory(transcript, finalText, durationSec, edited = false)
                                                    acceptVoice(finalText, settings)
                                }) {
                                    Icon(Icons.Default.Check, null, Modifier.size(18.dp)); Text("  " + tr("Insert"))
                                }
                            }
                        }
                    }
                }

                Stage.IDLE, Stage.ERROR -> {
                    if (error != null) {
                        Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    }
                    // The recording outlived the failure, so offer to re-run it before asking
                    // the user to say the whole thing again. Two choices only — re-run the
                    // audio we still have, or start over. Back dismisses; the recording stays
                    // on disk either way and is retryable from Home.
                    val saved = pendingId
                    if (saved != null) {
                        Text(
                            tr("Your recording is saved on this device. Nothing was lost."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        if (saved != null) {
                            TextButton(onClick = {
                                settings?.let { s -> retryTranscription(s) }
                            }) {
                                Icon(Icons.Default.Refresh, null, Modifier.size(18.dp)); Text("  " + tr("Retry"))
                            }
                        }
                        TextButton(onClick = { onMicTap() }) {
                            Icon(Icons.Default.Mic, null, Modifier.size(18.dp))
                            Text("  " + if (saved != null) tr("Record again") else tr("Try again"))
                        }
                    }
                }
            }
        }
    }

    // ---------------- shared UI pieces ----------------

    @Composable
    private fun BottomSheet(onScrimTap: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            // Tap above the sheet to dismiss/stop.
            Spacer(Modifier.fillMaxSize().clickable(onClick = onScrimTap))
            Surface(
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().imePadding(),
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
                tonalElevation = 8.dp,
                shadowElevation = 16.dp,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    content = content,
                )
            }
        }
    }

    @Composable
    private fun SheetHeader(title: String) {
        // Mono uppercase "eyebrow" caption (handoff label spec).
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(DuskBrush))
            Text(
                title.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    @Composable
    private fun OutputText(text: String) {
        Column(Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
        }
    }

    /** Transcribing/Polishing: a rotating dusk ring around the mark, or determinate progress when known. */
    @Composable
    private fun TranscribingRing(label: String, progress: Float = 0f) {
        val clamped = progress.coerceIn(0f, 1f)
        val determinate = clamped > 0.01f
        val trackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
        val density = LocalDensity.current
        val strokeWidthPx = remember(density) { with(density) { 4.dp.toPx() } }
        val ringStroke = remember(strokeWidthPx) { Stroke(width = strokeWidthPx, cap = StrokeCap.Round) }
        val detBrush = remember { Brush.sweepGradient(listOf(BrandLavender, BrandViolet, BrandDusk, BrandLavender)) }
        val indetBrush = remember {
            Brush.sweepGradient(listOf(BrandLavender.copy(alpha = 0f), BrandLavender, BrandViolet, BrandDusk))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                if (determinate) {
                    Canvas(Modifier.fillMaxSize()) {
                        val arcTopLeft = Offset(strokeWidthPx / 2f, strokeWidthPx / 2f)
                        val arcSize = Size(size.width - strokeWidthPx, size.height - strokeWidthPx)
                        drawArc(
                            color = trackColor,
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = arcTopLeft,
                            size = arcSize,
                            style = ringStroke,
                        )
                        drawArc(
                            brush = detBrush,
                            startAngle = -90f,
                            sweepAngle = 360f * clamped,
                            useCenter = false,
                            topLeft = arcTopLeft,
                            size = arcSize,
                            style = ringStroke,
                        )
                    }
                } else {
                    // 확정 진행률이 없을 때만 무한 회전 트랜지션을 실행한다.
                    IndeterminateRingArc(strokeWidthPx, ringStroke, indetBrush)
                }
                Icon(
                    painter = painterResource(R.drawable.ic_mark),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                if (determinate) "${label.uppercase()} ${(clamped * 100).toInt()}%" else label.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    @Composable
    private fun IndeterminateRingArc(strokeWidthPx: Float, ringStroke: Stroke, brush: Brush) {
        val t = rememberInfiniteTransition(label = "ring")
        val angleState = t.animateFloat(
            initialValue = 0f, targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
            label = "spin",
        )
        Canvas(Modifier.fillMaxSize()) {
            val arcTopLeft = Offset(strokeWidthPx / 2f, strokeWidthPx / 2f)
            val arcSize = Size(size.width - strokeWidthPx, size.height - strokeWidthPx)
            rotate(angleState.value) {
                drawArc(
                    brush = brush,
                    startAngle = 0f,
                    sweepAngle = 300f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = ringStroke,
                )
            }
        }
    }

    /** Listening: a dusk-gradient disc with live equalizer bars and outward ripple rings. */
    @Composable
    private fun ListeningOrb(amps: List<Float>, modifier: Modifier = Modifier) {
        val t = rememberInfiniteTransition(label = "orb")
        val rippleState = t.animateFloat(
            initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing)),
            label = "ripple",
        )
        val density = LocalDensity.current
        val rippleStroke = remember(density) { Stroke(width = with(density) { 2.dp.toPx() }) }
        Box(modifier, contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val baseR = size.minDimension * 0.30f
                val ripple = rippleState.value

                // 프레임마다 takeLast 리스트를 새로 할당하지 않고 인덱스로 직접 순회한다.
                val n = amps.size
                var level = 0f
                val levelStart = (n - 8).coerceAtLeast(0)
                for (idx in levelStart until n) {
                    val v = amps[idx]
                    if (v > level) level = v
                }

                // Outward ripples — "the breath becomes a sound."
                for (k in 0..1) {
                    val p = (ripple + k * 0.5f) % 1f
                    val r = baseR * (1f + p * 1.7f)
                    drawCircle(
                        color = BrandViolet.copy(alpha = (1f - p) * 0.35f),
                        radius = r,
                        center = center,
                        style = rippleStroke,
                    )
                }

                // Gradient disc, gently breathing with the live level.
                val discR = baseR * (1f + level * 0.12f)
                drawCircle(brush = DuskBrush, radius = discR, center = center)

                // Light equalizer bars over the disc.
                val barStart = (n - 9).coerceAtLeast(0)
                val barCount = n - barStart
                if (barCount > 0) {
                    val span = discR * 1.25f
                    val slot = (span * 2f) / barCount
                    val barW = (slot * 0.5f).coerceAtLeast(2f)
                    val corner = CornerRadius(barW / 2f, barW / 2f)
                    for (i in 0 until barCount) {
                        val a = amps[barStart + i]
                        val h = (a * discR * 1.6f).coerceIn(barW, discR * 1.7f)
                        val x = center.x - span + i * slot + slot / 2f
                        drawRoundRect(
                            color = MarkLight,
                            topLeft = Offset(x - barW / 2f, center.y - h / 2f),
                            size = Size(barW, h),
                            cornerRadius = corner,
                        )
                    }
                }
            }
        }
    }
}

/** 온디바이스 전사 예외를 사용자에게 이해하기 쉬운 문구로 변환한다. */
internal fun friendlyTranscriptionError(e: Throwable): String {
    val msg = e.message?.trim().orEmpty()
    val low = msg.lowercase()
    return when {
        e is OutOfMemoryError || "out of memory" in low ->
            tr("Not enough memory for this model. Try a smaller model in Settings.")
        e is java.net.SocketTimeoutException || "timeout" in low || "timed out" in low ->
            tr("That took too long. Try again.")
        msg.isNotEmpty() -> msg
        else -> tr("Transcription failed. Try again.")
    }
}
