package com.voicerewriter

import com.voicerewriter.textproc.VocabEntry
import org.json.JSONArray
import org.json.JSONObject

/**
 * A JSON file of the personal dictionary (including learned words) and the settings, so they can
 * move to another install: a new phone, or this app under a new application id, which Android
 * treats as a different app with empty storage.
 *
 * Secrets stay out of the file: the PC pairing code and saved PC profiles are
 * never written and a restore keeps whatever this install already has for them. Downloaded models aren't included
 * (hundreds of MB; download them again).
 */
object Backup {
    const val FORMAT = "soksak-backup"
    const val VERSION = 1

    /** DataStore 외 SharedPreferences에 분산 저장되는 보조 설정(기록·녹음 보관·버블 위치/활성). */
    data class ExtraPrefs(
        val keepHistory: Boolean? = null,
        val pendingKeepDays: Int? = null,
        val bubbleEnabled: Boolean? = null,
        val bubbleX: Int? = null,
        val bubbleY: Int? = null,
    )

    data class Restored(
        val settings: Settings,
        val vocabJson: String?,
        val extraPrefs: ExtraPrefs = ExtraPrefs(),
        val vocab: List<VocabEntry>? = vocabJson?.let { parseVocabArray(JSONArray(it)) },
    )

    fun encode(
        s: Settings,
        vocabJson: String?,
        extraPrefs: ExtraPrefs? = null,
    ): String {
        val settings = JSONObject()
            .put("sttModel", s.sttModel)
            .put("sttLanguage", s.sttLanguage)
            .put("vadAutoStop", s.vadAutoStop)
            .put("autoStopSeconds", s.autoStopSeconds)
            .put("autoEnterSeconds", s.autoEnterSeconds)
            .put("headlessRecording", s.headlessRecording)
            .put("promptExample", s.promptExample)
            .put("pipelinedWhisper", s.pipelinedWhisper)
            .put("quietMode", s.quietMode)
            .put("quietModel", s.quietModel)
            .put("npuDiagnostics", s.npuDiagnostics)
            .put("uiLanguage", s.uiLanguage)
            .put("reviewBeforeInsert", s.reviewBeforeInsert)
            .put("bubbleOnlyOnFields", s.bubbleOnlyOnFields)
            .put("pcSend", s.pcSend)
            .put("pcHost", s.pcHost)
            .put("pcType", s.pcType)
            .put("pcEnter", s.pcEnter)
            .put("speakerGate", s.speakerGate)
            .put("voiceIsolation", s.voiceIsolation)
            .put("audioFocusMode", s.audioFocusMode)
            .put("preferExternalMic", s.preferExternalMic)
            .put("externalMicExcludeDevices", s.externalMicExcludeDevices)
            .put("autoEnterExcludePackages", s.autoEnterExcludePackages)
        val root = JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("settings", settings)
        // vocabJson이 null이면 키를 생략하고, 빈 배열("[]")이면 명시적으로 기록해 복원 시 초기화를 지원한다.
        if (vocabJson != null) {
            val arr = if (vocabJson.isBlank()) JSONArray() else JSONArray(vocabJson)
            root.put("vocab", arr)
        }
        if (extraPrefs != null) {
            val prefs = JSONObject()
            extraPrefs.keepHistory?.let { prefs.put("keepHistory", it) }
            extraPrefs.pendingKeepDays?.let { prefs.put("pendingKeepDays", it) }
            extraPrefs.bubbleEnabled?.let { prefs.put("bubbleEnabled", it) }
            extraPrefs.bubbleX?.takeIf { it != BubblePrefs.UNSET }?.let { prefs.put("bubbleX", it) }
            extraPrefs.bubbleY?.takeIf { it != BubblePrefs.UNSET }?.let { prefs.put("bubbleY", it) }
            if (prefs.length() > 0) root.put("prefs", prefs)
        }
        return root.toString(2)
    }

