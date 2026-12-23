package com.voicerewriter

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.MicrophoneDirection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Captures raw 16 kHz mono PCM16 from the mic with AudioRecord. [stop] hands back the
 * take as plain samples; persisting it is [PendingAudio]'s job, and every backend is fed
 * from that durable copy rather than from a buffer that only exists in this process.
 *
 * Requires the RECORD_AUDIO permission (the activity checks before start()).
 */
class AudioRecorder(private val context: Context) {

    /** 외부 마이크 라우팅 세션 상태(종료 시 통신 장치·오디오 모드 원복용). */
    internal data class ExternalMicSession(
        val device: AudioDeviceInfo?,
        val btCommActive: Boolean,
        val previousAudioMode: Int?,
        val legacyScoStarted: Boolean = false,
    )

    companion object {
        const val SAMPLE_RATE = 16_000 // Whisper is trained at 16 kHz
        /** OOM 방지를 위한 단일 녹음 최대 길이(15분 = 14,400,000 샘플). */
        const val MAX_RECORD_SAMPLES = 15 * 60 * SAMPLE_RATE

        /** 말 도중 VoxLock 분리 출력이 무음화됐을 때 원음 전환을 발동하는 기준 샘플 수(1.5~2.0s). */
        internal fun midSpeechSwitchSamples(hangoverSamples: Int): Int =
            min(2 * SAMPLE_RATE, max(hangoverSamples, (1.5 * SAMPLE_RATE).toInt()))

        /**
         * 녹음 중 VoxLock을 닫고 원음+화자 게이트 스트리밍으로 전환할지 판정한다.
         * - 말 도중 분리 출력만 무음(단발 파편 누출 포함)이 됐고 원음에서 본인 발화가 이어지는 경우
         * - 또는 초반부터 unheard가 누적되며 원음에서 본인 목소리가 확인된 경우
         */
        internal fun shouldSwitchIsolationToMic(
            speechStarted: Boolean,
            isoSilenceSamples: Long,
            hangoverSamples: Int,
            targetActiveNow: Boolean,
            unheardSeconds: Double,
            hasTargetVoice: Boolean,
        ): Boolean {
            val midSpeechDrop = speechStarted &&
                isoSilenceSamples >= midSpeechSwitchSamples(hangoverSamples) &&
                targetActiveNow
            return midSpeechDrop || (unheardSeconds >= IsolationWatch.LOST_UNHEARD_S && hasTargetVoice)
        }

        /**
         * 짧은 발화 등에서 녹음 중 원음 전환이 일어나기 전에 종료됐으나, VoxLock 분리 출력이
         * 원음 대비 과도하게 감쇠(RMS -10dB 이상, 피크 -5dB 이상 동반 저하 및 분리 RMS -36dB 이하)되고
         * 말소리 구간 일부까지 유실된 경우 원음+화자 게이트로 폴백할지 판정한다.
         */
        internal fun isOverAttenuatedIsolation(
            micRmsDb: Int,
            isoRmsDb: Int,
            micPeakDb: Int,
            isoPeakDb: Int,
            micSoundSeconds: Double,
            isolatedSpeechSeconds: Double,
            hasTargetVoice: Boolean,
        ): Boolean {
            if (!hasTargetVoice) return false
            if (micSoundSeconds < IsolationWatch.LOST_MIN_SOUND_S) return false
            val rmsDropDb = micRmsDb - isoRmsDb
            val peakDropDb = micPeakDb - isoPeakDb
            return rmsDropDb >= 10 &&
                peakDropDb >= 5 &&
                isoRmsDb <= -36 &&
                isolatedSpeechSeconds < micSoundSeconds * 0.85
        }

        /**
         * Peak sample value treated as "full" by the level meters.
         *
         * Measured, not guessed: a real 5.3s dictation recorded through this class peaks at 3592
         * of a possible 32767, with ordinary speech between 1300 and 2900 and the gaps between
         * words around 150. [MediaRecorder.AudioSource.VOICE_RECOGNITION] records quiet by
         * design — it is tuned for a recognizer, not for playback — so scaling against full
         * scale, or against the 14000 both meters used to use, pins every bar to its floor and
         * the waveform never visibly moves.
         */
        private const val FULL_SCALE_PEAK = 6000f

        /**
         * Map a raw peak from [amplitude] onto 0..1 for a level meter.
         *
         * Square root, because loudness is perceived roughly logarithmically: a linear meter
         * spends most of its travel on the loudest tenth of the range and leaves normal speech
         * crawling along the bottom. Shared by the bubble's waveform and the sheet's orb so the
         * two cannot drift apart — they are showing the same signal and should agree.
         */
        fun level(peak: Int): Float =
            sqrt((peak / FULL_SCALE_PEAK).coerceIn(0f, 1f))
        private const val SPEECH_START_PROB = SileroVad.SPEECH_PROB
        private const val SPEECH_END_PROB = 0.35f

        /**
         * Silence needed before auto-stop fires. Was 0.8s, which is shorter than an ordinary
         * mid-sentence pause ("so... the thing is") and cut people off mid-thought - the main
         * reason auto-stop felt broken on a phone. Tap is now the long-form gesture, so this
         * leans patient; tapping the bubble again ends it instantly.
         */
        private const val DEFAULT_HANGOVER_S = 1.6

        /**
         * Speech that must accumulate before auto-stop can arm at all. Without this, one
         * 32ms frame over the start threshold - a cough, a door, a keyboard click - counted
         * as "they started talking", and the hangover then ended the recording before the
         * user had said a word.
         */
        private const val MIN_SPEECH_SAMPLES = (0.4 * SAMPLE_RATE).toInt()

        private const val PRE_PAD_SAMPLES = (0.2 * SAMPLE_RATE).toInt()
        private const val POST_PAD_SAMPLES = (0.3 * SAMPLE_RATE).toInt()

        // A second Silero for the microphone's speaker gate under voice isolation; one take at a time.
        @Volatile private var secondVadInstance: SileroVad? = null
        private val activeSecondVadUsers = AtomicInteger(0)

        /** 녹음 시작 시 VoxLock과 보조 VAD·CAM++ 게이트를 병렬 로드하기 위한 경량 데몬 실행기. */
        private val auxLoadExecutor: ExecutorService = ThreadPoolExecutor(
            0,
            2,
            30L,
            TimeUnit.SECONDS,
            SynchronousQueue(),
            { runnable ->
                Thread(runnable, "AudioRecorder-aux").apply { isDaemon = true }
            },
            ThreadPoolExecutor.CallerRunsPolicy(),
        )

        /** 캡처 워커 스레드의 스케줄링 우선순위를 [Process.THREAD_PRIORITY_URGENT_AUDIO]로 best-effort 상향한다. */
        internal fun applyCaptureThreadPriority(
            setter: (Int) -> Unit = { Process.setThreadPriority(it) },
        ): Boolean = runCatching {
            setter(Process.THREAD_PRIORITY_URGENT_AUDIO)
        }.isSuccess

        internal data class ParallelAuxLoadResult<V, S, G>(
            val voxStream: V?,
            val secondVad: S?,
            val gate: G?,
        )

        /**
         * 녹음 시작 직후(`rec.startRecording()` 이후) VoxLock 스트림과 보조 VAD·CAM++ 게이트를 병렬로 연다.
         * 취소 또는 어느 한쪽의 예외 발생 시 이미 획득한 모든 리소스를 누수 없이 정리한다.
         */
        internal fun <V, S, G> loadAuxModelsInParallel(
            isolating: Boolean,
            hasMainVad: Boolean,
            needGate: Boolean,
            isCancelled: () -> Boolean,
            openVoxLock: () -> V?,
            closeVoxLock: (V) -> Unit,
            openSecondVad: () -> S?,
            releaseSecondVad: (S) -> Unit,
            openGateHandle: () -> G?,
            releaseGateHandle: (G) -> Unit,
            executor: ExecutorService = auxLoadExecutor,
        ): ParallelAuxLoadResult<V, S, G> {
            if (!isolating) {
                if (isCancelled()) return ParallelAuxLoadResult(null, null, null)
                val gate = if (needGate && hasMainVad) openGateHandle() else null
                if (isCancelled()) {
                    if (gate != null) runCatching { releaseGateHandle(gate) }
                    return ParallelAuxLoadResult(null, null, null)
                }
                return ParallelAuxLoadResult(null, null, gate)
            }

            val voxFuture = executor.submit(Callable { openVoxLock() })
            var localVad: S? = null
            var localGate: G? = null
            var localError: Throwable? = null
            try {
                if (hasMainVad && !isCancelled()) {
                    localVad = openSecondVad()
                }
                if (needGate && hasMainVad && !isCancelled()) {
                    localGate = openGateHandle()
                }
            } catch (t: Throwable) {
                localError = t
            }

            var voxStream: V? = null
            var voxError: Throwable? = null
            try {
                voxStream = voxFuture.get()
            } catch (e: ExecutionException) {
                voxError = e.cause ?: e
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                voxError = e
            } catch (t: Throwable) {
                voxError = t
            }

            val error = localError ?: voxError
            if (error != null || isCancelled()) {
                if (voxStream != null) runCatching { closeVoxLock(voxStream) }
                if (localVad != null) runCatching { releaseSecondVad(localVad) }
                if (localGate != null) runCatching { releaseGateHandle(localGate) }
                if (error != null) throw error
                return ParallelAuxLoadResult(null, null, null)
            }

            val watching = voxStream != null && hasMainVad
            if (watching) {
                if (localVad == null && localGate != null) {
                    runCatching { releaseGateHandle(localGate) }
                    localGate = null
                }
            } else {
                if (localVad != null) {
                    runCatching { releaseSecondVad(localVad) }
                    localVad = null
                }
                if (!(voxStream == null && needGate && hasMainVad) && localGate != null) {
                    runCatching { releaseGateHandle(localGate) }
                    localGate = null
                }
            }
            return ParallelAuxLoadResult(voxStream, localVad, localGate)
        }

        private fun retainSecondVad(context: Context): SileroVad? = synchronized(this) {
            val inst = secondVadInstance?.takeUnless { it.isClosed }
                ?: SileroVad.create(context)?.also { secondVadInstance = it }
            if (inst != null) activeSecondVadUsers.incrementAndGet()
            inst
        }

        private fun releaseSecondVad() {
            activeSecondVadUsers.updateAndGet { cur -> if (cur > 0) cur - 1 else 0 }
        }

        /** 블루투스 SCO/BLE 통신 링크 성립 대기 상한(ms). */
        private const val BT_COMM_CONNECT_TIMEOUT_MS = 1_500L

        /** AudioDeviceInfo 타입이 블루투스(SCO/BLE) 마이크인지 판별한다. */
        internal fun isBluetoothInputType(type: Int, sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (sdkInt >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET)

        /**
         * 외부 마이크 라우팅 시 사용할 [MediaRecorder.AudioSource]를 선택한다.
         * 블루투스 SCO/BLE는 `MODE_IN_COMMUNICATION` + `setCommunicationDevice()`와 짝을 이루는
         * `VOICE_COMMUNICATION`이어야 헤드셋 마이크로 라우팅된다.
         */
        internal fun audioSourceForExternalDevice(
            extType: Int?,
            btCommActive: Boolean,
            sdkInt: Int = Build.VERSION.SDK_INT,
        ): Int = if (btCommActive && extType != null && isBluetoothInputType(extType, sdkInt)) {
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        } else {
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        }

        /** Android 12+에서 블루투스 마이크 라우팅에 필요한 BLUETOOTH_CONNECT 권한 보유 여부. */
        fun hasBluetoothConnectPermission(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED

        /**
         * 블루투스 통신 세션 종료 시 복구할 [AudioManager] 모드를 결정한다.
         * 실제 전화 통화 중(`MODE_IN_CALL`/`MODE_RINGTONE`/`MODE_CALL_SCREENING`)이 아니라면,
         * 진입 시 이미 `MODE_IN_COMMUNICATION`이었더라도 반드시 `MODE_NORMAL`로 복구해 고착을 막는다.
         */
        internal fun restoreAudioModeFor(savedMode: Int?, sdkInt: Int = Build.VERSION.SDK_INT): Int? = when {
            savedMode == AudioManager.MODE_IN_CALL -> null
            savedMode == AudioManager.MODE_RINGTONE -> null
            sdkInt >= Build.VERSION_CODES.R && savedMode == AudioManager.MODE_CALL_SCREENING -> null
            else -> AudioManager.MODE_NORMAL
        }

        /** [AudioManager.getMode] 값을 읽기 쉬운 진단 문자열로 변환한다. */
        internal fun formatAudioMode(mode: Int?, sdkInt: Int = Build.VERSION.SDK_INT): String = when {
            mode == null -> "null"
            mode == AudioManager.MODE_NORMAL -> "NORMAL(0)"
            mode == AudioManager.MODE_RINGTONE -> "RINGTONE(1)"
            mode == AudioManager.MODE_IN_CALL -> "IN_CALL(2)"
            mode == AudioManager.MODE_IN_COMMUNICATION -> "IN_COMM(3)"
            sdkInt >= Build.VERSION_CODES.R && mode == AudioManager.MODE_CALL_SCREENING -> "CALL_SCREEN(4)"
            else -> "MODE($mode)"
        }

        /** 현재 [AudioManager]의 오디오 모드·통신 장치·레거시 SCO 상태를 한 줄 요약한다. */
        private fun audioCommState(am: AudioManager): String {
            val mode = formatAudioMode(runCatching { am.mode }.getOrNull())
            val comm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                formatDevice(runCatching { am.communicationDevice }.getOrNull())
            } else {
                "n/a"
            }
            @Suppress("DEPRECATION")
            val sco = runCatching { am.isBluetoothScoOn }.getOrNull()
            return "mode=$mode comm=$comm sco=$sco"
        }

        /**
         * 블루투스(SCO/BLE) 외부 마이크가 연결돼 있으면 `AudioRecord` 생성 전에 통신 오디오 모드와
         * 통신 장치를 활성화하고 링크 성립까지 최대 [BT_COMM_CONNECT_TIMEOUT_MS] 대기한다.
         * USB/유선 헤드셋은 통신 모드 전환 없이 장치 정보만 돌려준다.
         */
        internal fun prepareExternalMicSession(
            context: Context,
            am: AudioManager?,
            excludedDevices: Set<String> = emptySet(),
        ): ExternalMicSession {
            if (am == null) return ExternalMicSession(null, false, null)
            val ext = findPreferredExternalInput(am, excludedDevices) ?: return ExternalMicSession(null, false, null)
            if (!isBluetoothInputType(ext.type, Build.VERSION.SDK_INT)) {
                return ExternalMicSession(ext, btCommActive = false, previousAudioMode = null)
            }
            if (!hasBluetoothConnectPermission(context)) {
                Log.w("AudioRecorder", "BLUETOOTH_CONNECT permission not granted; cannot route BT mic")
                return ExternalMicSession(ext, btCommActive = false, previousAudioMode = null)
            }
            val beforeState = audioCommState(am)
            val savedMode = runCatching { am.mode }.getOrNull()
            val restoreMode = restoreAudioModeFor(savedMode)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                var touchedMode = false
                var commSet = false
                val t0 = android.os.SystemClock.elapsedRealtime()
                try {
                    if (restoreMode != null) {
                        if (savedMode != AudioManager.MODE_IN_COMMUNICATION) {
                            am.mode = AudioManager.MODE_IN_COMMUNICATION
                        }
                        touchedMode = true
                    }
                    val commTarget = am.availableCommunicationDevices.firstOrNull {
                        it.type == ext.type && (ext.address.isEmpty() || it.address == ext.address)
                    } ?: am.availableCommunicationDevices.firstOrNull { it.type == ext.type }
                    if (commTarget == null) {
                        Log.w("AudioRecorder", "no matching communication device for ${formatDevice(ext)} before=[$beforeState]")
                        if (touchedMode && restoreMode != null) runCatching { am.mode = restoreMode }
                        return ExternalMicSession(ext, btCommActive = false, previousAudioMode = null)
                    }
                    val latch = CountDownLatch(1)
                    val listener = AudioManager.OnCommunicationDeviceChangedListener { active ->
                        if (active != null && active.type == commTarget.type) {
                            latch.countDown()
                        }
                    }
                    am.addOnCommunicationDeviceChangedListener(Runnable::run, listener)
                    try {
                        val accepted = am.setCommunicationDevice(commTarget)
                        if (!accepted) {
                            Log.w("AudioRecorder", "setCommunicationDevice(${formatDevice(commTarget)}) returned false before=[$beforeState]")
                            if (touchedMode && restoreMode != null) runCatching { am.mode = restoreMode }
                            return ExternalMicSession(ext, btCommActive = false, previousAudioMode = null)
                        }
                        commSet = true
                        if (am.communicationDevice?.type != commTarget.type) {
                            latch.await(BT_COMM_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        }
                    } finally {
                        runCatching { am.removeOnCommunicationDeviceChangedListener(listener) }
                    }
                    val activeType = runCatching { am.communicationDevice?.type }.getOrNull()
                    val waitMs = android.os.SystemClock.elapsedRealtime() - t0
                    if (activeType != commTarget.type) {
                        Log.w(
                            "AudioRecorder",
                            "BT communication device did not become active in ${waitMs}ms (active=$activeType, want=${commTarget.type}) before=[$beforeState] after=[${audioCommState(am)}]",
                        )
                        if (commSet) runCatching { am.clearCommunicationDevice() }
                        if (touchedMode && restoreMode != null) runCatching { am.mode = restoreMode }
                        return ExternalMicSession(ext, btCommActive = false, previousAudioMode = null)
                    }
                    Log.i(
                        "AudioRecorder",
                        "bt-comm acquire: target=${formatDevice(commTarget)} wait=${waitMs}ms before=[$beforeState] after=[${audioCommState(am)}]",
                    )
                    return ExternalMicSession(
                        device = ext,
                        btCommActive = true,
                        previousAudioMode = if (touchedMode) restoreMode else null,
                    )
                } catch (t: Throwable) {
                    Log.w("AudioRecorder", "prepareExternalMicSession failed: ${t.message} before=[$beforeState]")
                    if (commSet) runCatching { am.clearCommunicationDevice() }
                    if (touchedMode && restoreMode != null) runCatching { am.mode = restoreMode }
                    return ExternalMicSession(ext, btCommActive = false, previousAudioMode = null)
                }
            } else {
                var touchedMode = false
                var scoStarted = false
                try {
                    if (restoreMode != null) {
                        if (savedMode != AudioManager.MODE_IN_COMMUNICATION) {
                            am.mode = AudioManager.MODE_IN_COMMUNICATION
                        }
                        touchedMode = true
                    }
                    @Suppress("DEPRECATION")
                    am.startBluetoothSco()
                    @Suppress("DEPRECATION")
                    am.isBluetoothScoOn = true
                    scoStarted = true
                    Log.i(
                        "AudioRecorder",
                        "bt-comm acquire(legacy): target=${formatDevice(ext)} before=[$beforeState] after=[${audioCommState(am)}]",
                    )
                    return ExternalMicSession(
                        device = ext,
                        btCommActive = true,
                        previousAudioMode = if (touchedMode) restoreMode else null,
                        legacyScoStarted = true,
                    )
                } catch (t: Throwable) {
                    Log.w("AudioRecorder", "legacy startBluetoothSco failed: ${t.message} before=[$beforeState]")
                    if (scoStarted) {
                        @Suppress("DEPRECATION")
                        runCatching { am.isBluetoothScoOn = false; am.stopBluetoothSco() }
                    }
                    if (touchedMode && restoreMode != null) runCatching { am.mode = restoreMode }
                    return ExternalMicSession(ext, btCommActive = false, previousAudioMode = null)
                }
            }
        }

        /** 녹음 종료·실패 시 [prepareExternalMicSession]에서 연 블루투스 통신 장치와 오디오 모드를 원복한다. */
        internal fun releaseExternalMicSession(
            am: AudioManager?,
            btCommActive: Boolean,
            previousAudioMode: Int?,
            legacyScoStarted: Boolean,
            postCheck: ((Runnable) -> Unit)? = null,
        ) {
            if (am == null) return
            if (!btCommActive && !legacyScoStarted && previousAudioMode == null) return
            val beforeState = audioCommState(am)
            if (btCommActive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { am.clearCommunicationDevice() }.onFailure {
                    Log.w("AudioRecorder", "bt-comm clearCommunicationDevice failed: ${it.message}")
                }
            }
            if (legacyScoStarted) {
                @Suppress("DEPRECATION")
                runCatching {
                    am.isBluetoothScoOn = false
                    am.stopBluetoothSco()
                }.onFailure {
                    Log.w("AudioRecorder", "bt-comm stopBluetoothSco failed: ${it.message}")
                }
            }
            if (previousAudioMode != null) {
                runCatching { am.mode = previousAudioMode }.onFailure {
                    Log.w("AudioRecorder", "bt-comm restore mode(${formatAudioMode(previousAudioMode)}) failed: ${it.message}")
                }
            }
            Log.i(
                "AudioRecorder",
                "bt-comm release: btComm=$btCommActive legacySco=$legacyScoStarted restore=${formatAudioMode(previousAudioMode)} before=[$beforeState] after=[${audioCommState(am)}]",
            )
            postCheck?.invoke(Runnable {
                Log.i("AudioRecorder", "bt-comm post-release(+1s): ${audioCommState(am)}")
            })
        }

        /** 내장 마이크 입력 장치([AudioDeviceInfo.TYPE_BUILTIN_MIC])를 찾는다. */
        fun findBuiltinInput(am: AudioManager?): AudioDeviceInfo? {
            if (am == null) return null
            val inputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_INPUTS) }.getOrNull() ?: return null
            return inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        }

