package com.voicerewriter

import android.view.inputmethod.EditorInfo

/**
 * Auto Enter ([Settings.autoEnterSeconds]): after a dictation is inserted on the phone the bubble
 * counts down, and unless the user taps it or types, [OpenWisprAccessibilityService] presses
 * Enter in the same field. The decisions that need no device live here.
 *
 * "Enter" means "send what I said": the field's IME action first (search boxes, single-line
 * chats), and when that leaves the text sitting in the field (multi-line composers such as chat
 * apps usually ignore it or add a newline) the send button next to the field.
 */
object AutoEnter {
    /**
     * Text changes in the target app this soon after arming are our own insert landing (SET_TEXT,
     * the cursor move, the refocus click), not the user typing, and must not cancel.
     */
    const val TYPING_GRACE_MS = 700L

    /** How long after the IME action to look at the field again to see whether it was sent. */
    const val VERIFY_MS = 450L

    enum class Outcome {
        /** The dictated text left the field: sent, or the screen moved on. */
        SENT,

        /** The field gained a line break: the app took Enter as a newline. */
        NEWLINE,

        /** Nothing changed. */
        NOTHING,
    }

    /**
     * 자동 엔터를 무장해도 되는지 판정한다.
     * [autoEnterMs]가 0 이하이거나 [packageName]이 비어 있거나 [excludedPackages]에 포함(대소문자 무시)되면 false.
     */
    fun shouldArm(autoEnterMs: Long, packageName: String?, excludedPackages: Set<String>): Boolean {
        if (autoEnterMs <= 0L) return false
        val pkg = packageName?.trim()?.lowercase().orEmpty()
        if (pkg.isEmpty()) return false
        return excludedPackages.none { it.trim().lowercase() == pkg }
    }

    /** Whether the dictated text is still in the field, so Enter would send it and not something else. */
    fun stillThere(fieldText: String, inserted: String): Boolean {
        val said = inserted.trim()
        return said.isNotEmpty() && fieldText.contains(said)
    }

    /** What pressing Enter did, from the field's text [before] and [after] it. */
    fun judge(before: String, after: String, inserted: String): Outcome {
        if (stillThere(before, inserted) && !stillThere(after, inserted)) return Outcome.SENT
        if (after.count { it == '\n' } > before.count { it == '\n' }) return Outcome.NEWLINE
        return Outcome.NOTHING
    }

    /**
     * [judge] for a field that reports only part of its text, so the dictated text cannot be looked
     * for: by its cursor. No longer reporting less than it holds ([stillPartial] false) means the
     * long text left it; a cursor that moved on is the newline; otherwise nothing happened.
     */
    fun judgeByCursor(cursorBefore: Int, cursorAfter: Int, stillPartial: Boolean): Outcome = when {
        !stillPartial -> Outcome.SENT
        cursorAfter > cursorBefore -> Outcome.NEWLINE
        else -> Outcome.NOTHING
    }

    private val SEND_WORDS = Regex("(?i)(\\bsend\\b|\\bsubmit\\b|보내기|전송|제출)")
    private val SEND_ID = Regex("(?i)(^|[/_.:])(send|submit)([_.]|button|btn|$)")
    private val NOT_SEND = Regex("(?i)(voice|audio|\\bmic|record|attach|sticker|emoji|camera|gif|음성|녹음|마이크|첨부|이모티콘|사진|카메라)")

    /**
     * A node's name for [isSendButton]: its content description, or on a button its text. A blank
     * description does not count, so an empty one cannot hide a name in the text (suspected for
     * Collie's "전송" on 2026-11-17, not confirmed). Text only on a button: a message's text is not a label.
     */
    fun buttonLabel(description: CharSequence?, text: CharSequence?, isButton: Boolean): String? =
        description?.toString()?.takeIf { it.isNotBlank() }
            ?: text?.toString()?.takeIf { isButton && it.isNotBlank() }

    /**
     * When no button says "send": among unnamed buttons, the one ending the field's row — its centre
     * within the field's height, starting at or after the field's end ([slack] px of overlap) — and the
     * last of them. Chrome gives a toggle button (`aria-pressed`) neither description nor text, so
     * Collie's Send, `aria-label="전송"`, reached us nameless at the end of the composer row
     * (debug log, 2026-11-17). [boxes] are left, top, right, bottom; returns an index or null.
     */
    fun trailingButton(fieldTop: Int, fieldRight: Int, fieldBottom: Int, boxes: List<IntArray>, slack: Int): Int? {
        var best: Int? = null
        boxes.forEachIndexed { i, b ->
            val cy = (b[1] + b[3]) / 2
            if (cy < fieldTop || cy > fieldBottom || b[0] < fieldRight - slack) return@forEachIndexed
            if (best == null || b[2] > boxes[best!!][2]) best = i
        }
        return best
    }

    /** Longer than this is a sentence (a chat message saying "전송"), not a button's name. */
    const val MAX_LABEL = 20

    private val CANCEL_WORDS = Regex("(?i)^(취소|cancel|닫기|close)$")
    private val DESTRUCTIVE = Regex(
        "(?i)(삭제|지우|제거|버리|폐기|나가기|탈퇴|초기화|로그아웃|차단|신고|결제|구매|" +
            "delete|remove|discard|erase|clear|reset|leave|log ?out|sign ?out|block|report|\\bpay\\b|purchase|\\bbuy\\b)",
    )

