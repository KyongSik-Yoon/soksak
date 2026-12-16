package com.voicerewriter

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat

/**
 * 버블을 길게 누르거나 위로 휙 밀면 열리는 컴팩트 퀵 컨트롤 카드.
 *
 * 2열 퀵 토글 타일, 2열 음성 모델 칩(헤더 우측에 관리 링크 통합), 하단 2분할 직전 작업 바로
 * 세로 점유를 최소화하면서도 ON/OFF·활성 모델을 색과 테두리로 즉시 인지할 수 있게 구성한다.
 * FLAG_NOT_FOCUSABLE 오버레이라 대상 앱의 포커스·키보드를 빼앗지 않으며, 바깥 터치나
 * 무조작 6초 후 자동으로 닫힌다.
 */
class ModelPicker(
    private val context: Context,
    private val wm: WindowManager,
    private val overlayType: Int,
) {
    data class Item(val id: String, val label: String, val badge: String)

    private data class ToggleSpec(
        val icon: Int,
        val label: String,
        val value: String,
        val tint: Int,
        val on: Boolean,
        val onClick: () -> Unit,
    )

    private var root: View? = null
    private val handler = Handler(Looper.getMainLooper())
    private val autoClose = Runnable { dismiss() }

    val isShowing: Boolean get() = root != null

    /**
     * 버블 옆([anchorLeft]..[anchorRight], 세로 중심 [anchorCy])에 퀵 컨트롤 카드를 띄운다.
     * 왼쪽 도킹이면 버블 오른쪽에, 오른쪽 도킹이면 버블 왼쪽에 열린다.
     */
    fun show(
        items: List<Item>,
        currentId: String,
        dark: Boolean,
        anchorLeft: Int,
        anchorRight: Int,
        anchorCy: Int,
        dockedLeft: Boolean,
        screenW: Int,
        screenH: Int,
        onPick: (String) -> Unit,
        onMore: () -> Unit,
        quiet: Boolean = false,
        onQuiet: ((Boolean) -> Unit)? = null,
        voiceIsolation: Boolean = false,
        onVoiceIsolation: ((Boolean) -> Unit)? = null,
        /** The "Send to PC" mode ([PcLink.MODES]); null hides the tile (no PC set up). */
        pcSend: String? = null,
        onPcSend: () -> Unit = {},
        /** What the PC does with the text ([Settings.pcType]); shows in the PC sub-bar while sending. */
        pcType: Boolean = false,
        onPcType: () -> Unit = {},
        /** Active PC profile name when 2+ profiles are saved; null hides the chip. */
        pcProfileName: String? = null,
        onPcProfile: () -> Unit = {},
        /** Auto Enter delay in seconds ([Settings.autoEnterSeconds]); null hides the tile. */
        autoEnter: Double? = null,
        onAutoEnter: () -> Unit = {},
        /** 직전 받아쓰기 단어 교정 진입점(최근 받아쓰기가 있을 때만 표시). */
        onFixLast: (() -> Unit)? = null,
        /** 직전 삽입 텍스트 되돌리기 진입점(최근 받아쓰기가 있을 때만 표시). */
        onUndoLast: (() -> Unit)? = null,
    ) {
        dismiss()
        val ink = if (dark) CREAM else INK
        val sub = if (dark) SUB_DK else SUB
        val accent = if (dark) MARK_DK else MARK
        val font = runCatching { ResourcesCompat.getFont(context, R.font.mulish_semibold) }.getOrNull()
        val cardWidthPx = minOf(dp(CARD_WIDTH_DP), (screenW - dp(24)).coerceAtLeast(dp(200)))

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(if (dark) SURFACE_DK else SURFACE)
                setStroke(dp(1), if (dark) EDGE_DK else EDGE)
            }
            elevation = dp(8).toFloat()
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) =
                    outline.setRoundRect(0, 0, view.width, view.height, dp(18).toFloat())
            }
        }

        // 1. 상단 2열 퀵 토글 타일 그리드 (ON 상태는 기능 고유 색 틴트 + 테두리로 즉시 인지)
        val toggles = buildList {
            if (onQuiet != null) {
                val tint = if (dark) QUIET_DK else QUIET
                add(ToggleSpec(
                    icon = R.drawable.ic_menu_quiet,
                    label = tr("Quiet mode"),
                    value = tr(if (quiet) "On" else "Off"),
                    tint = tint,
                    on = quiet,
                    onClick = { dismiss(); onQuiet(!quiet) },
                ))
            }
            if (onVoiceIsolation != null) {
                val tint = if (dark) VOICE_LOCK_DK else VOICE_LOCK
                add(ToggleSpec(
                    icon = R.drawable.ic_menu_voice_lock,
                    label = tr("Isolate my voice"),
                    value = tr(if (voiceIsolation) "On" else "Off"),
                    tint = tint,
                    on = voiceIsolation,
                    onClick = { dismiss(); onVoiceIsolation(!voiceIsolation) },
                ))
            }
            if (pcSend != null) {
                val on = pcSend != PcLink.OFF
                add(ToggleSpec(
                    icon = R.drawable.ic_menu_pc,
                    label = tr("Send to PC"),
                    value = tr(PcLink.label(pcSend)),
                    tint = accent,
                    on = on,
                    onClick = { dismiss(); onPcSend() },
                ))
            }
            if (autoEnter != null) {
                val on = autoEnter > 0.0
                val value = if (on) trf("%ss", "%.1f".format(autoEnter).removeSuffix(".0")) else tr("Off")
                add(ToggleSpec(
                    icon = R.drawable.ic_menu_enter,
                    label = tr("Auto Enter"),
                    value = value,
                    tint = accent,
                    on = on,
                    onClick = { dismiss(); onAutoEnter() },
                ))
            }
        }

        if (toggles.isNotEmpty()) {
            // 두 칸짜리 타일의 글자 폭: 카드 − 카드 패딩 − 칸 사이, 반으로 나눠 타일 패딩·아이콘을 뺀다.
            val tileTextPx = (cardWidthPx - dp(10) * 2 - dp(6)) / 2 - dp(10) - dp(8) - dp(18) - dp(8)
            // 타일마다 따로 줄이면 옆 타일과 글자 크기가 달라진다: 가장 좁게 나온 크기를 모두에 쓴다.
            val bold = Typeface.create(font, Typeface.BOLD)
            val tileTextSizePx = toggles.minOf { spec ->
                minOf(
                    fittedTextPx(spec.label, font, 11.5f, tileTextPx),
                    fittedTextPx(spec.value, if (spec.on) bold else font, 11.5f, tileTextPx),
                )
            }
            addTwoColumnGrid(card, toggles.size, gapDp = 6) { index ->
                val spec = toggles[index]
                toggleTile(spec, dark, ink, sub, font, tileTextSizePx)
            }
        }

        // 1.5 조건부 PC 서브 바 (PC 전송이 켜졌거나 2개 이상 프로필이 있을 때만 슬림 1줄)
        val pcSending = pcSend != null && pcSend != PcLink.OFF
        if (pcSend != null && (pcProfileName != null || pcSending)) {
            val subBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            }
            if (pcProfileName != null) {
                subBar.addView(
                    slimChip(
                        icon = R.drawable.ic_menu_pc,
                        label = pcProfileName,
                        tint = if (pcSending) accent else sub,
                        highlighted = pcSending,
                        dark = dark,
                        ink = ink,
                        font = font,
                    ) { dismiss(); onPcProfile() },
                    LinearLayout.LayoutParams(0, dp(32), 1f).apply {
                        if (pcSending) marginEnd = dp(6)
                    },
                )
            }
            if (pcSending) {
                val icon = if (pcType) R.drawable.ic_menu_keyboard else R.drawable.ic_clipboard
                subBar.addView(
                    slimChip(
                        icon = icon,
                        label = tr(PcLink.actionLabel(pcType)),
                        tint = if (pcType) accent else sub,
                        highlighted = pcType,
                        dark = dark,
                        ink = ink,
                        font = font,
                    ) { dismiss(); onPcType() },
                    LinearLayout.LayoutParams(0, dp(32), 1f),
                )
            }
            card.addView(subBar)
        }

        if (toggles.isNotEmpty()) card.addView(divider(dark))

        // 2. 중단: 음성 모델 헤더(우측에 "관리 ›" 통합) + 2열 컴팩트 모델 칩
        val modelHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(6))
        }
        modelHeader.addView(
            TextView(context).apply {
                text = tr("Speech model")
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(sub)
                typeface = font
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        modelHeader.addView(
            TextView(context).apply {
                text = "${tr("Manage")} ›"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(accent)
                typeface = Typeface.create(font, Typeface.BOLD)
                setPadding(dp(8), dp(2), dp(2), dp(2))
                isClickable = true
                setOnClickListener { dismiss(); onMore() }
                keepAliveOnTouch()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        card.addView(modelHeader)

        if (items.isNotEmpty()) {
            addTwoColumnGrid(card, items.size, gapDp = 6) { index ->
                val item = items[index]
                val active = item.id == currentId
                modelChip(item, active, dark, ink, accent, font) {
                    dismiss()
                    if (!active) onPick(item.id)
                }
            }
        }
        if (items.size <= 1) {
            card.addView(TextView(context).apply {
                text = tr("Download more in Settings")
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(sub)
                setPadding(dp(4), dp(5), dp(4), 0)
            })
        }

        // 3. 하단: 직전 작업 2분할 컴팩트 액션바 (단 1줄)
        if (onFixLast != null || onUndoLast != null) {
            card.addView(divider(dark))
            val actionBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            if (onFixLast != null) {
                actionBar.addView(
                    slimChip(
                        icon = R.drawable.ic_edit,
                        label = tr("Fix last word"),
                        tint = sub,
                        highlighted = false,
                        dark = dark,
                        ink = ink,
                        font = font,
                    ) { dismiss(); onFixLast() },
                    LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                        if (onUndoLast != null) marginEnd = dp(6)
                    },
                )
            }
            if (onUndoLast != null) {
                actionBar.addView(
                    slimChip(
                        icon = R.drawable.ic_close,
                        label = tr("Undo"),
                        tint = sub,
                        highlighted = false,
                        dark = dark,
                        ink = ink,
                        font = font,
                    ) { dismiss(); onUndoLast() },
                    LinearLayout.LayoutParams(0, dp(34), 1f),
                )
            }
            card.addView(actionBar)
        }

        // 그림자 여유. 카드 그림자(elevation 8dp)는 옆으로 13dp쯤 번지고 아래로는 화면 위치에 따라
        // 더 내려간다. 여유가 사방 8dp + clipToPadding 기본값(true)이던 때는 그림자가 패딩에서 잘려
        // 둥근 모서리 바깥 네 귀퉁이에만 회색 쐐기로 남았고, 클립만 풀면 창 가장자리에서 직선으로
        // 끊겼다(에뮬레이터 캡처, 2026-12-10). 카드와 버블 사이 간격(8dp)은 아래 위치 계산이 지킨다.
        val gap = dp(8) // 카드와 버블·화면 가장자리 사이
        // 버블 쪽 여유는 버블 원에 닿기 직전까지만(기준점이 원에서 4dp 밖이라 gap + 4dp): 창이
        // 버블을 덮으면 그 자리를 누른 손가락을 메뉴가 가져간다.
        val padNear = minOf(dp(SHADOW_SIDE_DP), gap + dp(4))
        val padLeft = if (dockedLeft) padNear else dp(SHADOW_SIDE_DP)
        val padRight = if (dockedLeft) dp(SHADOW_SIDE_DP) else padNear
        val padTop = dp(SHADOW_TOP_DP)
        val padBottom = dp(SHADOW_BOTTOM_DP)
        val frame = LinearLayout(context).apply {
            clipToPadding = false
            clipChildren = false
            setPadding(padLeft, padTop, padRight, padBottom)
            addView(card, LinearLayout.LayoutParams(cardWidthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
            setOnTouchListener { _, e ->
                // 그림자 여유 자리는 창 안이라 ACTION_OUTSIDE가 안 온다: 거기를 눌러도 바깥처럼 닫는다.
                val inShadowRoom = e.action == MotionEvent.ACTION_DOWN &&
                    (e.x < card.left || e.x > card.right || e.y < card.top || e.y > card.bottom)
                if (e.action == MotionEvent.ACTION_OUTSIDE || inShadowRoom) dismiss()
                false
            }
        }
        frame.measure(
            View.MeasureSpec.makeMeasureSpec(cardWidthPx + padLeft + padRight, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.UNSPECIFIED,
        )
        val w = frame.measuredWidth
        val h = frame.measuredHeight
        val cardH = h - padTop - padBottom

        val p = WindowManager.LayoutParams(
            w,
            h,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // 창이 아니라 카드를 기준으로 놓는다: 그림자 여유는 화면 밖으로 나가도 된다(NO_LIMITS).
            val cardX = (if (dockedLeft) anchorRight + gap else anchorLeft - gap - cardWidthPx)
                .coerceIn(gap, maxOf(gap, screenW - cardWidthPx - gap))
            val cardY = (anchorCy - cardH / 2).coerceIn(dp(32), maxOf(dp(32), screenH - cardH - dp(32)))
            x = cardX - padLeft
            y = cardY - padTop
        }
        try {
            wm.addView(frame, p)
            root = frame
            handler.postDelayed(autoClose, AUTO_CLOSE_MS)
        } catch (e: Exception) {
            android.util.Log.e("ModelPicker", "addView failed", e)
        }
    }

    fun dismiss() {
        handler.removeCallbacks(autoClose)
        root?.let { v -> try { wm.removeView(v) } catch (_: Exception) {} }
        root = null
    }

    /** 2열 그리드 행을 추가한다. 항목 수가 홀수면 마지막 항목은 1열 전체 폭을 차지해 빈 칸을 없앤다. */
    private fun addTwoColumnGrid(parent: LinearLayout, count: Int, gapDp: Int, createItem: (Int) -> View) {
        var i = 0
        while (i < count) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (i > 0) topMargin = dp(gapDp)
                }
            }
            val hasRight = i + 1 < count
            row.addView(
                createItem(i),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (hasRight) marginEnd = dp(gapDp)
                },
            )
            if (hasRight) {
                row.addView(
                    createItem(i + 1),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
            }
            parent.addView(row)
            i += 2
        }
    }

    /** Quick Settings 스타일 2열 토글 타일: ON일 때 기능 고유 색 틴트·테두리로 불이 들어온다. */
    private fun toggleTile(
        spec: ToggleSpec,
        dark: Boolean,
        ink: Int,
        sub: Int,
        font: Typeface?,
        textSizePx: Float,
    ): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        setPadding(dp(10), dp(7), dp(8), dp(7))
        background = tileBackground(dark, highlighted = spec.on, tint = spec.tint, radiusDp = 12)
        isClickable = true
        setOnClickListener { spec.onClick() }
        keepAliveOnTouch()

        addView(ImageView(context).apply {
            setImageResource(spec.icon)
            setColorFilter(if (spec.on) spec.tint else sub)
        }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(8) })

        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        col.addView(TextView(context).apply {
            text = spec.label
            setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx)
            setTextColor(if (spec.on) ink else sub)
            typeface = font
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        col.addView(TextView(context).apply {
            text = spec.value
            setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx)
            setTextColor(if (spec.on) spec.tint else withAlpha(sub, 0xCC))
            typeface = if (spec.on) Typeface.create(font, Typeface.BOLD) else font
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    /**
     * 타일 폭은 dp 고정인데 글자는 sp라, 글꼴을 키운 폰에서는 이름이 "조용히 말…"로 잘렸다(1.3배
     * 에뮬레이터 캡처; 계산으로는 1.1배부터). 사용자가 고른 크기로 재 보고, 안 들어가면 들어갈
     * 때까지만 줄인다. 글꼴을 키우지 않은 크기([sp] 그대로의 dp) 아래로는 안 내려간다 — 그래도
     * 넘치면 전처럼 말줄임.
     */
    private fun fittedTextPx(text: String, typeface: Typeface?, sp: Float, maxWidthPx: Int): Float {
        val dm = context.resources.displayMetrics
        val wanted = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, dm)
        val floor = minOf(wanted, sp * dm.density)
        val width = android.text.TextPaint().apply { this.typeface = typeface; textSize = wanted }.measureText(text)
        return if (width <= maxWidthPx) wanted else (wanted * maxWidthPx / width).coerceAtLeast(floor)
    }

    /** 2열 컴팩트 음성 모델 선택 칩: 배지 + 간결 모델명, 활성 모델은 보라 틴트·테두리 강조. */
    private fun modelChip(
        item: Item,
        active: Boolean,
        dark: Boolean,
        ink: Int,
        accent: Int,
        font: Typeface?,
        onClick: () -> Unit,
    ): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(38)
        setPadding(dp(8), dp(6), dp(8), dp(6))
        background = tileBackground(dark, highlighted = active, tint = accent, radiusDp = 10, activeStrokeDp = 1.5f)
        isClickable = true
        setOnClickListener { onClick() }
        keepAliveOnTouch()

        addView(TextView(context).apply {
            text = item.badge
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(if (active) CREAM else accent)
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                if (active) setColor(MARK) else setStroke(dp(1), withAlpha(accent, 0xAA))
            }
            minWidth = dp(22)
            setPadding(dp(4), dp(1), dp(4), dp(1))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(6)
        })

        addView(TextView(context).apply {
            text = compactModelLabel(item.label)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(if (active) ink else withAlpha(ink, 0xCC))
            typeface = if (active) Typeface.create(font, Typeface.BOLD) else font
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    /** 하단 액션바·PC 서브 바용 슬림 칩 버튼. */
    private fun slimChip(
        icon: Int,
        label: String,
        tint: Int,
        highlighted: Boolean,
        dark: Boolean,
        ink: Int,
        font: Typeface?,
        onClick: () -> Unit,
    ): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(8), 0, dp(8), 0)
        background = tileBackground(dark, highlighted = highlighted, tint = tint, radiusDp = 10)
        isClickable = true
        setOnClickListener { onClick() }
        keepAliveOnTouch()

        addView(ImageView(context).apply {
            setImageResource(icon)
            setColorFilter(tint)
        }, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(5) })

        addView(TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(if (highlighted) tint else ink)
            typeface = if (highlighted) Typeface.create(font, Typeface.BOLD) else font
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
    }

    private fun tileBackground(
        dark: Boolean,
        highlighted: Boolean,
        tint: Int,
        radiusDp: Int,
        activeStrokeDp: Float = 1f,
    ): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        if (highlighted) {
            setColor(withAlpha(tint, if (dark) 0x2E else 0x1E))
            setStroke(
                (activeStrokeDp * context.resources.displayMetrics.density).toInt().coerceAtLeast(1),
                withAlpha(tint, if (dark) 0x8C else 0x6E),
            )
        } else {
            setColor(if (dark) TILE_DK else TILE)
            setStroke(dp(1), if (dark) TILE_EDGE_DK else TILE_EDGE)
        }
    }

    private fun View.keepAliveOnTouch() {
        setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> handler.removeCallbacks(autoClose)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // 클릭으로 dismiss()되면 즉시 취소되고, 취소·드래그 이탈 시 자동 닫힘 타이머를 복원한다.
                    if (isShowing) {
                        handler.removeCallbacks(autoClose)
                        handler.postDelayed(autoClose, AUTO_CLOSE_MS)
                    }
                }
            }
            false
        }
    }

    private fun divider(dark: Boolean): View =
        View(context).apply {
            setBackgroundColor(withAlpha(if (dark) EDGE_DK else EDGE, 0x99))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
        }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    internal companion object {
        const val AUTO_CLOSE_MS = 6000L
        const val CARD_WIDTH_DP = 268
        // Room around the card for its shadow, which falls mostly below it.
        const val SHADOW_SIDE_DP = 16
        const val SHADOW_TOP_DP = 10
        const val SHADOW_BOTTOM_DP = 28
        private val FUTO_TAG_REGEX = Regex("\\s*\\(FUTO\\)\\s*", RegexOption.IGNORE_CASE)
        private val PAREN_TAG_REGEX = Regex("\\s*\\(([^)]+)\\)\\s*")

        /**
         * 2열 칩 폭에 깔끔하게 들어가도록 긴 모델명을 핵심 이름만 남게 줄인다.
         * - "Small ACFT (FUTO)" -> "Small ACFT"
         * - "Large v3 Turbo (NPU)" -> "Turbo NPU"
         * - "Large v3 Turbo ACFT q4_0" -> "Turbo q4"
         * - "Medium (NPU)" -> "Medium NPU"
         */
        fun compactModelLabel(label: String): String {
            val trimmed = label.trim()
            return when {
                trimmed.startsWith("Large v3 Turbo", ignoreCase = true) && trimmed.contains("NPU", ignoreCase = true) ->
                    "Turbo NPU"
                trimmed.startsWith("Large v3 Turbo", ignoreCase = true) && trimmed.contains("q4", ignoreCase = true) ->
                    "Turbo q4"
                trimmed.startsWith("Small ACFT", ignoreCase = true) ->
                    "Small ACFT"
                trimmed.startsWith("Medium", ignoreCase = true) && trimmed.contains("NPU", ignoreCase = true) ->
                    "Medium NPU"
                trimmed.startsWith("Cohere 2 Nano", ignoreCase = true) && trimmed.contains("int4", ignoreCase = true) ->
                    "Cohere int4"
                trimmed.startsWith("Cohere 2 Nano", ignoreCase = true) && trimmed.contains("int8", ignoreCase = true) ->
                    "Cohere int8"
                trimmed.startsWith("Cohere 2 Nano", ignoreCase = true) && trimmed.contains("NPU", ignoreCase = true) ->
                    "Cohere NPU"
                else -> trimmed
                    .replace(FUTO_TAG_REGEX, "")
                    .replace(PAREN_TAG_REGEX, " $1")
                    .trim()
            }
        }

        // The bubble's palette (BubbleView).
        const val SURFACE = 0xFFFDFCFE.toInt()
        const val EDGE = 0xFFDCD5E6.toInt()
        const val SURFACE_DK = 0xFF282233.toInt()
        const val EDGE_DK = 0xFF4A4258.toInt()
        // 타일 내부 은은한 면·테두리.
        const val TILE = 0xFFF3EFF9.toInt()
        const val TILE_EDGE = 0xFFE5DFEE.toInt()
        const val TILE_DK = 0xFF332B42.toInt()
        const val TILE_EDGE_DK = 0xFF463D57.toInt()
        const val MARK = 0xFF6E56A8.toInt()
        const val MARK_DK = 0xFFBBA6EE.toInt()
        // Quiet mode's rose (BubbleView's badge).
        const val QUIET = 0xFFB4608E.toInt()
        const val QUIET_DK = 0xFFE8A3C6.toInt()
        // Voice isolation's sage green (BubbleView's badge).
        const val VOICE_LOCK = 0xFF2E7D5B.toInt()
        const val VOICE_LOCK_DK = 0xFF88CFAF.toInt()
        const val INK = 0xFF2E2A38.toInt()
        const val SUB = 0xFF6B6478.toInt()
        const val SUB_DK = 0xFFC5BDD3.toInt()
        const val CREAM = 0xFFF7F5FB.toInt()
    }
}