    /**
     * Reads a backup over [current]: a field the file lacks keeps its current value, and the
     * secrets always do. Throws [IllegalArgumentException] for anything that isn't a backup.
     */
    fun decode(text: String, current: Settings): Restored {
        val root = try { JSONObject(text) } catch (e: Exception) { throw IllegalArgumentException("Not a Soksak backup file.") }
        require(root.optString("format") == FORMAT) { "Not a Soksak backup file." }
        require(root.optInt("version", 0) in 1..VERSION) { "This backup is from a newer version of the app." }
        val o = root.optJSONObject("settings") ?: JSONObject()
        fun str(k: String, d: String) = if (o.has(k)) o.optString(k, d) else d
        fun bool(k: String, d: Boolean) = if (o.has(k)) o.optBoolean(k, d) else d
        fun dbl(k: String, d: Double) = if (o.has(k)) o.optDouble(k, d) else d
        val rawFocus = str("audioFocusMode", current.audioFocusMode)
        val settings = current.copy(
            sttModel = str("sttModel", current.sttModel),
            sttLanguage = str("sttLanguage", current.sttLanguage),
            vadAutoStop = bool("vadAutoStop", current.vadAutoStop),
            autoStopSeconds = dbl("autoStopSeconds", current.autoStopSeconds),
            autoEnterSeconds = dbl("autoEnterSeconds", current.autoEnterSeconds),
            headlessRecording = bool("headlessRecording", current.headlessRecording),
            promptExample = str("promptExample", current.promptExample),
            pipelinedWhisper = bool("pipelinedWhisper", current.pipelinedWhisper),
            quietMode = bool("quietMode", current.quietMode),
            quietModel = str("quietModel", current.quietModel),
            npuDiagnostics = bool("npuDiagnostics", current.npuDiagnostics),
            uiLanguage = str("uiLanguage", current.uiLanguage),
            reviewBeforeInsert = bool("reviewBeforeInsert", current.reviewBeforeInsert),
            bubbleOnlyOnFields = bool("bubbleOnlyOnFields", current.bubbleOnlyOnFields),
            pcSend = str("pcSend", current.pcSend),
            pcHost = str("pcHost", current.pcHost),
            pcType = bool("pcType", current.pcType),
            pcEnter = bool("pcEnter", current.pcEnter),
            speakerGate = bool("speakerGate", current.speakerGate),
            voiceIsolation = bool("voiceIsolation", current.voiceIsolation),
            audioFocusMode = rawFocus.takeIf { it in AUDIO_FOCUS_MODES } ?: current.audioFocusMode,
            preferExternalMic = bool("preferExternalMic", current.preferExternalMic),
            externalMicExcludeDevices = str("externalMicExcludeDevices", current.externalMicExcludeDevices),
            autoEnterExcludePackages = str("autoEnterExcludePackages", current.autoEnterExcludePackages),
        )
        val vocabArr = if (root.has("vocab")) root.optJSONArray("vocab") else null
        val vocabJson = vocabArr?.toString()
        val vocabList = vocabArr?.let { parseVocabArray(it) }
        val p = root.optJSONObject("prefs")
        val extraPrefs = if (p != null) {
            ExtraPrefs(
                keepHistory = if (p.has("keepHistory")) p.optBoolean("keepHistory") else null,
                pendingKeepDays = if (p.has("pendingKeepDays")) p.optInt("pendingKeepDays") else null,
                bubbleEnabled = if (p.has("bubbleEnabled")) p.optBoolean("bubbleEnabled") else null,
                bubbleX = if (p.has("bubbleX")) p.optInt("bubbleX") else null,
                bubbleY = if (p.has("bubbleY")) p.optInt("bubbleY") else null,
            )
        } else ExtraPrefs()
        return Restored(settings, vocabJson, extraPrefs, vocabList)
    }

    private fun parseVocabArray(arr: JSONArray): List<VocabEntry> =
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val canonical = o.optString("canonical").trim()
            if (canonical.isEmpty()) return@mapNotNull null
            val aliasArr = o.optJSONArray("aliases")
            val aliases = if (aliasArr != null) {
                (0 until aliasArr.length()).map { aliasArr.optString(it).trim() }.filter { it.isNotEmpty() }
            } else emptyList()
            val expansion = o.optString("expansion").trim().ifEmpty { null }
            val source = o.optString("source").trim().ifEmpty { "manual" }
            val learnedArr = o.optJSONArray("learnedAliases")
            val learned = if (learnedArr != null) {
                (0 until learnedArr.length()).map { learnedArr.optString(it).trim() }.filter { it.isNotEmpty() }
            } else emptyList()
            VocabEntry(canonical, aliases, expansion, source, learned)
        }
}
