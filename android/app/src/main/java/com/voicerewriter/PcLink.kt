package com.voicerewriter

import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** 저장된 PC 연결 프로필. */
data class PcProfile(
    val id: String,
    val name: String,
    val host: String,
    val code: String,
    val type: Boolean = false,
    val enter: Boolean = false,
)

/**
 * Sends a finished dictation to a computer running `soksak-daemon` (the `daemon/` folder of
 * this repository), which puts it on that computer's clipboard.
 *
 * Off unless the user set an address and a pairing code and picked a mode; then one short TCP
 * request per dictation, straight to that computer. No relay and no account. The connection is
 * not encrypted by us: the daemon only answers Tailscale peers, and Tailscale is WireGuard.
 *
 * A raw socket rather than OkHttp: the request is one line and the text, and Android refuses
 * cleartext HTTP to an address like 100.x by default, which no unit test would have shown.
 *
 * Wire format (see `daemon/src/lib.rs`): `SOKSAK/1 <code> <byte length>[ type][ enter]\n<text>`,
 * answered with `OK`, `OK clipboard`, `OK typed`, or `ERR <reason>`. A length of 0 only checks
 * the code.
 *
 * The text always lands on the PC's clipboard. `type` ([Settings.pcType]) asks the PC to type it
 * into the focused window as well, and `enter` ([Settings.pcEnter]) asks for Enter afterward.
 * Whether typing/Enter is allowed is the PC's decision (`allow_type` / `allow_enter` in its config,
 * off by default); a PC that doesn't allow typing answers `OK clipboard`, and one that types but
 * refuses Enter answers `OK typed`.
 */
object PcLink {
    const val OFF = "off"
    /** Insert on the phone as usual and send a copy to the PC. */
    const val BOTH = "both"
    /** Send to the PC; insert on the phone only if that fails. */
    const val PC_ONLY = "pc"
    val MODES = listOf(OFF, BOTH, PC_ONLY)

    const val DEFAULT_PORT = 48620
    private const val TAG = "PcLink"
    private const val CONNECT_MS = 2500
    private const val REPLY_MS = 5500
    /** Over everything, name lookup and 1 retry included: a PC that is off must not hold a dictation. */
    private const val SEND_MS = 7000L
    /** 잠금화면 기상 직후 Tailscale 재핸드셰이크 대응용 짧은 1회 재시도 지연. */
    private const val RETRY_DELAY_MS = 250L
    /** How long the phone's own "inserted" confirmation gets before the bubble says the PC failed. */
    private const val AFTER_INSERT_MS = 1700L
    /** 데몬 단일 응답 줄 최대 바이트(무제한 readLine OOM 방어). */
    internal const val MAX_REPLY_BYTES = 1024
    private val BRACKETED_HOST_RE = Regex("""^\[([^\]]+)](?::(\d+))?$""")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val main = Handler(Looper.getMainLooper())

    /** `soksak://pair?host=...&code=...[&name=...]` 페어링 링크 파싱 결과. */
    data class PairInfo(
        val host: String,
        val code: String,
        val name: String = "",
    )

    /** The mode in effect: [OFF] until both the address and the code are filled in. */
    fun mode(s: Settings): String =
        if (s.pcSend in MODES && s.pcHost.isNotBlank() && normalizeCode(s.pcCode).isNotEmpty()) s.pcSend else OFF

    /** Whether the address and code are filled in, whatever the mode. */
    fun configured(s: Settings): Boolean = mode(s.copy(pcSend = BOTH)) != OFF

    fun next(mode: String): String = MODES[(MODES.indexOf(mode) + 1).mod(MODES.size)]

    /** English label; wrap in `tr()`. */
    fun label(mode: String): String = when (mode) {
        BOTH -> "Phone and PC"
        PC_ONLY -> "PC only"
        else -> "This phone only"
    }