        /** 프로필 등록·보강 시 선택한 [slot]과 실제 라우팅된 마이크 종류([routedExternal])가 어긋나는지 판별한다. */
        internal fun isProfileSlotRoutingMismatch(
            slot: VoiceLockManager.ProfileSlot,
            routedExternal: Boolean,
        ): Boolean = when (slot) {
            VoiceLockManager.ProfileSlot.EXTERNAL -> !routedExternal
            VoiceLockManager.ProfileSlot.BUILTIN -> routedExternal
        }

        /**
         * 블루투스(BLE/SCO)·USB·유선 헤드셋 등 선호 입력 장치가 있으면 [rec]에 지정한다.
         */
        internal fun applyPreferredDevice(rec: AudioRecord, ext: AudioDeviceInfo?) {
            if (ext == null) return
            runCatching { rec.setPreferredDevice(ext) }.onFailure {
                Log.d("AudioRecorder", "setPreferredDevice failed: ${it.message}")
            }
        }

        /**
         * `startRecording()` 직후 OS의 실제 입력 라우팅 장치를 읽는다.
         * 블루투스 통신 링크 직후에는 첫 조회가 잠시 null·내장 마이크로 잡힐 수 있어 짧게 재확인한다.
         */
        internal fun awaitRoutedDevice(rec: AudioRecord, expectExternal: Boolean): AudioDeviceInfo? {
            var dev = runCatching { rec.routedDevice }.getOrNull()
            if (!expectExternal || isExternalInputDevice(dev)) return dev
            repeat(10) {
                try {
                    Thread.sleep(30)
                } catch (_: InterruptedException) {
                    return dev
                }
                val next = runCatching { rec.routedDevice }.getOrNull()
                if (next != null) dev = next
                if (isExternalInputDevice(dev)) return dev
            }
            return dev
        }

