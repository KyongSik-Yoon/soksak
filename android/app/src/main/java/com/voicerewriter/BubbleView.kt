package com.voicerewriter

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The bubble itself: one view that draws all six states and animates between them.
 *
 * Replaces the old FrameLayout + background-drawable + ImageView + WaveformView stack. The
 * states no longer differ only in fill colour, so they can't be expressed as swappable
 * drawables any more: the design gives each one a different *shape* (48px circle vs 112x48
 * pill), a different fill, and its own motion, and three of them draw outside the content
 * box (shadow, expanding halo). One canvas is both simpler and cheaper than six drawables
 * plus two child views.
 *
 * ## Why the view is bigger than the bubble
 *
 * The view fills the whole overlay window and insets its content by [PAD_DP] on every side.
 * That transparent margin is where the drop shadow and the listening halo are drawn — a view
 * cannot paint outside its own bounds, and an elevation shadow would be clipped by the window
 * either way. [BubbleService] sizes the window to `content + 2 * PAD_DP` and keeps the docked
 * edge pinned, so the padding is invisible and hangs off the side of the screen.
 *
 * ## Why a software layer
 *
 * [Paint.setShadowLayer] is the only way to get a shadow for a shape drawn on a canvas, and it
 * is unreliable on a hardware-accelerated canvas for anything but text. The view is at most
 * 140x76dp, so rasterising it in software costs ~100k pixels a frame — cheap enough that the
 * honest shadow is worth more than the GPU path.
 *
 * ## Motion
 *
 * Four states animate forever (listening, processing) or once (inserted, copied). Rather than
 * one [android.animation.ValueAnimator] per effect, every phase is derived from the time since
 * the state was entered, and [onDraw] re-posts itself with [postInvalidateOnAnimation] while
 * the current state has anything moving. One clock, no animators to leak, and a state change
 * resets every phase at once so nothing is ever caught mid-cycle from the state before.
 */
class BubbleView(context: Context) : View(context) {

    enum class State {
        /** Default. Small, translucent, dimmed — see [dim]. */
        IDLE,

        /** Picked up for a drag: opaque, coral outline, lifted off the surface. */
        LIFTED,

        /** The only warm, filled state. Pill, live waveform, breathing halo. */
        LISTENING,

        /** Transcribing and polishing. Three drifting dots over a slow glow — a pause, not a wait. */
        PROCESSING,

        /** The text went into the field. Green check, draws itself in, auto-returns. */
        INSERTED,

        /** No field to write into, so the text went to the clipboard. Pill, says so in words. */
        COPIED,

        /**
         * Inserted, and Auto Enter is counting down: green like [INSERTED], a return arrow, and a
         * ring that runs out when Enter is pressed. A tap stops it ([BubbleService]).
         */
        ENTER_PENDING,

        /**
         * Idle a while with the bubble always shown: slid off the screen, leaving a slim tab on
         * the docked edge. The window shrinks to the tab, so the app beneath is touchable right
         * up to the edge margin. [BubbleService] sizes it [TUCKED_W_DP] wide, with no padding.
         */
        TUCKED,
    }