    /** The daemon prints `ABCDE-FGHJK`; however it is typed, the letters and digits are the code. */
    fun normalizeCode(code: String): String =
        code.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }.uppercase()

    /** `host`, `host:port`, an IPv6 literal, or `[ipv6]:port`. Null if it can't be an address. */
    fun address(input: String): Pair<String, Int>? {
        val t = input.trim()
        if (t.isEmpty() || t.any { it.isWhitespace() } || t.contains("://")) return null
        val bracketed = BRACKETED_HOST_RE.matchEntire(t)
        val (host, port) = when {
            bracketed != null -> bracketed.groupValues[1] to bracketed.groupValues[2]
            t.count { it == ':' } == 1 -> t.substringBefore(':') to t.substringAfter(':')
            else -> t to "" // a name, an IPv4 address, or a bare IPv6 literal
        }
        val p = if (port.isEmpty()) DEFAULT_PORT else port.toIntOrNull() ?: return null
        if (host.isEmpty() || host.contains('/') || p !in 1..65535) return null
        return host to p
    }

    /** `soksak://pair?host=<host>[:port]&code=<code>[&name=<name>]` 순수 파서. */
    fun parsePairUri(raw: String): PairInfo? {
        val trimmed = raw.trim()
        val qIdx = trimmed.indexOf('?')
        if (qIdx < 0) return null
        val prefix = trimmed.substring(0, qIdx).lowercase().trimEnd('/')
        if (prefix != "soksak://pair") return null
        val query = trimmed.substring(qIdx + 1).substringBefore('#')
        if (query.isEmpty()) return null
        var hostRaw: String? = null
        var codeRaw: String? = null
        var nameRaw: String? = null
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val key = decodeQueryComponent(part.substring(0, eq))?.lowercase() ?: return null
            val value = decodeQueryComponent(part.substring(eq + 1)) ?: return null
            when (key) {
                "host" -> hostRaw = value
                "code" -> codeRaw = value
                "name" -> nameRaw = value
            }
        }
        val host = hostRaw?.trim().orEmpty()
        if (address(host) == null) return null
        val code = normalizeCode(codeRaw.orEmpty())
        if (code.isEmpty()) return null
        val name = nameRaw?.trim().orEmpty()
        return PairInfo(host = host, code = code, name = name)
    }

    private fun decodeQueryComponent(part: String): String? =
        try { URLDecoder.decode(part, "UTF-8") } catch (_: Exception) { null }

    /** JSON 문자열에서 PC 프로필 목록을 파싱한다. 잘못된 형식은 빈 목록으로 안전하게 처리한다. */
    fun parseProfiles(json: String): List<PcProfile> {
        if (json.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            val seen = HashSet<String>()
            val out = ArrayList<PcProfile>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").trim()
                val host = obj.optString("host", "").trim()
                if (id.isEmpty() || host.isEmpty() || !seen.add(id)) continue
                val name = obj.optString("name", "").trim().ifEmpty { host }
                val code = normalizeCode(obj.optString("code", ""))
                val type = obj.optBoolean("type", false)
                val enter = obj.optBoolean("enter", false)
                out.add(PcProfile(id = id, name = name, host = host, code = code, type = type, enter = enter))
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** PC 프로필 목록을 JSON 배열 문자열로 직렬화한다. */
    fun encodeProfiles(profiles: List<PcProfile>): String {
        if (profiles.isEmpty()) return ""
        val arr = JSONArray()
        for (p in profiles) {
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("host", p.host)
                    .put("code", normalizeCode(p.code))
                    .put("type", p.type)
                    .put("enter", p.enter)
            )
        }
        return arr.toString()
    }

    /** 현재 선택된 PC 프로필을 반환한다. */
    fun activeProfile(s: Settings): PcProfile? {
        if (s.pcActiveProfile.isBlank()) return null
        return parseProfiles(s.pcProfiles).firstOrNull { it.id == s.pcActiveProfile }
    }

    /** 지정한 프로필을 활성화하고 하위 호환 단일 필드(`pcHost`/`pcCode`/`pcType`/`pcEnter`)를 동기화한다. */
    fun selectProfile(s: Settings, profileId: String): Settings {
        val target = parseProfiles(s.pcProfiles).firstOrNull { it.id == profileId } ?: return s
        return s.copy(
            pcActiveProfile = target.id,
            pcHost = target.host,
            pcCode = target.code,
            pcType = target.type,
            pcEnter = target.enter,
        )
    }

    /** 등록된 프로필이 2개 이상이면 다음 PC 프로필로 순환 전환한다. */
    fun nextProfile(s: Settings): Settings {
        val profiles = parseProfiles(s.pcProfiles)
        if (profiles.size < 2) return s
        val idx = profiles.indexOfFirst { it.id == s.pcActiveProfile }
        val target = profiles[(idx + 1).mod(profiles.size)]
        return selectProfile(s, target.id)
    }

    /** 현재 입력된 PC 설정을 지정한 이름의 프로필로 저장(같은 이름이면 갱신)하고 활성화한다. */
    fun saveCurrentAsProfile(s: Settings, name: String): Settings {
        val host = s.pcHost.trim()
        val code = normalizeCode(s.pcCode)
        if (host.isEmpty() || code.isEmpty()) return s
        val label = name.trim().ifEmpty { host }
        val list = parseProfiles(s.pcProfiles).toMutableList()
        val existingIdx = list.indexOfFirst { it.name.equals(label, ignoreCase = true) }
        val saved = if (existingIdx >= 0) {
            val id = list[existingIdx].id
            PcProfile(id = id, name = label, host = host, code = code, type = s.pcType, enter = s.pcEnter)
                .also { list[existingIdx] = it }
        } else {
            PcProfile(id = newProfileId(list), name = label, host = host, code = code, type = s.pcType, enter = s.pcEnter)
                .also { list.add(it) }
        }
        return s.copy(
            pcProfiles = encodeProfiles(list),
            pcActiveProfile = saved.id,
            pcHost = saved.host,
            pcCode = saved.code,
        )
    }

    /** 지정한 프로필을 삭제한다. 활성 프로필이 삭제되면 남은 첫 프로필로 전환하거나 활성 ID를 비운다. */
    fun deleteProfile(s: Settings, profileId: String): Settings {
        val existing = parseProfiles(s.pcProfiles)
        val remaining = existing.filterNot { it.id == profileId }
        if (remaining.size == existing.size) return s
        val updated = s.copy(pcProfiles = encodeProfiles(remaining))
        if (s.pcActiveProfile != profileId) return updated
        return if (remaining.isNotEmpty()) selectProfile(updated, remaining.first().id)
        else updated.copy(pcActiveProfile = "")
    }

    /** 활성 프로필이 선택된 상태에서 `pcCode`/`pcType`/`pcEnter` 변경을 프로필 항목에도 동기화한다. */
    fun syncActiveProfileFields(s: Settings): Settings {
        if (s.pcActiveProfile.isBlank()) return s
        val list = parseProfiles(s.pcProfiles).toMutableList()
        val idx = list.indexOfFirst { it.id == s.pcActiveProfile }
        if (idx < 0) return s
        val old = list[idx]
        val updated = old.copy(
            host = s.pcHost.trim().ifEmpty { old.host },
            code = normalizeCode(s.pcCode).ifEmpty { old.code },
            type = s.pcType,
            enter = s.pcEnter,
        )
        if (updated == old) return s
        list[idx] = updated
        return s.copy(pcProfiles = encodeProfiles(list))
    }

    /** `soksak://pair` 파싱 결과를 현재 설정과 멀티 PC 프로필에 반영한다. */
    fun applyPairInfo(s: Settings, info: PairInfo): Settings {
        val host = info.host.trim()
        val code = normalizeCode(info.code)
        if (address(host) == null || code.isEmpty()) return s
        val list = parseProfiles(s.pcProfiles).toMutableList()
        // 기존 단일 PC 설정이 있고 다른 호스트를 새로 페어링하면 기존 PC를 프로필로 보존한다.
        if (list.isEmpty() && s.pcHost.isNotBlank() && normalizeCode(s.pcCode).isNotEmpty() &&
            !s.pcHost.trim().equals(host, ignoreCase = true)
        ) {
            val prevHost = s.pcHost.trim()
            list.add(
                PcProfile(
                    id = newProfileId(list),
                    name = prevHost,
                    host = prevHost,
                    code = normalizeCode(s.pcCode),
                    type = s.pcType,
                    enter = s.pcEnter,
                )
            )
        }
        val idx = list.indexOfFirst { it.host.equals(host, ignoreCase = true) }
            .takeIf { it >= 0 }
            ?: if (info.name.isNotBlank()) list.indexOfFirst { it.name.equals(info.name, ignoreCase = true) } else -1
        val active = if (idx >= 0) {
            val old = list[idx]
            old.copy(
                name = info.name.ifBlank { old.name.ifBlank { host } },
                host = host,
                code = code,
            ).also { list[idx] = it }
        } else {
            PcProfile(
                id = newProfileId(list),
                name = info.name.ifBlank { host },
                host = host,
                code = code,
                type = s.pcType,
                enter = s.pcEnter,
            ).also { list.add(it) }
        }
        return s.copy(
            pcProfiles = encodeProfiles(list),
            pcActiveProfile = active.id,
            pcHost = active.host,
            pcCode = active.code,
            pcType = active.type,
            pcEnter = active.enter,
        )
    }

    private fun newProfileId(existing: List<PcProfile>): String {
        val used = existing.map { it.id }.toSet()
        var candidate: String
        do {
            candidate = "pc-${UUID.randomUUID().toString().take(8)}"
        } while (candidate in used)
        return candidate
    }

    /** English label for what the PC does with the text; wrap in `tr()`. */
    fun actionLabel(type: Boolean): String = if (type) "Type it in" else "Clipboard"

    fun request(code: String, text: String, type: Boolean, enter: Boolean = false): ByteArray {
        val body = text.toByteArray(Charsets.UTF_8)
        val ask = when {
            type && enter -> " type enter"
            type -> " type"
            else -> ""
        }
        return "SOKSAK/1 ${normalizeCode(code)} ${body.size}$ask\n".toByteArray(Charsets.UTF_8) + body
    }

    /**
     * How a send went. [error] is English (wrap in `tr()`), null when the PC took the text;
     * [clipboardOnly] when typing was asked for and the PC only copied;
     * [typedOnly] when typing + Enter was asked for and the PC only typed (Enter not allowed).
     */
    data class Outcome(
        val error: String? = null,
        val clipboardOnly: Boolean = false,
        val typedOnly: Boolean = false,
    ) {
        val ok: Boolean get() = error == null
    }

    private val UNREACHABLE = Outcome("PC not reachable")

    /** The daemon's reply line. */
    fun outcome(line: String?): Outcome = when (line?.trim()) {
        null -> UNREACHABLE
        "OK" -> Outcome()
        "OK clipboard" -> Outcome(clipboardOnly = true)
        "OK typed" -> Outcome(typedOnly = true)
        "ERR code" -> Outcome("PC refused the pairing code")
        "ERR copy" -> Outcome("PC could not copy the text")
        "ERR type" -> Outcome("PC could not type the text")
        "ERR enter" -> Outcome("PC could not press Enter")
        "ERR timeout" -> Outcome("PC timed out")
        "ERR too long" -> Outcome("Text is too long for PC")
        "ERR busy" -> Outcome("PC is busy; try again")
        "ERR rate_limit" -> Outcome("Too many wrong codes; wait a moment")
        "ERR protocol", "ERR version", "ERR header", "ERR length", "ERR body", "ERR utf-8" ->
            Outcome("PC rejected the request")
        else -> Outcome("PC could not copy the text")
    }

    /** Sends [text] (empty = connection test), asking the PC to type it if [type] and press Enter if [enter]. */
    suspend fun send(host: String, code: String, text: String, type: Boolean, enter: Boolean = false): Outcome =
        sendWithTimeouts(host, code, text, type, enter)

    internal suspend fun sendWithTimeouts(
        host: String,
        code: String,
        text: String,
        type: Boolean,
        enter: Boolean = false,
        connectMs: Int = CONNECT_MS,
        replyMs: Int = REPLY_MS,
        sendMs: Long = SEND_MS,
        retryDelayMs: Long = RETRY_DELAY_MS,
    ): Outcome {
        val (h, port) = address(host) ?: return Outcome("PC address is not valid")
        val payload = request(code, text, type, enter)
        val activeSocket = AtomicReference<Socket?>(null)
        val cancelled = AtomicBoolean(false)

        fun closeActiveSocket() {
            cancelled.set(true)
            try { activeSocket.getAndSet(null)?.close() } catch (_: Exception) {}
        }

        // 타임아웃·취소 시 소켓을 강제 종료해 PC_ONLY 폰 폴백 뒤 늦게 PC에 중복 입력되는 문제를 막는다.
        val attempt = scope.async(Dispatchers.IO) {
            var lastError = UNREACHABLE
            for (tryIdx in 0..1) {
                if (cancelled.get()) return@async UNREACHABLE
                var connected = false
                val so = Socket()
                activeSocket.set(so)
                if (cancelled.get()) {
                    activeSocket.compareAndSet(so, null)
                    try { so.close() } catch (_: Exception) {}
                    return@async UNREACHABLE
                }
                try {
                    so.connect(InetSocketAddress(h, port), connectMs)
                    connected = true
                    if (cancelled.get()) return@async UNREACHABLE
                    so.soTimeout = replyMs
                    so.getOutputStream().apply { write(payload); flush() }
                    return@async outcome(readReplyLine(so.getInputStream()))
                } catch (e: Exception) {
                    Log.w(TAG, "send failed (attempt ${tryIdx + 1}): ${e.javaClass.simpleName}: ${e.message}")
                    lastError = UNREACHABLE
                    val canRetry = tryIdx == 0 && !connected && !cancelled.get() &&
                        (e is ConnectException || e is SocketTimeoutException)
                    if (!canRetry) return@async lastError
                } finally {
                    activeSocket.compareAndSet(so, null)
                    try { so.close() } catch (_: Exception) {}
                }
                delay(retryDelayMs)
            }
            lastError
        }
        return try {
            withTimeoutOrNull(sendMs) { attempt.await() } ?: UNREACHABLE.also {
                closeActiveSocket()
                attempt.cancel()
            }
        } catch (e: CancellationException) {
            closeActiveSocket()
            attempt.cancel()
            throw e
        }
    }

    /**
     * 데몬 응답의 첫 줄을 [maxBytes] 상한 내에서 읽는다.
     * EOF 전에 바이트가 없거나 개행 없이 상한을 초과하면 null을 반환한다.
     */
    internal fun readReplyLine(input: java.io.InputStream, maxBytes: Int = MAX_REPLY_BYTES): String? {
        val buf = ByteArray(maxBytes)
        var count = 0
        while (true) {
            val b = input.read()
            if (b < 0) {
                if (count == 0) return null
                break
            }
            if (b == '\n'.code) break
            if (count >= maxBytes) return null
            buf[count++] = b.toByte()
        }
        val len = if (count > 0 && buf[count - 1] == '\r'.code.toByte()) count - 1 else count
        return String(buf, 0, len, Charsets.UTF_8)
    }

    /**
     * Delivers a dictation according to the mode. [onPhone] is the usual delivery (insert, or
     * the clipboard) and always runs on the main thread: at once, or in [PC_ONLY] only after
     * the PC could not take the text, so a take is never lost to a computer that is off.
     * Main thread.
     */
    fun deliver(s: Settings, text: String, enter: Boolean = s.pcEnter, onPhone: () -> Unit) {
        when (mode(s)) {
            OFF -> onPhone()
            BOTH -> {
                onPhone()
                scope.launch {
                    val sent = send(s.pcHost, s.pcCode, text, s.pcType, enter)
                    // The phone's own "inserted" already answered a normal send; say only what
                    // differs from what was asked.
                    if (!sent.ok || sent.clipboardOnly || sent.typedOnly) BubbleService.instance?.showPcResult(sent)
                }
            }
            else -> scope.launch {
                val sent = send(s.pcHost, s.pcCode, text, s.pcType, enter)
                if (sent.ok) {
                    BubbleService.instance?.showPcResult(sent)
                } else {
                    onPhone()
                    main.postDelayed({ BubbleService.instance?.showPcResult(sent) }, AFTER_INSERT_MS)
                }
            }
        }
    }
}