        /** AudioDeviceInfo 타입이 블루투스·USB·유선 등 외부 마이크인지 판별한다. */
        internal fun isExternalInputType(type: Int, sdkInt: Int = Build.VERSION.SDK_INT): Boolean = when {
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
            sdkInt >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET -> true
            sdkInt >= Build.VERSION_CODES.O && type == AudioDeviceInfo.TYPE_USB_HEADSET -> true
            type == AudioDeviceInfo.TYPE_USB_DEVICE -> true
            type == AudioDeviceInfo.TYPE_WIRED_HEADSET -> true
            type == AudioDeviceInfo.TYPE_LINE_ANALOG -> true
            type == AudioDeviceInfo.TYPE_LINE_DIGITAL -> true
            else -> false
        }

        /** 입력 장치 타입에 맞는 Voice Lock 프로필 슬롯을 결정한다. */
        internal fun profileSlotForType(
            type: Int?,
            sdkInt: Int = Build.VERSION.SDK_INT,
        ): VoiceLockManager.ProfileSlot =
            if (type != null && isExternalInputType(type, sdkInt)) {
                VoiceLockManager.ProfileSlot.EXTERNAL
            } else {
                VoiceLockManager.ProfileSlot.BUILTIN
            }

        fun isExternalInputDevice(dev: AudioDeviceInfo?): Boolean =
            dev != null && isExternalInputType(dev.type)

        /** 기기 표시명이 제외 토큰 목록 중 하나에 대소문자 무시로 매칭(부분 포함)되는지 판별한다. */
        internal fun isDeviceExcluded(productName: String?, excludedTokens: Set<String>): Boolean {
            if (excludedTokens.isEmpty()) return false
            val name = productName?.trim()?.lowercase().orEmpty()
            if (name.isEmpty()) return false
            return excludedTokens.any { token ->
                val t = token.trim().lowercase()
                t.isNotEmpty() && name.contains(t)
            }
        }