    companion object {
        const val HEIGHT_DP = 48f
        const val WIDTH_SMALL_DP = 48f

        /**
         * The widest the bubble ever gets. The design's hard rule: never bigger than a thumb,
         * and it grows *inward* from the screen edge rather than out over the middle.
         */
        const val WIDTH_PILL_DP = 112f

        /** Transparent room around the content, for the shadow and the halo. */
        const val PAD_DP = 10f

        /**
         * The whole window of [State.TUCKED]: what takes the touch. Wider than the drawn tab
         * ([TUCKED_TAB_DP]) because a thumb coming from the edge lands its touch point further
         * in than 12dp, and missed the 12dp window it had at first (2026-11-18, user). Apps keep
         * about 16dp clear at the edge, so this reaches a little past that margin.
         */
        const val TUCKED_W_DP = 24f

        /** The drawn tab, flush with the screen edge; the rest of the window is transparent. */
        const val TUCKED_TAB_DP = 14f

        /** Extra tucked-tab width at wall-clock [minute]: 0, 1, 2, 1dp, repeating every 4 minutes. */
        fun tabGrowDp(minute: Long): Float = when (Math.floorMod(minute, 4L)) {
            0L -> 0f
            2L -> 2f
            else -> 1f
        }

        /** Which states are pills rather than circles. Drives the window width. */
        fun widthDpFor(state: State): Float =
            if (state == State.LISTENING || state == State.COPIED) WIDTH_PILL_DP else WIDTH_SMALL_DP

        internal const val BAR_COUNT = 6

        /** Shortest a waveform bar may draw, as a fraction of its full height. See [pushAmplitude]. */
        internal const val QUIET_BAR = 0.20f

        /**
         * 초기 [State.LISTENING] 진입 시 정적 파형 패턴.
         * 모핑 직후 무음([QUIET_BAR])이 밀려 들어올 때 높은 막대가 급락·튀는 현상을 막기 위해
         * [QUIET_BAR] 이상 0.26f 이하의 낮은 패턴을 유지한다.
         */
        internal val INITIAL_BARS = floatArrayOf(0.20f, 0.23f, 0.26f, 0.22f, 0.25f, 0.21f)

        /** Listening 그라디언트 방향 벡터(CSS 140deg). */
        private val LISTEN_DX = sin(Math.toRadians(140.0)).toFloat()
        private val LISTEN_DY = -cos(Math.toRadians(140.0)).toFloat()



        // --- Palette, converted from the design's OKLCH values ---
        // Light
        private const val SURFACE = 0xFFFDFCFE.toInt()
        private const val EDGE = 0xFFDCD5E6.toInt()
        private const val MARK = 0xFF6E56A8.toInt()
        private const val LIFT_EDGE = 0xFF8E77C6.toInt()
        private const val GLOW_LIGHT = 0xFFD9CCF5.toInt()
        private const val COPIED_BG_LIGHT = 0xFF2E2A38.toInt()
        private const val COPIED_ICON_LIGHT = 0xFFA1E4AE.toInt()
        private const val COPIED_TEXT_LIGHT = 0xFFF7F5FB.toInt()
        // Dark — a charcoal surface and a brighter mark, so it doesn't vanish on dark screens.
        private const val SURFACE_DK = 0xFF282233.toInt()
        private const val EDGE_DK = 0xFF4A4258.toInt()
        private const val MARK_DK = 0xFFBBA6EE.toInt()
        private const val GLOW_DK = 0xFF5E4A8C.toInt()
        private const val COPIED_BG_DK = 0xFFF2EFF7.toInt()
        private const val COPIED_ICON_DK = 0xFF137738.toInt()
        private const val COPIED_TEXT_DK = 0xFF2A2433.toInt()
        // Shared
        private const val LISTEN_FROM = 0xFFA894DD.toInt()
        private const val LISTEN_TO = 0xFF4B3A6B.toInt()
        private const val HALO = 0xFF8E77C6.toInt()
        private const val CREAM = 0xFFF7F5FB.toInt()
        private const val GREEN = 0xFF3B9555.toInt()
        /** Quiet-mode badge: a dusk rose, next to the violet brand mark on the colour wheel but not mistaken for it. */
        private const val QUIET_BADGE = 0xFFB4608E.toInt()
        private const val QUIET_BADGE_DK = 0xFFE8A3C6.toInt()
        /** Voice-isolation badge: a calm sage green indicating target speaker lock is active. */
        private const val VOICE_LOCK_BADGE = 0xFF2E7D5B.toInt()
        private const val VOICE_LOCK_BADGE_DK = 0xFF88CFAF.toInt()
    }

    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = dp(2.8f) * (22f / 24f) // design: 2.8 in a 24 viewBox rendered at 22dp
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(13f)
        typeface = runCatching { ResourcesCompat.getFont(context, R.font.mulish_semibold) }
            .getOrNull() ?: Typeface.DEFAULT_BOLD
    }

    private val content = RectF()
    private val scratch = RectF()
    private val checkPath = Path()
    private val checkSegment = Path()
    private val pathMeasure = PathMeasure()

    private val mark: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_mark)
    private val clipboard: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_clipboard)

    /** 60~120fps 프레임마다 새 SkShader 객체가 생성되지 않도록 크기·테마별 그라디언트를 캐싱한다. */
    private var cachedListenShader: LinearGradient? = null
    private var listenShaderL = Float.NaN
    private var listenShaderT = Float.NaN
    private var listenShaderR = Float.NaN
    private var listenShaderB = Float.NaN

    private var cachedGlowShader: RadialGradient? = null
    private var glowShaderCx = Float.NaN
    private var glowShaderCy = Float.NaN
    private var glowShaderRadius = Float.NaN
    private var glowShaderDark = false

    /** Current state. Setting it restarts the motion clock; see the class docs. */
    var state: State = State.IDLE
        set(value) {
            if (field == value) return
            field = value
            if (value != State.TUCKED) removeCallbacks(minuteTick)
            enteredAt = SystemClock.uptimeMillis()
            if (value == State.LISTENING) resetBars()
            if (value == State.PROCESSING) shownProgress = 0f
            invalidate()
        }

    /**
     * Whether the host screen is dark. Not the app's own theme — the bubble floats over other
     * apps, and we cannot sample what is behind it, so the system dark-mode setting is the best
     * available proxy for "the screen under me is dark". Set by [BubbleService], which also
     * refreshes it on a configuration change.
     */
    var dark: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    /** Whether idle fades back. The design's default; exposed so it stays a one-line change. */
    var dim: Boolean = true
        set(value) { if (field != value) { field = value; invalidate() } }

    /**
     * Short name of the active speech model ("T", "SA", "M"), drawn as a small tab at the bottom
     * of the resting bubble. Null hides it. Only resting/lifted states show it: while listening or
     * working the bubble is saying something more important.
     */
    var badge: String? = null
        set(value) { if (field != value) { field = value; invalidate() } }

    /**
     * Words in place of the waveform while listening, or null for the waveform: "No voice" when
     * voice isolation is passing none of the sound the microphone has.
     */
    var listeningNote: String? = null
        set(value) { if (field != value) { field = value; invalidate() } }

    /** Words on the [State.COPIED] pill: "Copied", how sending to the PC went, "Not sent", "Cancelled", "Mic busy", etc. */
    var pillLabel: String = tr("Copied")
        set(value) { if (field != value) { field = value; invalidate() } }

    /** [State.COPIED] 알약 왼쪽 클립보드 아이콘 표시 여부(취소·마이크 점유 등 상태 안내에서는 숨길 수 있다). */
    var pillShowIcon: Boolean = true
        set(value) { if (field != value) { field = value; invalidate() } }

    /** Quiet mode is on: the model tab turns slate blue instead of coral. */
    var badgeQuiet: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    /** Voice isolation (VoxLock) is on: the model tab turns sage green. */
    var badgeVoiceLock: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    /**
     * TUCKED 상태에서 OLED 번인 방지 1분 타이머([minuteTick]) 자동 예약 여부.
     * [LockHandle]처럼 별도 시스템 분 틱으로 갱신하는 용도에서는 중복 타이머를 막기 위해 `false`로 끌 수 있다.
     */
    var autoMinuteTick: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            if (!value) {
                removeCallbacks(minuteTick)
            } else if (state == State.TUCKED && screenOn && isAttachedToWindow) {
                invalidate()
            }
        }

    /** 화면 켜짐 상태. 꺼짐 시 TUCKED 1분 타이머를 중단하고 켜짐 시 재개한다. */
    private var screenOn: Boolean = true

    fun setScreenOn(on: Boolean) {
        if (screenOn == on) return
        screenOn = on
        if (!on) {
            removeCallbacks(minuteTick)
        } else if (state == State.TUCKED && autoMinuteTick && isAttachedToWindow) {
            invalidate()
        }
    }

    /** Redraws the tucked tab on the minute ([tabGrowDp]); re-armed only by [drawTucked]. */
    private val minuteTick = Runnable { invalidate() }

    override fun onDetachedFromWindow() {
        removeCallbacks(minuteTick)
        super.onDetachedFromWindow()
    }

    var dockedLeft: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(9f)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private var enteredAt = SystemClock.uptimeMillis()
    private val bars = FloatArray(BAR_COUNT)

    init {
        // See "Why a software layer" above.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        resetBars()
    }

    /** Low resting waveform near [QUIET_BAR], so incoming silence doesn't cause a sudden drop. */
    private fun resetBars() {
        for (i in 0 until BAR_COUNT) bars[i] = INITIAL_BARS[i]
    }

    /**
     * Push a fresh microphone amplitude (0..32767); shifts the bars left.
     *
     * The floor is deliberately high. A bar shorter than it is wide draws as a circle, so a
     * floor near zero turned a silent room into a row of six evenly spaced dots — which is
     * both wrong (it reads as a progress indicator, not a level meter) and, worse, nearly the
     * processing state. The design's rule is that no two states may look alike, and silence is
     * exactly when the user most needs to know the microphone is still open.
     */
    fun pushAmplitude(amplitude: Int) {
        val norm = AudioRecorder.level(amplitude)
        for (i in 0 until BAR_COUNT - 1) bars[i] = bars[i + 1]
        bars[BAR_COUNT - 1] = max(QUIET_BAR, norm)
        invalidate()
    }

    private fun surface() = if (dark) SURFACE_DK else SURFACE
    private fun edge() = if (dark) EDGE_DK else EDGE
    private fun markColor() = if (dark) MARK_DK else MARK

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pad = dp(PAD_DP)
        if (state == State.TUCKED) { drawTucked(canvas); return } // narrower than the padding
        content.set(pad, pad, width - pad, height - pad)
        if (content.isEmpty) return
        val t = (SystemClock.uptimeMillis() - enteredAt) / 1000f

        when (state) {
            State.IDLE -> drawQuiet(canvas, dimmed = dim)
            State.LIFTED -> drawLifted(canvas)
            State.LISTENING -> drawListening(canvas, t)
            State.PROCESSING -> drawProcessing(canvas, t)
            State.INSERTED -> drawInserted(canvas, t)
            State.COPIED -> drawCopied(canvas, t)
            State.ENTER_PENDING -> drawEnterPending(canvas, t)
            State.TUCKED -> Unit // drawn above
        }

        if (state == State.LISTENING || state == State.PROCESSING || state == State.ENTER_PENDING ||
            (state == State.INSERTED && t < 0.6f) || (state == State.COPIED && t < 0.4f)
        ) postInvalidateOnAnimation()
    }

    /** Shadow on [fillPaint]. Approximates the design's `0 Ypx Bpx -Spx` shadows. */
    private fun shadow(blurDp: Float, dyDp: Float, color: Int) {
        fillPaint.setShadowLayer(dp(blurDp), 0f, dp(dyDp), color)
    }

    private fun roundRect(canvas: Canvas, r: RectF, paint: Paint) {
        val radius = r.height() / 2f
        canvas.drawRoundRect(r, radius, radius, paint)
    }

    /** Idle and (undimmed) the shape everything else starts from: light disc, hairline edge. */
    private fun drawQuiet(canvas: Canvas, dimmed: Boolean) {
        val alpha = if (!dimmed) 255 else if (dark) 204 else 184 // design: 0.8 dark / 0.72 light
        val layer = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), alpha)
        fillPaint.shader = null
        fillPaint.color = surface()
        shadow(9f, 4f, if (dark) 0xA6000000.toInt() else 0x4D2E2A38)
        roundRect(canvas, content, fillPaint)
        fillPaint.clearShadowLayer()
        edgePaint.color = edge()
        edgePaint.strokeWidth = dp(1f)
        scratch.set(content)
        scratch.inset(dp(0.5f), dp(0.5f))
        roundRect(canvas, scratch, edgePaint)
        drawMark(canvas, markColor())
        drawBadge(canvas)
        canvas.restoreToCount(layer)
    }

    /**
     * The tucked tab: the whole (narrow) view, square on the screen edge and rounded on the
     * inside, in the idle bubble's surface, shadow and hairline, with a short mark-coloured grip.
     */
    private fun drawTucked(canvas: Canvas) {
        val r = dp(9f)
        // The inner edge and the grip creep 0-2dp sideways once a minute against OLED burn-in:
        // the outer side stays flush with the screen edge, and the touch window does not move.
        val now = System.currentTimeMillis()
        val tab = dp(TUCKED_TAB_DP + tabGrowDp(now / 60_000L))
        removeCallbacks(minuteTick)
        if (autoMinuteTick && screenOn && isAttachedToWindow) {
            postDelayed(minuteTick, 60_000L - now % 60_000L)
        }
        // Nearly the window's full height (taller than the disc, an easier target), and run past
        // the docked edge so only the inner corners are rounded. The margins leave the shadow room.
        val top = dp(4f)
        val bottom = height - dp(7f)
        // The idle bubble's materials (2026-12-01, user: the mark-coloured outline looked cheap
        // beside the bubble): same see-through surface, soft shadow and pale hairline. Only the
        // grip carries the mark colour, whatever the mode (2026-11-19: the rose Quiet badge read
        // as another brand at the screen edge).
        val layer = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), if (dark) 204 else 184)
        if (dockedLeft) scratch.set(-r, top, tab, bottom)
        else scratch.set(width - tab, top, width + r, bottom)
        fillPaint.shader = null
        fillPaint.color = surface()
        shadow(4f, 1.5f, if (dark) 0xA6000000.toInt() else 0x4D2E2A38)
        canvas.drawRoundRect(scratch, r, r, fillPaint)
        fillPaint.clearShadowLayer()
        edgePaint.color = edge()
        edgePaint.strokeWidth = dp(1f)
        scratch.inset(dp(0.5f), dp(0.5f))
        canvas.drawRoundRect(scratch, r, r, edgePaint)
        // The grip sits in the tab, nudged off the screen edge.
        val cx = if (dockedLeft) tab * 0.45f else width - tab * 0.45f
        val half = dp(9f)
        fillPaint.color = markColor()
        scratch.set(cx - dp(0.75f), (top + bottom) / 2f - half, cx + dp(0.75f), (top + bottom) / 2f + half)
        canvas.drawRoundRect(scratch, dp(0.75f), dp(0.75f), fillPaint)
        canvas.restoreToCount(layer)
    }

    /** The model tab: a small coral pill straddling the bottom edge of the disc. */
    private fun drawBadge(canvas: Canvas) {
        val text = badge?.takeIf { it.isNotBlank() } ?: return
        val h = dp(14f)
        val w = max(h, badgePaint.measureText(text) + dp(8f))
        val cy = content.bottom - dp(1f)
        scratch.set(content.centerX() - w / 2f, cy - h / 2f, content.centerX() + w / 2f, cy + h / 2f)
        fillPaint.shader = null
        fillPaint.clearShadowLayer()
        fillPaint.color = when {
            badgeQuiet -> if (dark) QUIET_BADGE_DK else QUIET_BADGE
            badgeVoiceLock -> if (dark) VOICE_LOCK_BADGE_DK else VOICE_LOCK_BADGE
            else -> markColor()
        }
        roundRect(canvas, scratch, fillPaint)
        badgePaint.color = surface()
        val fm = badgePaint.fontMetrics
        canvas.drawText(text, scratch.centerX(), scratch.centerY() - (fm.ascent + fm.descent) / 2f, badgePaint)
    }

    /**
     * Picked up for a drag. Opaque, coral outline, scaled up and thrown further off the
     * surface — three cues that the bubble is in your hand and not just under your finger.
     */
    private fun drawLifted(canvas: Canvas) {
        val save = canvas.save()
        canvas.scale(1.12f, 1.12f, content.centerX(), content.centerY())
        fillPaint.shader = null
        fillPaint.color = surface()
        shadow(14f, 7f, if (dark) 0xB3000000.toInt() else 0x732E2A38)
        roundRect(canvas, content, fillPaint)
        fillPaint.clearShadowLayer()
        edgePaint.color = LIFT_EDGE
        edgePaint.strokeWidth = dp(1.5f)
        scratch.set(content)
        scratch.inset(dp(0.75f), dp(0.75f))
        roundRect(canvas, scratch, edgePaint)
        drawMark(canvas, markColor())
        drawBadge(canvas)
        canvas.restoreToCount(save)
    }

    private fun drawMark(canvas: Canvas, tint: Int) {
        val m = mark ?: return
        val size = dp(22f)
        val l = (content.centerX() - size / 2f).toInt()
        val top = (content.centerY() - size / 2f).toInt()
        m.setBounds(l, top, l + size.toInt(), top + size.toInt())
        m.setTint(tint)
        m.draw(canvas)
    }

    /**
     * Listening. The dusk fill is reserved for this one state — it is the only time the
     * bubble is warm and filled, which is what makes "we are recording you" unmistakable at a
     * glance and from the corner of the eye.
     */
    private fun drawListening(canvas: Canvas, t: Float) {
        // Halo: a ring that grows into the padding and fades out, once every 1.6s. Its travel
        // is the padding itself rather than the design's scale factors, so it can never be
        // clipped by the window edge no matter how wide the pill is.
        val haloT = (t % 1.6f) / 1.6f
        val grow = dp(PAD_DP) * haloT
        haloPaint.color = HALO
        haloPaint.alpha = (0.55f * (1f - haloT) * 255).toInt()
        scratch.set(content)
        scratch.inset(-grow, -grow)
        roundRect(canvas, scratch, haloPaint)

        // Dusk fill. CSS `linear-gradient(140deg, ...)`: the gradient line points 140deg
        // clockwise from straight up, i.e. (sin a, -cos a).
        val cx = content.centerX()
        val cy = content.centerY()
        if (cachedListenShader == null ||
            content.left != listenShaderL || content.top != listenShaderT ||
            content.right != listenShaderR || content.bottom != listenShaderB
        ) {
            val len = abs(content.width() * LISTEN_DX) + abs(content.height() * LISTEN_DY)
            cachedListenShader = LinearGradient(
                cx - LISTEN_DX * len / 2f, cy - LISTEN_DY * len / 2f,
                cx + LISTEN_DX * len / 2f, cy + LISTEN_DY * len / 2f,
                LISTEN_FROM, LISTEN_TO, Shader.TileMode.CLAMP,
            )
            listenShaderL = content.left
            listenShaderT = content.top
            listenShaderR = content.right
            listenShaderB = content.bottom
        }
        fillPaint.shader = cachedListenShader
        fillPaint.color = Color.WHITE
        shadow(11f, 5f, 0x995A44A0.toInt())
        roundRect(canvas, content, fillPaint)
        fillPaint.clearShadowLayer()
        fillPaint.shader = null

        val inset = dp(14f)
        accentPaint.color = CREAM

        // Breathing dot, left. Says "live" even in the moment between words, when the bars sit flat.
        val breathe = 0.45f + 0.40f * (0.5f + 0.5f * sin(t / 1.2f * 2f * Math.PI.toFloat()))
        accentPaint.alpha = (breathe * 255).toInt()
        canvas.drawCircle(content.left + inset + dp(4.5f), cy, dp(4.5f), accentPaint)
        accentPaint.alpha = 255

        listeningNote?.let { note ->
            labelPaint.color = CREAM
            val fm = labelPaint.fontMetrics
            val right = content.right - inset
            canvas.drawText(note, right - labelPaint.measureText(note), cy - (fm.ascent + fm.descent) / 2f, labelPaint)
            return
        }

        // Waveform, right-aligned. Six bars, newest on the right.
        val barW = dp(4f)
        val gap = dp(4f)
        val maxH = dp(30f)
        val totalW = BAR_COUNT * barW + (BAR_COUNT - 1) * gap
        var x = content.right - inset - totalW
        for (i in 0 until BAR_COUNT) {
            val h = max(barW, bars[i] * maxH)
            scratch.set(x, cy - h / 2f, x + barW, cy + h / 2f)
            canvas.drawRoundRect(scratch, barW / 2f, barW / 2f, accentPaint)
            x += barW + gap
        }
    }

    /** The progress ring as drawn: eases toward [DictationStatus.progress] a little each frame. */
    private var shownProgress = 0f

    /**
     * Transcribing. Deliberately not a spinner and deliberately not the waveform: the bars mean
     * "I can hear you", and leaving them running after the microphone is closed says something
     * false. Three slow dots over a breathing glow say "thinking"; a ring round the edge fills
     * with the estimated share done ([TranscribeProgress]), so a long take reads as long rather
     * than stuck.
     */
    private fun drawProcessing(canvas: Canvas, t: Float) {
        fillPaint.shader = null
        fillPaint.color = surface()
        shadow(9f, 4f, if (dark) 0xA6000000.toInt() else 0x4D2E2A38)
        roundRect(canvas, content, fillPaint)
        fillPaint.clearShadowLayer()
        edgePaint.color = edge()
        edgePaint.strokeWidth = dp(1f)
        scratch.set(content)
        scratch.inset(dp(0.5f), dp(0.5f))
        roundRect(canvas, scratch, edgePaint)

        val cx = content.centerX()
        val cy = content.centerY()

        // Glow: a warm disc that swells and fades on its own 2.4s cycle, slower than the dots,
        // so the two never line up into a pulse. 기본 반지름의 RadialGradient를 캐싱하고
        // 프레임별 크기·투명도는 캔버스 스케일과 Paint alpha로 적용해 매 프레임 SkShader 할당을 없앤다.
        val gT = 0.5f - 0.5f * cos(t / 2.4f * 2f * Math.PI.toFloat())
        val baseRadius = max(1f, content.height() / 2f - dp(4f))
        val glowScale = 0.78f + 0.22f * gT
        val glowAlpha = (0.35f + 0.50f * gT) * (if (dark) 0.55f else 0.9f)
        if (cachedGlowShader == null ||
            cx != glowShaderCx || cy != glowShaderCy ||
            baseRadius != glowShaderRadius || dark != glowShaderDark
        ) {
            cachedGlowShader = RadialGradient(
                cx, cy, baseRadius,
                if (dark) GLOW_DK else GLOW_LIGHT,
                Color.TRANSPARENT, Shader.TileMode.CLAMP,
            )
            glowShaderCx = cx
            glowShaderCy = cy
            glowShaderRadius = baseRadius
            glowShaderDark = dark
        }
        glowPaint.shader = cachedGlowShader
        glowPaint.alpha = (glowAlpha * 255).toInt()
        val glowSave = canvas.save()
        canvas.scale(glowScale, glowScale, cx, cy)
        canvas.drawCircle(cx, cy, baseRadius, glowPaint)
        canvas.restoreToCount(glowSave)
        glowPaint.alpha = 255
        glowPaint.shader = null

        // Three dots, each a fifth of a second behind the last.
        val dotR = dp(2.75f)
        val gap = dp(4f)
        val step = dotR * 2 + gap
        accentPaint.color = if (dark) MARK_DK else MARK
        for (i in 0 until 3) {
            val phase = (t / 1.5f + i * (0.2f / 1.5f)) * 2f * Math.PI.toFloat()
            val s = 0.5f + 0.5f * sin(phase)
            val dy = dp(1.5f) - dp(4f) * s
            accentPaint.alpha = ((0.4f + 0.6f * s) * 255).toInt()
            canvas.drawCircle(cx + (i - 1) * step, cy + dy, dotR, accentPaint)
        }
        accentPaint.alpha = 255

        // Progress ring: a faint full track and the share done, from twelve o'clock.
        val target = DictationStatus.progress.value
        shownProgress += (target - shownProgress) * 0.12f
        val inset = dp(2.5f)
        scratch.set(content.left + inset, content.top + inset, content.right - inset, content.bottom - inset)
        ringPaint.strokeWidth = dp(2.5f)
        ringPaint.color = if (dark) MARK_DK else MARK
        ringPaint.alpha = 46
        canvas.drawArc(scratch, 0f, 360f, false, ringPaint)
        ringPaint.alpha = 255
        if (shownProgress > 0.005f) canvas.drawArc(scratch, -90f, 360f * shownProgress, false, ringPaint)
    }

    /** Inserted. Pops once, draws the check in, and [BubbleService] returns it to idle. */
    private fun drawInserted(canvas: Canvas, t: Float) {
        val save = canvas.save()
        canvas.scale(pop(t), pop(t), content.centerX(), content.centerY())
        fillPaint.shader = null
        fillPaint.color = GREEN
        shadow(10f, 5f, 0x8C2E6B3E.toInt())
        roundRect(canvas, content, fillPaint)
        fillPaint.clearShadowLayer()

        // Check, from the design's 24-unit viewBox rendered at 22dp, drawn in over 0.35s
        // starting 0.08s in — so the shape lands after the pop, not during it.
        val size = dp(22f)
        val ox = content.centerX() - size / 2f
        val oy = content.centerY() - size / 2f
        val u = size / 24f
        checkPath.reset()
        checkPath.moveTo(ox + 4.5f * u, oy + 12.5f * u)
        checkPath.lineTo(ox + 9.5f * u, oy + 17.5f * u)
        checkPath.lineTo(ox + 19.5f * u, oy + 7f * u)
        val drawT = ((t - 0.08f) / 0.35f).coerceIn(0f, 1f)
        checkPaint.color = CREAM
        pathMeasure.setPath(checkPath, false)
        checkSegment.reset()
        pathMeasure.getSegment(0f, pathMeasure.length * drawT, checkSegment, true)
        canvas.drawPath(checkSegment, checkPaint)
        canvas.restoreToCount(save)
    }

    /**
     * Copied. The one state that says something in words, because it is the one state the user
     * has to act on: the text is not where they were looking. See
     * [BubbleService.showClipboardFallback] for why the bubble carries this and a toast cannot.
     */
    private fun drawCopied(canvas: Canvas, t: Float) {
        val save = canvas.save()
        canvas.scale(pop(t), pop(t), content.centerX(), content.centerY())
        fillPaint.shader = null
        fillPaint.color = if (dark) COPIED_BG_DK else COPIED_BG_LIGHT
        shadow(10f, 5f, if (dark) 0x99000000.toInt() else 0x801A1622.toInt())
        roundRect(canvas, content, fillPaint)
        fillPaint.clearShadowLayer()

        val text = pillLabel
        labelPaint.color = if (dark) COPIED_TEXT_DK else COPIED_TEXT_LIGHT
        val baseSize = dp(13f)
        labelPaint.textSize = baseSize
        val showIcon = pillShowIcon && clipboard != null
        val iconSize = if (showIcon) dp(17f) else 0f
        val gap = if (showIcon) dp(7f) else 0f
        val maxTextW = (content.width() - dp(18f) - iconSize - gap).coerceAtLeast(dp(24f))
        var textW = labelPaint.measureText(text)
        if (textW > maxTextW && textW > 0f) {
            labelPaint.textSize = (baseSize * (maxTextW / textW)).coerceAtLeast(dp(10f))
            textW = labelPaint.measureText(text)
        }
        var x = content.centerX() - (iconSize + gap + textW) / 2f
        if (showIcon) {
            clipboard?.let { c ->
                val top = (content.centerY() - iconSize / 2f).toInt()
                c.setBounds(x.toInt(), top, (x + iconSize).toInt(), top + iconSize.toInt())
                c.setTint(if (dark) COPIED_ICON_DK else COPIED_ICON_LIGHT)
                c.draw(canvas)
            }
            x += iconSize + gap
        }
        val fm = labelPaint.fontMetrics
        canvas.drawText(text, x, content.centerY() - (fm.ascent + fm.descent) / 2f, labelPaint)
        labelPaint.textSize = baseSize
        canvas.restoreToCount(save)
    }

    /** When the Auto Enter countdown ends ([SystemClock.uptimeMillis]) and how long it is. */
    private var enterEndsAt = 0L
    private var enterTotalMs = 1L

    fun setEnterCountdown(endsAt: Long, totalMs: Long) {
        enterEndsAt = endsAt
        enterTotalMs = totalMs.coerceAtLeast(1L)
        invalidate()
    }

    /** Auto Enter counting down: the inserted disc with a return arrow and a draining ring. */
    private fun drawEnterPending(canvas: Canvas, t: Float) {
        val save = canvas.save()
        canvas.scale(pop(t), pop(t), content.centerX(), content.centerY())
        fillPaint.shader = null
        fillPaint.color = GREEN
        shadow(10f, 5f, 0x8C2E6B3E.toInt())
        roundRect(canvas, content, fillPaint)
        fillPaint.clearShadowLayer()

        // Return arrow (⏎) from a 24-unit viewBox at 22dp: down the right, along to the left, head.
        val size = dp(22f)
        val ox = content.centerX() - size / 2f
        val oy = content.centerY() - size / 2f
        val u = size / 24f
        checkPath.reset()
        checkPath.moveTo(ox + 18.5f * u, oy + 6f * u)
        checkPath.lineTo(ox + 18.5f * u, oy + 11.5f * u)
        checkPath.quadTo(ox + 18.5f * u, oy + 14.5f * u, ox + 15.5f * u, oy + 14.5f * u)
        checkPath.lineTo(ox + 6f * u, oy + 14.5f * u)
        checkPath.moveTo(ox + 9.5f * u, oy + 11f * u)
        checkPath.lineTo(ox + 6f * u, oy + 14.5f * u)
        checkPath.lineTo(ox + 9.5f * u, oy + 18f * u)
        checkPaint.color = CREAM
        canvas.drawPath(checkPath, checkPaint)

        // What is left of the wait, from twelve o'clock, shrinking clockwise.
        val left = ((enterEndsAt - SystemClock.uptimeMillis()).toFloat() / enterTotalMs).coerceIn(0f, 1f)
        val inset = dp(2.5f)
        scratch.set(content.left + inset, content.top + inset, content.right - inset, content.bottom - inset)
        ringPaint.strokeWidth = dp(2.5f)
        ringPaint.color = CREAM
        ringPaint.alpha = 60
        canvas.drawArc(scratch, 0f, 360f, false, ringPaint)
        ringPaint.alpha = 255
        if (left > 0.005f) canvas.drawArc(scratch, -90f + 360f * (1f - left), 360f * left, false, ringPaint)
        canvas.restoreToCount(save)
    }

    /** The design's `bw-pop`: 0.82 -> 1.08 -> 1 over 0.32s. */
    private fun pop(t: Float): Float {
        if (t >= 0.32f) return 1f
        val p = t / 0.32f
        return if (p < 0.6f) 0.82f + (1.08f - 0.82f) * (p / 0.6f)
        else 1.08f + (1f - 1.08f) * ((p - 0.6f) / 0.4f)
    }
}
