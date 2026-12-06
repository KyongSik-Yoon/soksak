package com.voicerewriter

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The always-shown bubble's tucked edge tab, on the lock screen (2026-11-20, user idea): one tap
 * starts a take exactly like [DictateWidget] (sent to the PC, full-screen [LockDictationActivity]).
 *
 * The bubble itself is a [WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY] window, which
 * Android draws below the keyguard, so it cannot be reused. An accessibility overlay is drawn
 * above it; that window type can only be added through the accessibility service's own window
 * manager, which is why the service owns this. Shown only while the screen is interactive and the
 * keyguard is up, the bubble service runs and [BubbleService.lockHandleWanted] (always-shown
 * bubble, PC link set up); hidden on AOD/screen-off (touches cannot reach overlays there) and
 * during a take, whose screen covers everything anyway.
 */
class LockHandle(private val svc: AccessibilityService) {

    companion object {
        private const val TAG = "OpenWisprA11y"

        /**
         * Whether the tab belongs on screen now. Pure, for the unit test. [unlocked]: the user
         * has unlocked since the screen last went off (USER_PRESENT), which wins over
         * [keyguardLocked] — on the phone (build-160) the tab stayed up after unlocking, the
         * keyguard most likely still reading locked while it animated away. [interactive]:
         * [PowerManager.isInteractive], false while the screen is off or in AOD/doze where
         * overlays cannot be tapped and showing the handle only risks OLED burn-in.
         */
        fun shouldShow(
            keyguardLocked: Boolean,
            unlocked: Boolean,
            interactive: Boolean,
            wanted: Boolean,
            phase: DictationStatus.Phase,
        ): Boolean =
            keyguardLocked && !unlocked && interactive && wanted &&
                phase != DictationStatus.Phase.LISTENING && phase != DictationStatus.Phase.WORKING

        /**
         * Half-amplitude of the burn-in zigzag in steps of [SHIFT_STEP_DP]: -16..+16 (±64dp,
         * 128dp total = 2x the 64dp tab height so every pixel gets full rest, not just softened
         * edges). Full ping-pong cycle is [SHIFT_PERIOD_MIN] minutes (64 min).
         */
        const val SHIFT_MAX_SLOT = 16
        const val SHIFT_STEP_DP = 4f
        const val SHIFT_PERIOD_MIN = SHIFT_MAX_SLOT * 4

        /**
         * How far (in [SHIFT_STEP_DP] steps, -[SHIFT_MAX_SLOT]..+[SHIFT_MAX_SLOT]) the tab sits
         * from the bubble's height at wall-clock [minute] (`System.currentTimeMillis() / 60_000L`).
         * Mirrors Android/Galaxy burn-in protection: a smooth 1-step-per-minute triangle wave
         * driven by [Intent.ACTION_TIME_TICK] while the handle is on screen, so it never sits on
         * the same pixels during long lit lock-screen sessions, yet moves gently enough (~4dp/min)
         * not to jump out from under a thumb.
         */
        fun shiftSlot(minute: Long): Int {
            val t = Math.floorMod(minute, SHIFT_PERIOD_MIN.toLong()).toInt()
            return when {
                t <= SHIFT_MAX_SLOT -> t
                t <= SHIFT_MAX_SLOT * 3 -> SHIFT_MAX_SLOT * 2 - t
                else -> t - SHIFT_PERIOD_MIN
            }
        }

        /** The window's top with the shift, kept on the screen. */
        fun shiftedY(y: Int, slot: Int, stepPx: Int, height: Int, screenHeight: Int): Int =
            (y + slot * stepPx).coerceIn(0, (screenHeight - height).coerceAtLeast(0))
    }