        fun findPreferredExternalInput(
            am: AudioManager,
            excludedDevices: Set<String> = emptySet(),
        ): AudioDeviceInfo? {
            val inputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_INPUTS) }.getOrNull() ?: return null
            val priority = buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    add(AudioDeviceInfo.TYPE_BLE_HEADSET)
                }
                add(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    add(AudioDeviceInfo.TYPE_USB_HEADSET)
                }
                add(AudioDeviceInfo.TYPE_USB_DEVICE)
                add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
            }
            for (type in priority) {
                val match = inputs.firstOrNull {
                    it.type == type && !isDeviceExcluded(it.productName?.toString(), excludedDevices)
                }
                if (match != null) return match
            }
            return null
        }

        /** 현재 연결된 블루투스·외부 입력 장치 표시명을 반환한다(없으면 null). */
        fun connectedExternalInputName(context: Context): String? {
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
            val ext = findPreferredExternalInput(am) ?: return null
            return formatDevice(ext)
        }

        /** 현재 연결된 블루투스·외부 입력 장치의 순수 제품명(예: `KIA MOTORS`, `soundcore C50i`)을 반환한다. */
        fun connectedExternalInputProductName(context: Context): String? {
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
            val ext = findPreferredExternalInput(am) ?: return null
            return ext.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        }

        internal fun formatDevice(dev: AudioDeviceInfo?): String {
            if (dev == null) return "unknown"
            val typeName = when (dev.type) {
                AudioDeviceInfo.TYPE_BUILTIN_MIC -> "builtin_mic"
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired_headset"
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bt_sco"
                AudioDeviceInfo.TYPE_USB_DEVICE -> "usb_device"
                AudioDeviceInfo.TYPE_USB_HEADSET -> "usb_headset"
                AudioDeviceInfo.TYPE_TELEPHONY -> "telephony"
                AudioDeviceInfo.TYPE_LINE_ANALOG -> "line_analog"
                AudioDeviceInfo.TYPE_LINE_DIGITAL -> "line_digital"
                else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                    "ble_headset"
                } else {
                    "type_${dev.type}"
                }
            }
            val name = dev.productName?.toString()?.trim().orEmpty()
            return if (name.isNotEmpty()) "$typeName($name)" else typeName
        }

        /** 메모리 압박 시 녹음에 사용 중이 아닌 보조 Silero VAD 인스턴스를 안전하게 닫고 해제한다. */
        fun trimMemory() {
            val toClose = synchronized(this) {
                if (activeSecondVadUsers.get() > 0) return
                val cur = secondVadInstance
                secondVadInstance = null
                cur
            }
            toClose?.close()
        }
    }

    private val lifecycleLock = Any()
    private val platformLock = Any()
    private var record: AudioRecord? = null
    private var worker: Thread? = null
    private var starting = false
    private var cancelDuringStart = false
    @Volatile private var recording = false
    @Volatile private var lastPeak = 0 // most recent buffer peak, for the waveform
    /** 원시 마이크에서 0이 아닌 샘플을 한 번이라도 받았는지 여부 (배경 무음 차단 감지용). */
    @Volatile var micDeliveredNonZero = false
        private set
    /** API 29+ 시스템/타 앱 마이크 점유로 캡처가 무음화되었는지 여부. */
    @Volatile var isClientSilenced = false
        private set
    /** 녹음 시작 시 OS가 실제로 라우팅한 입력 장치 요약(진단 로그용). */
    @Volatile var lastRoutedDevice: String = ""
        private set
    /** 녹음이 실제 블루투스·외부 마이크로 라우팅되었는지 여부. */
    @Volatile var lastRoutedExternal: Boolean = false
        private set
    /** 현재 녹음이 블루투스 통신(SCO/BLE) 경로를 활성화한 상태인지 여부. */
    val isBluetoothCommActive: Boolean
        get() = synchronized(platformLock) { communicationDeviceSet || legacyScoStarted }
    /** 현재/직전 녹음의 Voice Lock 게이트에 실제 적용된 프로필 슬롯. */
    @Volatile var lastVoiceProfileSlot: VoiceLockManager.ProfileSlot? = null
        private set
    /** 녹음 중 클리핑(|sample| >= 32700) 비율(0..1, 진단 로그용). */
    @Volatile var lastClippedRatio: Float = 0f
        private set

    private var recordingCallback: AudioManager.AudioRecordingCallback? = null
    private var audioFocusRequest: Any? = null // API 26+ AudioFocusRequest (minSdk 24 호환 위해 Any 보관)
    private var legacyAudioFocusHeld = false
    private val legacyFocusListener = AudioManager.OnAudioFocusChangeListener { }
    private var communicationDeviceSet = false
    private var previousAudioMode: Int? = null
    private var legacyScoStarted = false
    @Volatile private var activeSessionId = 0
    @Volatile private var silencedCallbackFired = false

    // 단일 성장 버퍼(유휴 시에는 빈 배열로 축소해 대형 배열이 메모리에 상주하지 않게 한다).
    private val pcmLock = Any()
    private var pcm = ShortArray(0)
    @Volatile private var pcmLen = 0
    // One flag per Silero chunk of a spoken take (see [speechFlags]); guarded by pcmLock.
    private var speechFlagBuf = BooleanArray(0)
    private var speechFlagLen = 0
    @Volatile private var keepSpeechFlags = false
    @Volatile private var streamingAttached = false
    private var holdsSharedVad = false
    private var holdsSecondVad = false
    /**
     * 녹음 도중 VoxLock이 목소리를 잃어 원음+화자 게이트로 전환되면 증가한다.
     * [StreamingWhisper]가 이 값의 변화를 감지해 기존 분리 출력 조각을 비우고 원음 0번 샘플부터 재스캔한다.
     */
    @Volatile var streamGeneration = 0
        private set
    private val mainHandler = Handler(Looper.getMainLooper())

    // VAD state (only used when a Silero model is available + enabled)
    private var vad: SileroVad? = null
    private var hangoverSamples = (DEFAULT_HANGOVER_S * SAMPLE_RATE).toInt()
    private var totalSamples = 0
    private var speechStarted = false
    private var firstSpeechSample = 0
    private var lastSpeechSample = 0
    private var autoStopFired = false
    // Microphone level before and after voice isolation, for the log line a take leaves.
    private var micSq = 0.0
    private var micPeak = 0
    private var micN = 0L
    private var micClipped = 0L
    private var isoSq = 0.0
    private var isoPeak = 0
    private var isoN = 0L
    // Longest single isolation run and when the microphone opened: an isolation run that waits
    // behind a Whisper decode on the same NPU for longer than the mic buffer loses audio.
    private var voxMaxMs = 0L
    // Voice isolation only: whether the voice is still coming through ([voiceUnheard]), and the
    // level before/after isolation in 5s steps for the log — "it stopped hearing me" is otherwise
    // a soft voice or a dead isolation stream with nothing to tell them apart.
    private var isolationWatch: IsolationWatch? = null
    private var micSound: QuietSpeechDetector? = null
    private val levelSteps = ArrayList<String>()
    private var stepMicSq = 0.0
    private var stepMicN = 0
    private var stepIsoSq = 0.0
    private var stepIsoN = 0
    private var startedAtMs = 0L

    /**
     * How long the microphone has been open. Not since [start] was called: start loads the
     * models first, and on a cold voice-isolation take that took 0.6s of a 0.7s silent-mic probe.
     */
    val openForMs: Long
        get() = if (recording && startedAtMs > 0) android.os.SystemClock.elapsedRealtime() - startedAtMs else 0L
    private var speechSamples = 0
    private var quietDetector: QuietSpeechDetector? = null
    private var speakerGateSession: SpeakerGateSession? = null
    private var voxLockStream: VoxLockEngine.Stream? = null
    // Voice isolation only: 원음과 원음 기준 CAM++ 화자 게이트.
    // 분리 출력은 음색 변형으로 CAM++ 점수가 떨어질 수 있어(2026-11-28 로그: 원음 0.54 → 분리 0.15),
    // 2차 마스킹·자동 중지·원음 폴백을 모두 원음 기준 [micGate] 하나로 처리한다. Guarded by pcmLock.
    private var micPcm = ShortArray(0)
    private var micPcmLen = 0
    private var micSpeechFlagBuf = BooleanArray(0)
    private var micSpeechFlagLen = 0
    private var micGate: SpeakerGateSession? = null
    private var micVad: SileroVad? = null
    private val micVadTail = FloatArray(SileroVad.CHUNK)
    private var micVadTailLen = 0
    private var micSpeech = false // Silero's verdict on the latest microphone chunk
    @Volatile private var switchedToMic = false

    /**
     * Set by [stop]: 녹음 종료 시점에 뒤늦게 원음 폴백([IsolationWatch.lostVoice])이 발동해
     * 말하는 동안 분리 출력으로 변환해 둔 [StreamingWhisper] 조각을 버리고 원음을 통째로 변환해야 함을 뜻한다.
     * 녹음 도중 원음 스트리밍으로 이미 전환([switchedToMic])된 경우는 false(스트리밍 결과 그대로 사용).
     */
    @Volatile var isolationFellBack = false
        private set
    private var rawCaptureOnlyMode = false

    // VoxLock 스트림처럼 가변 길이 출력을 내는 경로에서 512샘플 단위 VAD 잔여분 누적용
    private var vadTail = FloatArray(SileroVad.CHUNK)
    private var vadTailLen = 0

    val isRecording: Boolean get() = recording

    /** The speech of a take the speaker gate refused as a whole, and how close it came. */
    class GateRejection(val samples: ShortArray, val bestSimilarity: Float, val windows: Int)

    /**
     * Set by [stop] when it returned null because the speaker gate matched none of the speech to
     * the enrolled voice. Callers must say so and keep the audio: a silent return to idle looked
     * like the app had simply failed, and the words were gone.
     */
    @Volatile var gateRejection: GateRejection? = null
        private set

    /**
     * How close auto-stop is to ending the take, 0..1: the share of the silence wait already
     * spent since the last speech. 0 while talking, before any speech, or with auto-stop off.
     */
    fun silenceProgress(): Float {
        if (!vadActive || !recording) return 0f
        quietDetector?.let { return it.silenceFraction(totalSamples) }
        speakerGateSession?.let { return it.silenceProgress() }
        micGate?.let { if (isolationWatch?.unheard == true || speechSamples < MIN_SPEECH_SAMPLES) return it.silenceProgress() }
        if (speechSamples < MIN_SPEECH_SAMPLES) return 0f
        return ((totalSamples - lastSpeechSample).toFloat() / hangoverSamples).coerceIn(0f, 1f)
    }

    /**
     * Whether this take will actually auto-stop. False when the setting is off *and* when the
     * Silero model failed to load, which is silent otherwise - the UI used to promise "I'll
     * stop when you pause" either way and then never stop.
     */
    @Volatile var vadActive: Boolean = false
        private set

    /** Samples captured so far in this take, untrimmed. */
    fun rawLength(): Int = pcmLen

    /** A copy of raw samples [from, to) of this take (clamped to what exists). */
    fun rawCopy(from: Int, to: Int): ShortArray = synchronized(pcmLock) {
        val a = from.coerceIn(0, pcmLen)
        val b = to.coerceIn(a, pcmLen)
        pcm.copyOfRange(a, b)
    }

    /** A copy of the microphone's samples [from, to) of a voice-isolated take, atomically following [switchedToMic]. */
    private fun micOrRawCopy(from: Int, to: Int): ShortArray = synchronized(pcmLock) {
        if (switchedToMic) {
            val a = from.coerceIn(0, pcmLen)
            val b = to.coerceIn(a, pcmLen)
            pcm.copyOfRange(a, b)
        } else {
            val a = from.coerceIn(0, micPcmLen)
            val b = to.coerceIn(a, micPcmLen)
            micPcm.copyOfRange(a, b)
        }
    }

    /** [pcmLock] 보호 하에 [pcm] 단일 버퍼에 최대 [MAX_RECORD_SAMPLES]까지 추가한다. */
    private fun appendPcmLocked(buf: ShortArray, n: Int): Int {
        val room = MAX_RECORD_SAMPLES - pcmLen
        if (room <= 0) return 0
        val take = min(n, room)
        if (pcmLen + take > pcm.size) {
            var newSize = max(pcm.size, SAMPLE_RATE * 30)
            while (pcmLen + take > newSize) newSize = min(MAX_RECORD_SAMPLES, newSize * 2)
            pcm = pcm.copyOf(newSize)
        }
        buf.copyInto(pcm, pcmLen, 0, take)
        pcmLen += take
        return take
    }

    private data class GateHandle(
        val slot: VoiceLockManager.ProfileSlot,
        val enrolled: FloatArray,
        val embedder: CampPlusEmbedder,
    )

    /** 등록된 임베딩과 CAM++ 임베더 참조를 획득한다(호출부에서 세션 생성 또는 [VoiceLockManager.releaseEmbedder] 책임). */
    private fun acquireGateHandle(preferredSlot: VoiceLockManager.ProfileSlot): GateHandle? {
        val (resolvedSlot, enrolled) = VoiceLockManager.getEnrolledEmbeddingFor(context, preferredSlot) ?: return null
        val embedder = VoiceLockManager.retainEmbedder(context) ?: return null
        return GateHandle(resolvedSlot, enrolled, embedder)
    }

    /** 획득한 [GateHandle]을 [audio] 위에서 동작하는 [SpeakerGateSession]으로 연결한다. */
    private fun buildGateSession(
        handle: GateHandle,
        vadAutoStop: Boolean,
        label: String,
        audio: (Int, Int) -> ShortArray,
    ): SpeakerGateSession {
        lastVoiceProfileSlot = handle.slot
        return SpeakerGateSession(
            scorer = { start, len -> handle.embedder.scoreSimilarity(handle.enrolled, WavIo.toFloats(audio(start, start + len))) },
            vadAutoStop = vadAutoStop,
            hangoverSamples = hangoverSamples,
            label = label,
            onClose = { VoiceLockManager.releaseEmbedder() },
        )
    }

    /** Recorder thread, voice isolation: keep the microphone's audio, run Silero on it, feed its speaker gate. */
    private fun keepMic(buf: ShortArray, n: Int, vadAutoStop: Boolean, onAutoStop: (() -> Unit)?) {
        val appended = synchronized(pcmLock) {
            val room = MAX_RECORD_SAMPLES - micPcmLen
            if (room <= 0) 0
            else {
                val take = min(n, room)
                if (micPcmLen + take > micPcm.size) {
                    var newSize = max(micPcm.size, SAMPLE_RATE * 30)
                    while (micPcmLen + take > newSize) newSize = min(MAX_RECORD_SAMPLES, newSize * 2)
                    micPcm = micPcm.copyOf(newSize)
                }
                buf.copyInto(micPcm, micPcmLen, 0, take)
                micPcmLen += take
                take
            }
        }
        if (appended <= 0) return
        val v = micVad ?: return
        val gate = micGate
        var off = 0
        while (off < appended) {
            val take = min(SileroVad.CHUNK - micVadTailLen, appended - off)
            for (i in 0 until take) micVadTail[micVadTailLen + i] = buf[off + i] / 32768f
            micVadTailLen += take
            off += take
            if (micVadTailLen == SileroVad.CHUNK) {
                micVadTailLen = 0
                val prob = try { v.process(micVadTail) } catch (_: Exception) { 0f }
                micSpeech = prob >= SPEECH_START_PROB
                synchronized(pcmLock) {
                    if (micSpeechFlagLen == micSpeechFlagBuf.size) {
                        micSpeechFlagBuf = micSpeechFlagBuf.copyOf(max(2048, micSpeechFlagLen * 2))
                    }
                    micSpeechFlagBuf[micSpeechFlagLen++] = prob >= SPEECH_END_PROB
                }
                // VoxLock이 정상 음성을 통과시키는 동안에는 분리 출력 VAD가 hangover 기준으로 자동 중지한다.
                // 원음 micGate는 분리 출력이 무음(unheard 또는 시작 직후 미감지)일 때만 자동 중지를 대신한다
                // (2026-12-03 로그: 원음 CAM++가 1/40만 통과해 0.7초 쉼에 문장 중간이 끊김).
                val allowMicAutoStop = vadAutoStop && (isolationWatch?.unheard == true || speechSamples < MIN_SPEECH_SAMPLES)
                if (gate != null && gate.onVadFrame(prob, micPcmLen - (appended - off), allowAutoStop = allowMicAutoStop) && !autoStopFired && allowMicAutoStop) {
                    autoStopFired = true
                    onAutoStop?.let { cb -> mainHandler.post { cb() } }
                }
            }
        }
    }

    internal data class GatedSlice(val samples: ShortArray, val generation: Int)

    /**
     * [StreamingWhisper]용: [pcmLock] 아래서 현재 세대·PCM 조각·활성 게이트를 원자적으로 스냅샷한 뒤
     * 확정된 비타겟 세그먼트를 0으로 마스킹해 반환한다.
     * VoxLock 출력은 초기 PAD 반사 패딩이 제거되어 원음 인덱스 0에 정렬되므로, 실제 복사된
     * `[actualFrom, actualTo)` 범위를 그대로 전달해 버퍼 지연·클램핑에 따른 인덱스 어긋남을 막는다.
     */
    internal fun gatedCopySnapshot(from: Int, to: Int): GatedSlice {
        val raw: ShortArray
        val gate: SpeakerGateSession?
        val actualFrom: Int
        val actualTo: Int
        val gen: Int
        synchronized(pcmLock) {
            gen = streamGeneration
            actualFrom = from.coerceIn(0, pcmLen)
            actualTo = to.coerceIn(actualFrom, pcmLen)
            raw = pcm.copyOfRange(actualFrom, actualTo)
            gate = speakerGateSession ?: micGate
        }
        val masked = gate?.maskStreamingChunkInPlace(actualFrom, actualTo, raw) ?: raw
        return GatedSlice(masked, gen)
    }

    /** [StreamingWhisper]용: 화자 게이트가 켜져 있으면 확정된 비타겟 세그먼트를 0으로 마스킹해 반환한다. */
    fun gatedCopy(from: Int, to: Int): ShortArray = gatedCopySnapshot(from, to).samples

    /** [StreamingWhisper]가 [stop] 이후에도 잔여 조각을 읽고 정리할 수 있도록 스트리밍 소비자 연결을 표시한다. */
    internal fun attachStreaming() {
        streamingAttached = true
    }

    /** [StreamingWhisper] 종료/취소 후 녹음 중이 아니면 잔여 PCM·플래그 버퍼를 즉시 해제한다. */
    internal fun releaseStreamingBuffers() {
        streamingAttached = false
        synchronized(pcmLock) {
            if (recording) return
            releaseBuffersLocked(keepPcm = false)
        }
    }

    /** [pcmLock] 보호 하에 대형 오디오·플래그 버퍼를 빈 배열로 축소한다. */
    private fun releaseBuffersLocked(keepPcm: Boolean) {
        micPcm = ShortArray(0)
        micPcmLen = 0
        micSpeechFlagBuf = BooleanArray(0)
        micSpeechFlagLen = 0
        if (!keepPcm) {
            pcm = ShortArray(0)
            pcmLen = 0
            speechFlagBuf = BooleanArray(0)
            speechFlagLen = 0
        }
    }

    /** [StreamingWhisper]가 VAD 플래그를 쓸 수 있는지 복사 없이 확인한다. */
    internal fun hasSpeechFlags(): Boolean = keepSpeechFlags

    internal class SpeechFlagDelta(
        val baseChunk: Int,
        val totalChunks: Int,
        val flags: BooleanArray,
        val generation: Int,
    )

    /** [StreamingWhisper] 증분 스캔용: [fromChunk] 이후의 Silero 청크 판정만 잘라 반환한다. */
    internal fun speechFlagsSince(fromChunk: Int): SpeechFlagDelta? = synchronized(pcmLock) {
        if (!keepSpeechFlags) return null
        val start = fromChunk.coerceIn(0, speechFlagLen)
        val slice = if (start >= speechFlagLen) BooleanArray(0) else speechFlagBuf.copyOfRange(start, speechFlagLen)
        SpeechFlagDelta(start, speechFlagLen, slice, streamGeneration)
    }

    /** [fromSample, toSample) 구간 내 Silero 말소리 청크 수를 배열 복사 없이 바로 센다. */
    internal fun countSpeechChunksInRange(fromSample: Int, toSample: Int): Int? = synchronized(pcmLock) {
        if (!keepSpeechFlags) return null
        if (toSample <= fromSample || toSample <= 0) return 0
        val a = (fromSample / SileroVad.CHUNK).coerceIn(0, speechFlagLen)
        val b = min(speechFlagLen, (toSample - 1) / SileroVad.CHUNK + 1)
        var count = 0
        for (i in a until b) {
            if (speechFlagBuf[i]) count++
        }
        count
    }

    /**
     * Silero's verdict on each 512-sample chunk of a spoken take, in order from sample 0 (of the
     * isolated audio when voice isolation is on), or null in quiet mode, enrollment or without
     * the VAD model. [StreamingWhisper] falls back on these where loudness finds no pause: in a
     * moving car a take was never cut (100s in one piece, phone log 2026-11-24).
     */
    fun speechFlags(): BooleanArray? = synchronized(pcmLock) {
        if (!keepSpeechFlags) null else speechFlagBuf.copyOf(speechFlagLen)
    }

    private fun noteSpeechFlag(prob: Float) {
        if (!keepSpeechFlags) return
        synchronized(pcmLock) {
            if (speechFlagLen == speechFlagBuf.size) {
                speechFlagBuf = speechFlagBuf.copyOf(max(2048, speechFlagLen * 2))
            }
            speechFlagBuf[speechFlagLen++] = prob >= SPEECH_END_PROB
        }
    }

    /**
     * 화자 게이트 폴백 없이 음성 분리만 켜진 상태에서 목소리가 넘어오지 않을 때 true.
     * 화자 게이트([micGate])가 있으면 원음+게이트로 자동 전환되므로 불안한 "No voice" 경고를 띄우지 않는다.
     */
    val voiceUnheard: Boolean get() = recording && !switchedToMic && micGate == null && isolationWatch?.unheard == true

    /** Current peak amplitude (0..32767) for waveform visualization. */
    fun amplitude(): Int = lastPeak

    /**
     * Start capturing. If [vadAutoStop] and the Silero model loads, [onAutoStop] is
     * invoked (on the main thread) once the speaker has paused, and silence is
     * trimmed from the result.
     *
     * [quiet] (Quiet mode, for whispering): Silero is not used at all. Auto-stop goes by
     * loudness over the room ([QuietSpeechDetector]) and nothing is trimmed, so whispered
     * words at either end are kept.
     *
     * [micContext] (API 31+): open the microphone through this context instead of the app's own.
     * [SoksakRecognitionService] passes one attributed to the app it records for.
     */
    @SuppressLint("MissingPermission")
    fun start(
        vadAutoStop: Boolean = false,
        hangoverSeconds: Double = DEFAULT_HANGOVER_S,
        quiet: Boolean = false,
        speakerGate: Boolean = false,
        voiceIsolation: Boolean = false,
        rawCaptureOnly: Boolean = false,
        onAutoStop: (() -> Unit)? = null,
        audioFocusMode: String = AUDIO_FOCUS_OFF,
        preferExternalMic: Boolean = false,
        preferBuiltinMic: Boolean = false,
        excludedExternalMics: Set<String> = emptySet(),
        onSilenced: (() -> Unit)? = null,
        micContext: Context? = null,
    ) {
        synchronized(lifecycleLock) {
            if (recording || starting) return
            starting = true
            cancelDuringStart = false
        }
        fun isCancelledDuringStart(): Boolean = synchronized(lifecycleLock) { cancelDuringStart }
        streamingAttached = false
        hangoverSamples = (hangoverSeconds.coerceIn(0.5, 10.0) * SAMPLE_RATE).toInt()
        synchronized(pcmLock) {
            pcmLen = 0
            speechFlagLen = 0
            micPcm = ShortArray(0)
            micPcmLen = 0
            micSpeechFlagBuf = BooleanArray(0)
            micSpeechFlagLen = 0
            switchedToMic = false
            streamGeneration = 0
        }
        keepSpeechFlags = false
        lastPeak = 0
        micDeliveredNonZero = false
        isClientSilenced = false
        silencedCallbackFired = false
        activeSessionId = 0
        lastRoutedDevice = ""
        lastRoutedExternal = false
        lastVoiceProfileSlot = null
        lastClippedRatio = 0f
        startedAtMs = 0L
        totalSamples = 0
        speechStarted = false
        firstSpeechSample = 0
        lastSpeechSample = 0
        autoStopFired = false
        micSq = 0.0; micPeak = 0; micN = 0; micClipped = 0; isoSq = 0.0; isoPeak = 0; isoN = 0
        voxMaxMs = 0
        speechSamples = 0
        vadTailLen = 0
        rawCaptureOnlyMode = rawCaptureOnly
        gateRejection = null
        isolationFellBack = false
        micVadTailLen = 0
        micSpeech = false

        val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val extSession = if (preferExternalMic) {
            prepareExternalMicSession(context, audioManager, excludedExternalMics).also { session ->
                synchronized(platformLock) {
                    communicationDeviceSet = session.btCommActive
                    previousAudioMode = session.previousAudioMode
                    legacyScoStarted = session.legacyScoStarted
                }
            }
        } else {
            ExternalMicSession(null, false, null)
        }
        if (isCancelledDuringStart()) {
            cleanupStartFailure()
            return
        }
        val audioSource = audioSourceForExternalDevice(extSession.device?.type, extSession.btCommActive)

        val frame = SileroVad.CHUNK // 512 samples; small reads → responsive VAD
        // 2초(64KB) 링 버퍼를 확보해 ONNX 추론 중 커널 오디오 버퍼 오버런을 막는다.
        val minBuf = max(
            AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT),
            max(frame * 8, SAMPLE_RATE * 2 * 2),
        )
        val rec = try {
            if (micContext != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // 다른 앱 대신 여는 마이크([SoksakRecognitionService]): 그 앱에 귀속된 컨텍스트로 열어야
                // 시스템이 마이크 사용을 부른 앱의 것으로 기록하고 그 앱의 권한을 확인한다.
                AudioRecord.Builder()
                    .setContext(micContext)
                    .setAudioSource(audioSource)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build(),
                    )
                    .setBufferSizeInBytes(minBuf)
                    .build()
            } else {
                AudioRecord(
                    audioSource,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf,
                )
            }
        } catch (t: Throwable) {
            cleanupStartFailure()
            throw t
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            cleanupStartFailure(rec)
            throw IllegalStateException("Couldn't initialize the microphone.")
        }

        // Android 10+: 사용자 정면 방향 지향성 힌트를 best-effort 적용 (속삭임·외부 마이크 제외).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !quiet && !rawCaptureOnly && extSession.device == null) {
            runCatching {
                rec.setPreferredMicrophoneDirection(MicrophoneDirection.MIC_DIRECTION_TOWARDS_USER)
                rec.setPreferredMicrophoneFieldDimension(0.7f)
            }.onFailure {
                Log.d("AudioRecorder", "microphone direction not applied: ${it.message}")
            }
        }

        val sessionId = rec.audioSessionId
        activeSessionId = sessionId

        try {
            requestAudioFocus(audioManager, audioFocusMode)
            if (preferExternalMic) {
                applyPreferredDevice(rec, extSession.device)
            } else if (preferBuiltinMic) {
                applyPreferredDevice(rec, findBuiltinInput(audioManager))
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                registerSilenceCallback(audioManager, sessionId, onSilenced)
            }

            rec.startRecording()
            if (isCancelledDuringStart()) {
                cleanupStartFailure(rec)
                return
            }
            synchronized(lifecycleLock) {
                record = rec
                recording = true
            }

            // 시작 직후 이미 타 앱에 의해 무음화되어 있는 상태인지 1회 확인한다.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && audioManager != null) {
                val activeConfigs = runCatching { audioManager.activeRecordingConfigurations }.getOrNull()
                if (activeConfigs != null) {
                    checkSilencedConfigs(activeConfigs, sessionId, onSilenced)
                }
            }
            val initialRouted = awaitRoutedDevice(rec, expectExternal = preferExternalMic && extSession.device != null)
            if (initialRouted != null) {
                lastRoutedDevice = formatDevice(initialRouted)
                lastRoutedExternal = isExternalInputDevice(initialRouted)
            }
            // 실제 라우팅된 입력 장치(미확정 시 선호 지정한 외부 장치)에 따라 내장/외부 Voice Lock 슬롯을 자동 선택한다.
            val slotDevice = initialRouted ?: extSession.device
            val preferredSlot = profileSlotForType(slotDevice?.type)

            // rawCaptureOnly (voice enrollment) may still ask for the silence auto-stop; the audio is
            // returned untrimmed either way.
            val useVad = vadAutoStop && !quiet
            val isolating = voiceIsolation && !quiet && !rawCaptureOnly
            // A spoken take runs Silero even with auto-stop off, for [speechFlags].
            vad = if (useVad || (!quiet && !rawCaptureOnly)) {
                SileroVad.retainShared(context)?.also {
                    synchronized(lifecycleLock) { holdsSharedVad = true }
                    it.reset()
                }
            } else null
            quietDetector = if (vadAutoStop && quiet && !rawCaptureOnly) {
                QuietSpeechDetector(hangoverSamples, MIN_SPEECH_SAMPLES)
            } else null

            val needGate = speakerGate && !quiet && !rawCaptureOnly
            val aux = loadAuxModelsInParallel(
                isolating = isolating,
                hasMainVad = vad != null,
                needGate = needGate,
                isCancelled = { isCancelledDuringStart() },
                openVoxLock = { VoiceLockManager.openVoxLockStream(context, preferredSlot) },
                closeVoxLock = { it.close() },
                openSecondVad = { retainSecondVad(context) },
                releaseSecondVad = { releaseSecondVad() },
                openGateHandle = { acquireGateHandle(preferredSlot) },
                releaseGateHandle = { VoiceLockManager.releaseEmbedder() },
            )
            if (isCancelledDuringStart()) {
                aux.voxStream?.let { runCatching { it.close() } }
                aux.secondVad?.let { releaseSecondVad() }
                aux.gate?.let { VoiceLockManager.releaseEmbedder() }
                cleanupStartFailure(rec)
                return
            }
            voxLockStream = aux.voxStream
            keepSpeechFlags = vad != null && !quiet && !rawCaptureOnly
            val watching = voxLockStream != null && vad != null
            isolationWatch = if (watching) IsolationWatch() else null
            micSound = if (watching) QuietSpeechDetector(Int.MAX_VALUE, Int.MAX_VALUE) else null
            levelSteps.clear()
            stepMicSq = 0.0; stepMicN = 0; stepIsoSq = 0.0; stepIsoN = 0

            // 일반 모드에서는 원음에 직접 speakerGateSession을 돌린다.
            // 내 목소리만(VoxLock) 모드에서는 분리 출력의 음색 변형으로 CAM++ 점수가 흔들리지 않도록
            // 원음 쪽 micGate 하나만 열어 2차 마스킹·자동 중지·원음 자동 전환을 모두 담당한다.
            speakerGateSession = if (needGate && voxLockStream == null && vad != null) {
                aux.gate?.let { buildGateSession(it, vadAutoStop, "mic") { start, end -> rawCopy(start, end) } }
            } else null
            micVad = if (watching) {
                aux.secondVad?.also {
                    synchronized(lifecycleLock) { holdsSecondVad = true }
                    it.reset()
                }
            } else null
            micGate = if (needGate && micVad != null) {
                aux.gate?.let {
                    buildGateSession(it, vadAutoStop = vadAutoStop, label = "mic-gate") { start, end ->
                        micOrRawCopy(start, end)
                    }
                }
            } else null

            vadActive = (vad != null && vadAutoStop) || quietDetector != null

            if (initialRouted != null) {
                Log.i(
                    "AudioRecorder",
                    "routedDevice=$lastRoutedDevice preferExternal=$preferExternalMic focus=$audioFocusMode voiceSlot=${lastVoiceProfileSlot?.id ?: preferredSlot.id}",
                )
            }

            // 모델·게이트 초기화 완료 직후 시작 시각을 찍어야 SILENT_PROBE_MS(700ms)가 로드 시간에 잠식되지 않는다.
            startedAtMs = android.os.SystemClock.elapsedRealtime()

            if (isCancelledDuringStart()) {
                cleanupStartFailure(rec)
                return
            }

            worker = Thread({
                applyCaptureThreadPriority()
                val buf = ShortArray(frame)
                val voxFloatBuf = FloatArray(frame)
                var vadInst = vad
                val quietInst = quietDetector
                var vox = voxLockStream
                var gate = speakerGateSession
                var readError = false
                while (recording) {
                    val n = rec.read(buf, 0, frame)
                    if (n < 0) {
                        Log.w("AudioRecorder", "AudioRecord.read failed ($n); stopping capture")
                        readError = true
                        break
                    }
                    if (n == 0) {
                        try {
                            Thread.sleep(10)
                        } catch (_: InterruptedException) {
                            break
                        }
                        continue
                    }

                    if (lastRoutedDevice.isEmpty()) {
                        val dev = runCatching { rec.routedDevice }.getOrNull()
                        lastRoutedDevice = formatDevice(dev)
                        lastRoutedExternal = isExternalInputDevice(dev)
                        Log.i(
                            "AudioRecorder",
                            "routedDevice=$lastRoutedDevice preferExternal=$preferExternalMic focus=$audioFocusMode voiceSlot=${lastVoiceProfileSlot?.id ?: preferredSlot.id}",
                        )
                    }

                    // 512샘플을 단일 순회로 훑어 무음 감지·제곱합·피크·클리핑을 한 번에 계산한다.
                    var framePeak = 0
                    var frameSq = 0.0
                    var nonZero = micDeliveredNonZero
                    for (i in 0 until n) {
                        val v = buf[i].toInt()
                        if (!nonZero && v != 0) nonZero = true
                        val av = abs(v)
                        if (av > framePeak) framePeak = av
                        if (av >= 32700) micClipped++
                        val vd = v.toDouble()
                        frameSq += vd * vd
                    }
                    if (nonZero && !micDeliveredNonZero) micDeliveredNonZero = true
                    micSq += frameSq
                    if (framePeak > micPeak) micPeak = framePeak
                    micN += n
                    lastClippedRatio = if (micN > 0) (micClipped.toDouble() / micN).toFloat() else 0f

                    if (vox != null) {
                        val watch = isolationWatch
                        if (watch != null) keepMic(buf, n, vadAutoStop, onAutoStop)
                        micSound?.let { d ->
                            d.feedPcm(buf, n, micN.toInt())
                            // Loudness over the room, or Silero on the microphone: in road noise the
                            // voice may not clear the room's floor by the detector's margin.
                            watch?.mic(d.lastFrameSpeech || micSpeech, n)
                        }
                        // VoxLock이 내 목소리를 지워 unheard가 누적됐거나, 말하는 도중 분리 출력만 무음
                        // (단발 파편 누출 포함)이 됐는데 원음 CAM++는 내 목소리가 계속 이어지고 있음을 확인한 경우
                        // (2026-11-28, 2026-12-10 로그), 종료를 기다리지 않고 즉시 원음 + 화자 게이트로 전환한다.
                        val mGate = micGate
                        val isoSilenceSamples = max(
                            (totalSamples - lastSpeechSample).toLong(),
                            watch?.silentSamples ?: 0L,
                        )
                        val targetActiveNow = mGate?.isTargetActiveNow(micPcmLen) == true
                        val isoDroppedMidSpeech = speechStarted &&
                            isoSilenceSamples >= midSpeechSwitchSamples(hangoverSamples) &&
                            targetActiveNow
                        if (watch != null && mGate != null &&
                            shouldSwitchIsolationToMic(
                                speechStarted = speechStarted,
                                isoSilenceSamples = isoSilenceSamples,
                                hangoverSamples = hangoverSamples,
                                targetActiveNow = targetActiveNow,
                                unheardSeconds = watch.unheardSeconds,
                                hasTargetVoice = mGate.hasTargetVoice(),
                            )
                        ) {
                            vox.close()
                            voxLockStream = null
                            vox = null
                            val switchedLen: Int
                            synchronized(pcmLock) {
                                pcm = micPcm.copyOf(max(micPcmLen, SAMPLE_RATE * 30))
                                pcmLen = micPcmLen
                                speechFlagBuf = micSpeechFlagBuf.copyOf(max(micSpeechFlagLen, 2048))
                                speechFlagLen = micSpeechFlagLen
                                // 원음으로 전환된 뒤에는 별도 micPcm 이중 버퍼를 즉시 해제한다.
                                micPcm = ShortArray(0)
                                micPcmLen = 0
                                micSpeechFlagBuf = BooleanArray(0)
                                micSpeechFlagLen = 0
                                speakerGateSession = mGate
                                micGate = null
                                switchedToMic = true
                                streamGeneration++
                                switchedLen = pcmLen
                            }
                            totalSamples = switchedLen
                            vadInst = micVad
                            vad = micVad
                            micVad = null
                            micVadTail.copyInto(vadTail)
                            vadTailLen = micVadTailLen
                            gate = mGate
                            lastPeak = framePeak
                            val switchReason = if (isoDroppedMidSpeech) "mid-speech drop" else "unheard"
                            Log.i("AudioRecorder", "isolation switched to microphone + speaker gate at %.1fs (%s; %s)".format(
                                switchedLen / SAMPLE_RATE.toDouble(), switchReason, watch.summary()))
                            continue
                        }
                        stepMicSq += frameSq
                        stepMicN += n
                        for (i in 0 until n) voxFloatBuf[i] = buf[i] / 32768f
                        val t0 = android.os.SystemClock.elapsedRealtime()
                        val isolated = vox.pushSlice(voxFloatBuf, n)
                        voxMaxMs = max(voxMaxMs, android.os.SystemClock.elapsedRealtime() - t0)
                        if (isolated.isNotEmpty()) {
                            val isoPcm = ShortArray(isolated.size)
                            var chunkSq = 0.0
                            var chunkPeak = 0
                            for (i in isolated.indices) {
                                val s = (isolated[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                                isoPcm[i] = s
                                val sv = s.toInt()
                                val av = abs(sv)
                                if (av > chunkPeak) chunkPeak = av
                                val sd = sv.toDouble()
                                chunkSq += sd * sd
                            }
                            isoSq += chunkSq
                            if (chunkPeak > isoPeak) isoPeak = chunkPeak
                            isoN += isoPcm.size
                            stepIsoSq += chunkSq
                            stepIsoN += isoPcm.size
                            if (stepMicN >= 5 * SAMPLE_RATE && levelSteps.size < 60) {
                                fun db(sq: Double, n: Int) = if (n == 0) -99 else (10 * kotlin.math.log10(maxOf(sq / n, 1e-3) / (32768.0 * 32768.0))).toInt()
                                levelSteps.add("${db(stepMicSq, stepMicN)}/${db(stepIsoSq, stepIsoN)}")
                                stepMicSq = 0.0; stepMicN = 0; stepIsoSq = 0.0; stepIsoN = 0
                            }
                            emitProcessedChunk(
                                isoPcm,
                                isoPcm.size,
                                vadInst,
                                quietInst = null,
                                gate = null,
                                vadAutoStop = vadAutoStop,
                                onAutoStop = onAutoStop,
                                precomputedPeak = chunkPeak,
                            )
                        }
                    } else {
                        emitProcessedChunk(
                            buf,
                            n,
                            vadInst,
                            quietInst,
                            gate,
                            vadAutoStop,
                            onAutoStop,
                            precomputedPeak = framePeak,
                        )
                    }
                }
                if (readError && recording) {
                    // 블루투스 기기 해제·오디오 라우트 파괴 시 통신 모드와 오디오 포커스를 즉시 반납한다.
                    recording = false
                    cleanupAudioPlatform()
                    if (!autoStopFired) {
                        autoStopFired = true
                        onAutoStop?.let { cb -> mainHandler.post { cb() } }
                    }
                }
            }, "AudioRecorder-capture").also {
                synchronized(lifecycleLock) { starting = false }
                it.start()
            }
        } catch (t: Throwable) {
            runCatching { rec.stop() }
            cleanupStartFailure(rec)
            throw t
        }
    }

    /** [start]에서 획득한 공용/보조 Silero VAD 참조를 중복 없이 반납한다. */
    private fun releaseVadHandles() {
        var releaseShared = false
        var releaseSecond = false
        synchronized(lifecycleLock) {
            if (holdsSharedVad) {
                holdsSharedVad = false
                releaseShared = true
            }
            if (holdsSecondVad) {
                holdsSecondVad = false
                releaseSecond = true
            }
        }
        vad = null
        micVad = null
        if (releaseShared) SileroVad.releaseShared()
        if (releaseSecond) releaseSecondVad()
    }

    private fun cleanupStartFailure(rec: AudioRecord? = null) {
        synchronized(lifecycleLock) {
            starting = false
            cancelDuringStart = false
            recording = false
            record = null
            worker = null
        }
        vadActive = false
        streamingAttached = false
        if (rec != null) {
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }
        cleanupAudioPlatform()
        voxLockStream?.let { runCatching { it.close() } }
        voxLockStream = null
        val sGate: SpeakerGateSession?
        val mGate: SpeakerGateSession?
        synchronized(pcmLock) {
            sGate = speakerGateSession
            speakerGateSession = null
            mGate = micGate
            micGate = null
            releaseBuffersLocked(keepPcm = false)
        }
        sGate?.discard()
        mGate?.discard()
        releaseVadHandles()
        quietDetector = null
        isolationWatch = null
        micSound = null
    }

    private fun emitProcessedChunk(
        buf: ShortArray,
        n: Int,
        vadInst: SileroVad?,
        quietInst: QuietSpeechDetector?,
        gate: SpeakerGateSession?,
        vadAutoStop: Boolean,
        onAutoStop: (() -> Unit)?,
        precomputedPeak: Int = -1,
    ) {
        lastPeak = if (precomputedPeak >= 0) {
            precomputedPeak
        } else {
            var peak = 0
            for (i in 0 until n) {
                val a = abs(buf[i].toInt())
                if (a > peak) peak = a
            }
            peak
        }
        var capped = false
        val appended = synchronized(pcmLock) {
            val added = appendPcmLocked(buf, n)
            if (pcmLen >= MAX_RECORD_SAMPLES) capped = true
            added
        }
        if (appended > 0) {
            totalSamples += appended
        }
        if (capped) {
            if (!autoStopFired) {
                autoStopFired = true
                Log.w("AudioRecorder", "reached max recording length (${MAX_RECORD_SAMPLES / SAMPLE_RATE}s); stopping")
                onAutoStop?.let { cb -> mainHandler.post { cb() } }
            }
            recording = false
            if (appended <= 0) return
        }

        if (quietInst != null && !autoStopFired) {
            if (quietInst.feedPcm(buf, appended, totalSamples)) {
                autoStopFired = true
                onAutoStop?.let { cb -> mainHandler.post { cb() } }
            }
        }
        if (vadInst != null) {
            var off = 0
            if (vadTailLen == 0 && appended == SileroVad.CHUNK) {
                // 일반 경로에서도 매 프레임 FloatArray(512)를 할당하지 않고 vadTail을 재사용한다.
                for (i in 0 until SileroVad.CHUNK) {
                    vadTail[i] = buf[i] / 32768f
                }
                val prob = try { vadInst.process(vadTail) } catch (_: Exception) { 0f }
                handleVadProb(prob, totalSamples, gate, vadAutoStop, onAutoStop)
            } else {
                while (off < appended) {
                    val take = min(SileroVad.CHUNK - vadTailLen, appended - off)
                    for (i in 0 until take) {
                        vadTail[vadTailLen + i] = buf[off + i] / 32768f
                    }
                    vadTailLen += take
                    off += take
                    if (vadTailLen == SileroVad.CHUNK) {
                        vadTailLen = 0
                        val chunkEnd = totalSamples - (appended - off)
                        val prob = try { vadInst.process(vadTail) } catch (_: Exception) { 0f }
                        handleVadProb(prob, chunkEnd, gate, vadAutoStop, onAutoStop)
                    }
                }
            }
        }
    }

    private fun handleVadProb(
        prob: Float,
        endSample: Int,
        gate: SpeakerGateSession?,
        vadAutoStop: Boolean,
        onAutoStop: (() -> Unit)?,
    ) {
        noteSpeechFlag(prob)
        isolationWatch?.isolated(prob >= SPEECH_END_PROB)
        if (gate != null) {
            if (gate.onVadFrame(prob, endSample) && !autoStopFired && vadAutoStop) {
                autoStopFired = true
                onAutoStop?.let { cb -> mainHandler.post { cb() } }
            }
            return
        }
        if (vadAutoStop) updateVad(prob, endSample, onAutoStop)
    }

    /** Speech-end detection: fire [onAutoStop] once the speaker pauses. */
    private fun updateVad(prob: Float, endSample: Int, onAutoStop: (() -> Unit)?) {
        if (prob >= SPEECH_START_PROB) {
            if (!speechStarted) {
                speechStarted = true
                firstSpeechSample = max(0, endSample - SileroVad.CHUNK - PRE_PAD_SAMPLES)
            }
            lastSpeechSample = endSample
            speechSamples += SileroVad.CHUNK
        }
        // speechSamples, not speechStarted: a single stray frame over the threshold must not be
        // enough to arm the auto-stop. Trimming still keys off speechStarted, so a short blip
        // that never arms this can't lose the audio around it either.
        if (speechSamples >= MIN_SPEECH_SAMPLES && !autoStopFired && prob < SPEECH_END_PROB) {
            if (endSample - lastSpeechSample >= hangoverSamples) {
                // 내 목소리만 모드에서 VoxLock이 말 도중 내 목소리를 지워 분리 출력만 무음이 됐는데
                // 원음 게이트에서는 본인 목소리가 계속 이어지고 있다면 여기서 녹음을 끊지 않는다.
                if (micGate?.isTargetActiveNow(micPcmLen) == true) return
                autoStopFired = true
                onAutoStop?.let { cb -> mainHandler.post { cb() } }
            }
        }
    }

    /** Stop and return all captured samples (null if nothing usable was recorded). */
    fun stop(): ShortArray? {
        val r: AudioRecord?
        val w: Thread?
        synchronized(lifecycleLock) {
            if (starting) cancelDuringStart = true
            if (!recording && record == null && worker == null) {
                cleanupAudioPlatform()
                return null
            }
            recording = false
            r = record
            record = null
            w = worker
            worker = null
        }
        // 블로킹 rec.read()를 먼저 깨운 뒤 워커가 완전히 빠져나갈 때까지 기다려야 release()/vox.flush()와 경합하지 않는다.
        if (r != null) {
            try { r.stop() } catch (_: Exception) {}
        }
        if (w != null && w !== Thread.currentThread()) {
            try { w.join(2000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
        if (r != null) {
            try { r.release() } catch (_: Exception) {}
        }
        cleanupAudioPlatform()
        // Why a whispered take did or did not end by itself, readable from a copied debug log.
        quietDetector?.let {
            Log.i("AudioRecorder", "quiet take: %.1fs ended=%s wait=%.1fs %s".format(
                totalSamples / SAMPLE_RATE.toDouble(), if (autoStopFired) "auto" else "tap",
                hangoverSamples / SAMPLE_RATE.toDouble(), it.summary(totalSamples)))
        }

        // A spoken take that ended by itself mid-sentence: which rule ended it (2026-11-25). The
        // plain rule counts from the last frame Silero was sure of; the gate from the last window
        // it took for the enrolled voice.
        if (quietDetector == null && vadActive) {
            val gate = speakerGateSession ?: micGate
            Log.i("AudioRecorder", "spoken take: %.1fs ended=%s wait=%.1fs %s".format(
                totalSamples / SAMPLE_RATE.toDouble(), if (autoStopFired) "auto" else "tap",
                hangoverSamples / SAMPLE_RATE.toDouble(),
                gate?.summary() ?: "no gate; %.1fs since sure speech".format((totalSamples - lastSpeechSample) / SAMPLE_RATE.toDouble())))
        }

        // Was the microphone itself quiet, or did voice isolation take the voice out? Speaking
        // with a flat waveform and nothing recognized looks the same from outside (2026-11-23).
        var micRmsDb = -99
        var micPeakDb = -99
        var isoRmsDb = -99
        var isoPeakDb = -99
        if (micN > 0) {
            lastClippedRatio = (micClipped.toDouble() / micN).toFloat()
            fun db(sq: Double, n: Long) = if (n == 0L) -99 else (10 * kotlin.math.log10(maxOf(sq / n, 1e-3) / (32768.0 * 32768.0))).toInt()
            fun peakDb(p: Int) = (20 * kotlin.math.log10(maxOf(p, 1) / 32768.0)).toInt()
            micRmsDb = db(micSq, micN)
            micPeakDb = peakDb(micPeak)
            isoRmsDb = db(isoSq, isoN)
            isoPeakDb = peakDb(isoPeak)
            val isoNote = when {
                voxLockStream != null -> " isolated rms=${isoRmsDb}dB peak=${isoPeakDb}dB, slowest isolation run ${voxMaxMs}ms, clock %.1fs".format((android.os.SystemClock.elapsedRealtime() - startedAtMs) / 1000.0)
                switchedToMic -> " switched-to-mic (before switch: isolated rms=${isoRmsDb}dB peak=${isoPeakDb}dB, slowest ${voxMaxMs}ms), clock %.1fs".format((android.os.SystemClock.elapsedRealtime() - startedAtMs) / 1000.0)
                else -> ""
            }
            Log.i(
                "AudioRecorder",
                "take level: %.1fs mic rms=%ddB peak=%ddB clipped=%.1f%%".format(
                    micN / SAMPLE_RATE.toDouble(),
                    micRmsDb,
                    micPeakDb,
                    lastClippedRatio * 100f,
                ) + isoNote,
            )
        }

        isolationWatch?.let {
            Log.i("AudioRecorder", "isolation: %s; mic/isolated dB per 5s: %s".format(it.summary(), levelSteps.joinToString(" ")))
        }
        val vox = voxLockStream
        voxLockStream = null
        if (vox != null) {
            val flushed = runCatching { vox.flush() }.getOrDefault(FloatArray(0))
            if (flushed.isNotEmpty()) {
                val tailPcm = floatsToPcm16(flushed)
                val appended = synchronized(pcmLock) { appendPcmLocked(tailPcm, tailPcm.size) }
                totalSamples += appended
                // 남은 tail에 대해서도 VAD 끝점 보정
                vad?.let { vadInst ->
                    var off = 0
                    while (off < appended) {
                        val take = min(SileroVad.CHUNK - vadTailLen, appended - off)
                        for (i in 0 until take) vadTail[vadTailLen + i] = tailPcm[off + i] / 32768f
                        vadTailLen += take
                        off += take
                        if (vadTailLen == SileroVad.CHUNK) {
                            vadTailLen = 0
                            val prob = try { vadInst.process(vadTail) } catch (_: Exception) { 0f }
                            noteSpeechFlag(prob)
                            val chunkEnd = totalSamples - (appended - off)
                            speakerGateSession?.onVadFrame(prob, chunkEnd)
                            // Only a take that trims by auto-stop: with it off, speech first
                            // seen here would trim the take down to this tail.
                            if (vadActive && prob >= SPEECH_START_PROB) {
                                if (!speechStarted) {
                                    speechStarted = true
                                    firstSpeechSample = max(0, chunkEnd - SileroVad.CHUNK - PRE_PAD_SAMPLES)
                                }
                                lastSpeechSample = chunkEnd
                                speechSamples += SileroVad.CHUNK
                            }
                        }
                    }
                }
            } else {
                vox.close()
            }
        }

        releaseVadHandles()

        val full: ShortArray
        val gate: SpeakerGateSession?
        val mGate: SpeakerGateSession?
        val watch = isolationWatch
        val lostVoice = !switchedToMic && watch?.lostVoice() == true
        val overAttenuated = !switchedToMic && !lostVoice && watch != null && isoN > 0 && isOverAttenuatedIsolation(
            micRmsDb = micRmsDb,
            isoRmsDb = isoRmsDb,
            micPeakDb = micPeakDb,
            isoPeakDb = isoPeakDb,
            micSoundSeconds = watch.micSoundSeconds,
            isolatedSpeechSeconds = watch.isolatedSpeechSeconds,
            hasTargetVoice = micGate?.hasTargetVoice() == true,
        )
        val needMicFallback = lostVoice || overAttenuated
        val micFallback: ShortArray?
        synchronized(pcmLock) {
            full = pcm.copyOf(pcmLen)
            gate = speakerGateSession
            speakerGateSession = null
            mGate = micGate
            micGate = null
            micFallback = if (needMicFallback) micPcm.copyOf(micPcmLen) else null
            // micPcm은 종료 이후 다시 읽지 않으므로 즉시 해제하고, 스트리밍 소비자가 없으면 pcm도 바로 비운다.
            releaseBuffersLocked(keepPcm = streamingAttached && !rawCaptureOnlyMode)
        }
        val total = full.size

        // 녹음 중 원음 전환이 안 일어났더라도 종료 시점에 목소리를 잃었거나 과감쇠로 판정되면 원음+게이트로 폴백한다.
        if (needMicFallback) {
            val mic = micFallback ?: ShortArray(0)
            if (mGate == null) {
                Log.i("AudioRecorder", "isolation lost the voice; no speaker gate, so the isolated audio stays")
            } else if (mic.size >= SAMPLE_RATE / 4) {
                gate?.discard()
                isolationFellBack = true
                synchronized(pcmLock) { releaseBuffersLocked(keepPcm = false) }
                if (overAttenuated) {
                    Log.i(
                        "AudioRecorder",
                        "isolation over-attenuated (mic=${micRmsDb}dB/${micPeakDb}dB vs iso=${isoRmsDb}dB/${isoPeakDb}dB): transcribing the microphone through the speaker gate",
                    )
                } else {
                    Log.i("AudioRecorder", "isolation lost the voice: transcribing the microphone through the speaker gate")
                }
                return gated(mGate, mic, updateStreamingPcm = false)
            }
        }

        if (total < SAMPLE_RATE / 4) {
            gate?.discard()
            mGate?.discard()
            synchronized(pcmLock) { releaseBuffersLocked(keepPcm = false) }
            return null // < ~0.25s: nothing meaningful
        }

        if (rawCaptureOnlyMode) {
            gate?.discard()
            mGate?.discard()
            return full
        }

        // 일반 모드(또는 녹음 중 원음 전환됨): speakerGateSession으로 규칙 A+B 마스킹(trimTails=true).
        // 내 목소리만 정상 통과 시: VoxLock이 이미 1차 분리했으므로 원음 mGate로는 타인 독립 세그먼트만
        // 2차 차단하고(trimTails=false), 확인된 본인 세그먼트 앞뒤를 원음 CAM++로 자르지 않는다.
        val activeGate = gate ?: mGate
        if (gate != null) mGate?.discard()
        if (activeGate != null) {
            val res = gated(activeGate, full, updateStreamingPcm = streamingAttached, trimTails = gate != null)
            if (res == null) synchronized(pcmLock) { releaseBuffersLocked(keepPcm = false) }
            return res
        }

        // 스트리밍 후처리가 남아 있으면 2배 성장으로 남은 잉여 용량만 즉시 줄인다(finish에서 최종 해제).
        if (streamingAttached) {
            synchronized(pcmLock) {
                if (pcm.size > full.size) {
                    pcm = full
                    pcmLen = full.size
                }
            }
        }

        // VAD trim: keep just the speech region (with a little padding) — avoids
        // whisper hallucinating on trailing silence.
        if (speechStarted) {
            val start = firstSpeechSample.coerceIn(0, total)
            val end = min(total, lastSpeechSample + POST_PAD_SAMPLES)
            if (end - start >= SAMPLE_RATE / 4) return full.copyOfRange(start, end)
        }
        return full
    }

    /** [full] through the speaker gate; null with [gateRejection] set when none of it was the enrolled voice. */
    private fun gated(
        gate: SpeakerGateSession,
        full: ShortArray,
        updateStreamingPcm: Boolean,
        trimTails: Boolean = true,
    ): ShortArray? {
        val res = gate.finishAndApplyInPlace(full, trimTails = trimTails)
        if (res.samples.size >= SAMPLE_RATE / 4) {
            if (updateStreamingPcm) {
                // stop() 직후 StreamingWhisper.finish()가 남은 조각을 gatedCopy()로 읽을 때
                // 최종 확정된 비타겟 마스킹 결과를 보게 한다(잉여 용량 없이 정확한 길이로 교체).
                synchronized(pcmLock) {
                    pcm = res.maskedFull
                    pcmLen = res.maskedFull.size
                }
            }
            return res.samples
        }
        res.rejected?.takeIf { it.size >= SAMPLE_RATE / 4 }?.let { speech ->
            gateRejection = GateRejection(speech, res.bestSimilarity, res.windows)
            Log.i(
                "SpeakerGate",
                "no speech matched the enrolled voice: best similarity %.2f (keep >= %.2f, or %.2f alone) over %d windows, %.1fs of speech"
                    .format(res.bestSimilarity, SpeakerGate.SIM_THRESHOLD, SpeakerGate.FALLBACK_SIM, res.windows, speech.size / SAMPLE_RATE.toFloat()),
            )
        }
        return null
    }

    fun cancel() {
        val r: AudioRecord?
        val w: Thread?
        synchronized(lifecycleLock) {
            if (starting) cancelDuringStart = true
            recording = false
            r = record
            record = null
            w = worker
            worker = null
        }
        streamingAttached = false
        if (r != null) {
            try { r.stop() } catch (_: Exception) {}
        }
        if (w != null && w !== Thread.currentThread()) {
            try { w.join(2000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
        if (r != null) {
            try { r.release() } catch (_: Exception) {}
        }
        cleanupAudioPlatform()
        voxLockStream?.let { runCatching { it.close() } }
        voxLockStream = null
        releaseVadHandles()
        val gate: SpeakerGateSession?
        val mGate: SpeakerGateSession?
        synchronized(pcmLock) {
            gate = speakerGateSession
            speakerGateSession = null
            mGate = micGate
            micGate = null
            releaseBuffersLocked(keepPcm = false)
        }
        gate?.discard()
        mGate?.discard()
    }

    private fun floatsToPcm16(floats: FloatArray): ShortArray = ShortArray(floats.size) { i ->
        (floats[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
    }

    /** API 29+ AudioRecordingCallback을 등록해 현재 세션의 무음화(타 앱 마이크 점유)를 실시간 감시한다. */
    private fun registerSilenceCallback(
        am: AudioManager?,
        sessionId: Int,
        onSilenced: (() -> Unit)?,
    ) {
        if (am == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val cb = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                if (configs == null) return
                checkSilencedConfigs(configs, sessionId, onSilenced)
            }
        }
        synchronized(platformLock) {
            recordingCallback = cb
        }
        runCatching { am.registerAudioRecordingCallback(cb, mainHandler) }.onFailure {
            synchronized(platformLock) { if (recordingCallback === cb) recordingCallback = null }
            Log.d("AudioRecorder", "registerAudioRecordingCallback failed: ${it.message}")
        }
    }

    private fun checkSilencedConfigs(
        configs: List<AudioRecordingConfiguration>,
        sessionId: Int,
        onSilenced: (() -> Unit)?,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (activeSessionId != sessionId) return
        val silenced = configs.any { it.clientAudioSessionId == sessionId && it.isClientSilenced }
        if (!silenced) return
        isClientSilenced = true
        if (!silencedCallbackFired) {
            silencedCallbackFired = true
            Log.w("AudioRecorder", "audio capture silenced by another app (session=$sessionId)")
            onSilenced?.let { cb ->
                mainHandler.post {
                    if (activeSessionId == sessionId) cb()
                }
            }
        }
    }

    /** 설정된 [audioFocusMode]에 따라 녹음 중 타 앱 미디어 덕킹/일시정지용 오디오 포커스를 요청한다. */
    private fun requestAudioFocus(am: AudioManager?, audioFocusMode: String) {
        if (am == null) return
        val gain = when (audioFocusMode) {
            AUDIO_FOCUS_PAUSE -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
            AUDIO_FOCUS_DUCK -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            else -> return
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(gain)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(legacyFocusListener, mainHandler)
                    .build()
                val res = am.requestAudioFocus(req)
                if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED || res == AudioManager.AUDIOFOCUS_REQUEST_DELAYED) {
                    synchronized(platformLock) { audioFocusRequest = req }
                }
            } else {
                @Suppress("DEPRECATION")
                val res = am.requestAudioFocus(legacyFocusListener, AudioManager.STREAM_MUSIC, gain)
                if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    synchronized(platformLock) { legacyAudioFocusHeld = true }
                }
            }
        }.onFailure {
            Log.d("AudioRecorder", "requestAudioFocus($audioFocusMode) failed: ${it.message}")
        }
    }

    /** 녹음 종료·취소·실패 시 무음화 콜백, 오디오 포커스, 블루투스 통신 장치·오디오 모드를 일괄 정리한다. */
    private fun cleanupAudioPlatform() {
        val cb: AudioManager.AudioRecordingCallback?
        val focusReq: Any?
        val hadLegacyFocus: Boolean
        val hadCommDevice: Boolean
        val prevMode: Int?
        val hadLegacySco: Boolean
        synchronized(platformLock) {
            activeSessionId = 0
            cb = recordingCallback
            recordingCallback = null
            focusReq = audioFocusRequest
            audioFocusRequest = null
            hadLegacyFocus = legacyAudioFocusHeld
            legacyAudioFocusHeld = false
            hadCommDevice = communicationDeviceSet
            communicationDeviceSet = false
            prevMode = previousAudioMode
            previousAudioMode = null
            hadLegacySco = legacyScoStarted
            legacyScoStarted = false
        }
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (cb != null) {
            runCatching { am.unregisterAudioRecordingCallback(cb) }
        }
        if (focusReq != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { am.abandonAudioFocusRequest(focusReq as AudioFocusRequest) }
        }
        if (hadLegacyFocus) {
            @Suppress("DEPRECATION")
            runCatching { am.abandonAudioFocus(legacyFocusListener) }
        }
        releaseExternalMicSession(
            am,
            hadCommDevice,
            prevMode,
            hadLegacySco,
            postCheck = { task -> mainHandler.postDelayed(task, 1_000L) },
        )
    }
}