    /**
     * When no button says "send": a form's own go-ahead, the one named button sharing a row with its
     * Cancel beside the field. agent world's new-session dialog ends in "취소 | 짓기" under the prompt,
     * and Enter there only adds a line (2026-11-25, user log). Exactly one Cancel and exactly one
     * other button on its row, or nothing: more than that is a toolbar, not a form. A button that
     * deletes, leaves or pays is never pressed unattended, whatever sits next to it. [labels] and
     * [boxes] (left, top, right, bottom) are the named buttons around the field; returns an index.
     */
    fun confirmButton(labels: List<String>, boxes: List<IntArray>, fieldTop: Int, fieldBottom: Int, reach: Int): Int? {
        val cancels = labels.indices.filter { CANCEL_WORDS.matches(labels[it].trim()) }
        val cancel = cancels.singleOrNull() ?: return null
        val c = boxes[cancel]
        if (!besideField(c[1], c[3], fieldTop, fieldBottom, reach)) return null
        val row = labels.indices.filter { i ->
            val cy = (boxes[i][1] + boxes[i][3]) / 2
            i != cancel && cy >= c[1] && cy <= c[3]
        }
        val i = row.singleOrNull() ?: return null
        val l = labels[i].trim()
        if (l.length > MAX_LABEL || NOT_SEND.containsMatchIn(l) || DESTRUCTIVE.containsMatchIn(l)) return null
        return i
    }

    /**
     * Whether a button's [label] (content description, or the text of a button) or [viewId]
     * (resource name) says it sends the message. Voice-message and attachment buttons say "send"
     * too and are excluded, and so is anything long enough to be prose.
     */
    fun isSendButton(label: String?, viewId: String?): Boolean {
        val l = label.orEmpty().trim().takeIf { it.length <= MAX_LABEL }.orEmpty()
        val id = viewId.orEmpty()
        if (NOT_SEND.containsMatchIn(l) || NOT_SEND.containsMatchIn(id)) return false
        return SEND_WORDS.containsMatchIn(l) || SEND_ID.containsMatchIn(id.substringAfter(":id/", id))
    }

    /**
     * Whether a button with vertical extent [top]..[bottom] sits beside a field spanning
     * [fieldTop]..[fieldBottom]: on its row or the toolbar row just under or over it, within
     * [reach] px. Keeps a message in the conversation above from passing for the send button.
     * [placeless]: a button off screen that reports no bounds, which only the search inside the
     * field's own composer looks at — taken as beside it.
     */
    fun besideField(top: Int, bottom: Int, fieldTop: Int, fieldBottom: Int, reach: Int, placeless: Boolean = false): Boolean {
        if (placeless) return true
        val cy = (top + bottom) / 2
        return cy >= fieldTop - reach && cy <= fieldBottom + reach
    }

    /** The field on screen to write into when none is selected, and whether Enter may follow. */
    class FieldPick(val index: Int, val enter: Boolean)

    /**
     * A send button matched beside a screen field: [buttonKey] identifies the physical button
     * (e.g. its screen bounds) so multiple fields near the same button compete by [distanceSq]
     * instead of both claiming it and cancelling each other out.
     */
    data class SendMatch(val buttonKey: String, val distanceSq: Long)

    private val BROWSER_ADDRESS_BAR_IDS = setOf(
        "url_bar",
        "location_bar",
        "search_box_text",
        "mozac_browser_toolbar_url_view",
        "url_field",
    )

    /** 브라우저 상단 주소창 등 웹 본문 입력란이 아닌 크롬/브라우저 자체 입력창 여부. */
    fun isBrowserAddressBar(viewId: String?): Boolean {
        val id = viewId?.substringAfter(":id/", "")?.lowercase().orEmpty()
        return id.isNotEmpty() && id in BROWSER_ADDRESS_BAR_IDS
    }

    /**
     * With the bubble always shown and the keyboard down, a dictation goes into the text field on
     * screen. One field: that one, and Auto Enter may send it. Several: the only one with a send
     * button beside it (a chat composer under a search box), text only — the user did not pick it,
     * and sending to the wrong field cannot be taken back. Still ambiguous: none (clipboard).
     * [hasSend] is asked only when there are several.
     */
    fun pickField(count: Int, hasSend: (Int) -> Boolean): FieldPick? {
        if (count <= 0) return null
        if (count == 1) return FieldPick(0, enter = true)
        val withSend = (0 until count).filter(hasSend)
        return if (withSend.size == 1) FieldPick(withSend[0], enter = false) else null
    }

    /**
     * 여러 입력창이 같은 전송 버튼([SendMatch.buttonKey])을 중복 매칭할 때 각 전송 버튼을
     * 가장 가까운 입력창 1개에만 귀속시켜(동률이면 귀속 안 함) 유일한 승자를 고른다.
     */
    fun pickFieldBySend(matches: List<SendMatch?>): FieldPick? {
        val count = matches.size
        if (count <= 0) return null
        if (count == 1) return FieldPick(0, enter = true)
        val byButton = LinkedHashMap<String, MutableList<Pair<Int, Long>>>()
        matches.forEachIndexed { idx, m ->
            if (m != null) byButton.getOrPut(m.buttonKey) { mutableListOf() }.add(idx to m.distanceSq)
        }
        val winners = mutableListOf<Int>()
        for ((_, claimants) in byButton) {
            val minDist = claimants.minOf { it.second }
            val closest = claimants.filter { it.second == minDist }
            if (closest.size == 1) winners += closest[0].first
        }
        return if (winners.size == 1) FieldPick(winners[0], enter = false) else null
    }

    /**
     * The editor action to perform through the input connection for a field with [imeOptions],
     * or null to send an Enter key instead (terminals, multi-line editors, fields asking for no
     * Enter action).
     */
    fun editorActionFor(imeOptions: Int): Int? {
        if (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return null
        return when (val a = imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_SEARCH,
            EditorInfo.IME_ACTION_SEND, EditorInfo.IME_ACTION_DONE -> a
            else -> null
        }
    }
}