    private val main = Handler(Looper.getMainLooper())
    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val keyguard = svc.getSystemService(KeyguardManager::class.java)
    private val power = svc.getSystemService(PowerManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var view: BubbleView? = null
    private var params: WindowManager.LayoutParams? = null

    /** USER_PRESENT came since the last SCREEN_OFF; see [shouldShow]. Main thread. */
    private var unlocked = false

    /** Whether [tickReceiver] is currently registered (only while the handle is shown). Main thread. */
    private var tickRegistered = false

    // The keyguard has no lock-state callback an app may use, so re-check on every screen
    // event: with a lock delay the keyguard is not up yet at SCREEN_OFF, but is at SCREEN_ON.
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> unlocked = false
                Intent.ACTION_USER_PRESENT -> unlocked = true
            }
            Log.i(
                TAG,
                "lock handle: ${intent.action?.substringAfterLast('.')} keyguard=${keyguard?.isKeyguardLocked} interactive=${power?.isInteractive}",
            )
            apply()
        }
    }

    // Piggybacks on the system's 1-minute clock tick (zero extra wakeups) while the lit lock
    // screen shows the tab. Unregistered when unlocked, on screen-off/AOD, or during a take.
    private val tickReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            apply()
        }
    }

    /**
     * A window came or went (from the accessibility service). While the tab is up this
     * re-checks the keyguard, in case USER_PRESENT never came or came too early. Main thread.
     */
    fun onWindowsChanged() {
        if (view != null) apply()
    }

    fun start() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(svc, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch {
            DictationStatus.phase
                .map { it == DictationStatus.Phase.LISTENING || it == DictationStatus.Phase.WORKING }
                .distinctUntilChanged()
                .collect { refresh() }
        }
        refresh()
    }

    fun stop() {
        runCatching { svc.unregisterReceiver(receiver) }
        stopTick()
        scope.cancel()
        main.removeCallbacksAndMessages(null)
        remove()
    }

    private fun startTick() {
        if (tickRegistered) return
        ContextCompat.registerReceiver(
            svc, tickReceiver, IntentFilter(Intent.ACTION_TIME_TICK), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        tickRegistered = true
    }

    private fun stopTick() {
        if (!tickRegistered) return
        tickRegistered = false
        runCatching { svc.unregisterReceiver(tickReceiver) }
    }

    /** Any thread. */
    fun refresh() {
        main.post { apply() }
    }

    private fun apply() {
        val bubble = BubbleService.instance
        val locked = keyguard?.isKeyguardLocked == true
        val interactive = power?.isInteractive == true
        if (bubble != null && shouldShow(locked, unlocked, interactive, bubble.lockHandleWanted, DictationStatus.phase.value)) {
            show(bubble)
        } else {
            remove()
        }
    }

    private fun dp(v: Float): Int = (v * svc.resources.displayMetrics.density).roundToInt()

    private fun currentMinute(): Long = System.currentTimeMillis() / 60_000L

    private fun show(bubble: BubbleService) {
        val place = bubble.lockHandlePlace()
        val w = dp(BubbleView.TUCKED_W_DP)
        val x = if (place.left) 0 else svc.resources.displayMetrics.widthPixels - w
        val y = shiftedY(
            place.y, shiftSlot(currentMinute()), dp(SHIFT_STEP_DP), place.height,
            svc.resources.displayMetrics.heightPixels,
        )
        val existing = view
        val p = params
        if (existing != null && p != null) {
            existing.dockedLeft = place.left
            existing.dark = place.dark
            existing.contentDescription = tr("Soksak: dictate to PC")
            if (p.x != x || p.y != y || p.height != place.height) {
                p.x = x; p.y = y; p.height = place.height
                runCatching { wm.updateViewLayout(existing, p) }
                Log.i(TAG, "lock handle moved (y=$y, bubble y=${place.y})")
            }
            return
        }
        val v = BubbleView(svc).apply {
            state = BubbleView.State.TUCKED
            dockedLeft = place.left
            dark = place.dark
            contentDescription = tr("Soksak: dictate to PC")
        }
        val lp = WindowManager.LayoutParams(
            w,
            place.height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
        attachTouch(v)
        try {
            wm.addView(v, lp)
            view = v
            params = lp
            startTick()
            Log.i(TAG, "lock handle shown (left=${place.left} y=$y, bubble y=${place.y})")
        } catch (e: Exception) {
            Log.w(TAG, "lock handle not added", e)
        }
    }

    private fun remove() {
        stopTick()
        val v = view ?: return
        view = null
        params = null
        runCatching { wm.removeView(v) }
        Log.i(TAG, "lock handle removed")
    }

    /**
     * A clean tap starts the take; a slide (a grip, or a system edge gesture taking it with
     * ACTION_CANCEL) does nothing.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachTouch(v: BubbleView) {
        val slop = 12 * svc.resources.displayMetrics.density
        var downX = 0f
        var downY = 0f
        var moved = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; moved = false }
                MotionEvent.ACTION_MOVE ->
                    if (abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop) moved = true
                MotionEvent.ACTION_UP -> if (!moved) {
                    val bubble = BubbleService.instance
                    Log.i(TAG, "lock handle tapped (bubble=${bubble != null})")
                    bubble?.dictateFromWidget()
                }
            }
            true
        }
    }
}
