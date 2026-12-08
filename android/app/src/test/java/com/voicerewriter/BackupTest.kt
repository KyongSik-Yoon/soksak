package com.voicerewriter

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

class BackupTest {
    private val vocab = """[{"canonical":"Claude","aliases":["클로드"],"source":"manual"},""" +
        """{"canonical":"worktree","aliases":["워크트리"],"source":"learned","learnedAliases":["워크트리"]}]"""

    private val mine = Settings(
        sttModel = "medium-npu", quietMode = true, autoStopSeconds = 3.0, autoEnterSeconds = 2.0, promptExample = "예시 문장",
        uiLanguage = "ko",
        speakerGate = false, voiceIsolation = true,
        pcSend = PcLink.BOTH, pcHost = "100.68.1.2", pcType = true, pcEnter = true, pcCode = "SECRETCODE",
        audioFocusMode = AUDIO_FOCUS_DUCK, preferExternalMic = true,
        externalMicExcludeDevices = "KIA MOTORS, My Car",
        autoEnterExcludePackages = "com.kakao.talk, com.Slack",
    )

    @Test fun `round trip keeps settings and the dictionary`() {
        val extra = Backup.ExtraPrefs(
            keepHistory = false,
            pendingKeepDays = 90,
            bubbleEnabled = true,
            bubbleX = 120,
            bubbleY = 480,
        )
        val text = Backup.encode(mine, vocab, extra)
        val r = Backup.decode(text, Settings())
        assertEquals("medium-npu", r.settings.sttModel)
        assertEquals(true, r.settings.quietMode)
        assertEquals(3.0, r.settings.autoStopSeconds, 0.0)
        assertEquals(2.0, r.settings.autoEnterSeconds, 0.0)
        assertEquals("예시 문장", r.settings.promptExample)
        assertEquals("ko", r.settings.uiLanguage)
        assertEquals(false, r.settings.speakerGate)
        assertEquals(true, r.settings.voiceIsolation)
        assertEquals(PcLink.BOTH, r.settings.pcSend)
        assertEquals("100.68.1.2", r.settings.pcHost)
        assertEquals(true, r.settings.pcType)
        assertEquals(true, r.settings.pcEnter)
        assertEquals(AUDIO_FOCUS_DUCK, r.settings.audioFocusMode)
        assertEquals(true, r.settings.preferExternalMic)
        assertEquals("KIA MOTORS, My Car", r.settings.externalMicExcludeDevices)
        assertEquals("com.kakao.talk, com.Slack", r.settings.autoEnterExcludePackages)
        assertEquals(extra, r.extraPrefs)
        val arr = JSONArray(r.vocabJson)
        assertEquals(2, arr.length())
        assertEquals("워크트리", arr.getJSONObject(1).getJSONArray("learnedAliases").getString(0))
        assertEquals(2, r.vocab?.size)
    }

    @Test fun `older backup without voice lock keeps defaults`() {
        val encoded = JSONObject(Backup.encode(mine, vocab))
        encoded.getJSONObject("settings").apply {
            remove("speakerGate")
            remove("voiceIsolation")
            remove("audioFocusMode")
            remove("preferExternalMic")
            remove("externalMicExcludeDevices")
            remove("autoEnterExcludePackages")
        }
        val r = Backup.decode(encoded.toString(), Settings())
        assertEquals(true, r.settings.speakerGate)
        assertEquals(false, r.settings.voiceIsolation)
        assertEquals(AUDIO_FOCUS_OFF, r.settings.audioFocusMode)
        assertEquals(false, r.settings.preferExternalMic)
        assertEquals("", r.settings.externalMicExcludeDevices)
        assertEquals("", r.settings.autoEnterExcludePackages)
    }

    @Test fun `secrets never reach the file and the restoring install keeps its own`() {
        val profilesJson = PcLink.encodeProfiles(
            listOf(PcProfile(id = "p1", name = "Work", host = "100.68.1.2", code = "PROFILESECRET", type = true, enter = true)),
        )
        val withProfiles = mine.copy(pcProfiles = profilesJson, pcActiveProfile = "p1")
        val text = Backup.encode(withProfiles, vocab)
        assertFalse(text.contains("SECRET"))
        assertFalse(text.contains("PROFILESECRET"))
        val here = Settings(pcCode = "HERECODE23", pcProfiles = profilesJson, pcActiveProfile = "p1")
        val r = Backup.decode(text, here)
        assertEquals("HERECODE23", r.settings.pcCode)
        assertEquals(profilesJson, r.settings.pcProfiles)
        assertEquals("p1", r.settings.pcActiveProfile)
    }

    @Test fun `no dictionary key restores null while empty array restores empty list`() {
        val withoutKey = Backup.decode(Backup.encode(mine, null), Settings())
        assertNull(withoutKey.vocabJson)
        assertNull(withoutKey.vocab)

        val emptyArray = Backup.decode(Backup.encode(mine, "[]"), Settings())
        assertEquals("[]", emptyArray.vocabJson)
        assertEquals(emptyList<Any>(), emptyArray.vocab)
    }

    @Test fun `other files are refused`() {
        assertThrows(IllegalArgumentException::class.java) { Backup.decode("[1,2]", Settings()) }
        assertThrows(IllegalArgumentException::class.java) { Backup.decode("""{"format":"other"}""", Settings()) }
        assertThrows(IllegalArgumentException::class.java) {
            Backup.decode("""{"format":"soksak-backup","version":99}""", Settings())
        }
    }

    @Test fun `an old backup that names a cloud engine still restores`() {
        val old = """{"format":"soksak-backup","version":1,"settings":{"sttProvider":"groq","sttEndpoint":"https://x","sttModel":"medium-npu"}}"""
        val restored = Backup.decode(old, Settings())
        assertEquals("medium-npu", restored.settings.sttModel)
        assertNull(restored.vocabJson)
        assertNull(restored.vocab)
    }

    @Test fun `비밀과 온보딩 외 모든 Settings 필드가 Backup에 포함된다`() {
        val excluded = setOf("pcCode", "pcProfiles", "pcActiveProfile", "hasCompletedOnboarding")
        val defaults = Settings()
        val customized = Settings(
            sttModel = "medium-npu",
            sttLanguage = if (defaults.sttLanguage == "ko") "en" else "ko",
            vadAutoStop = !defaults.vadAutoStop,
            autoStopSeconds = 5.0,
            autoEnterSeconds = 3.0,
            headlessRecording = !defaults.headlessRecording,
            promptExample = "커스텀 스타일 예시",
            pipelinedWhisper = !defaults.pipelinedWhisper,
            quietMode = !defaults.quietMode,
            quietModel = WhisperModelManager.TURBO_NPU_MODEL,
            npuDiagnostics = !defaults.npuDiagnostics,
            uiLanguage = "ko",
            pcSend = PcLink.BOTH,
            pcHost = "100.68.1.2:48620",
            pcType = !defaults.pcType,
            pcEnter = !defaults.pcEnter,
            pcCode = "SECRET123",
            pcProfiles = """[{"id":"p1","name":"PC","host":"100.68.1.2","code":"SECRET"}]""",
            pcActiveProfile = "p1",
            reviewBeforeInsert = !defaults.reviewBeforeInsert,
            bubbleOnlyOnFields = !defaults.bubbleOnlyOnFields,
            hasCompletedOnboarding = !defaults.hasCompletedOnboarding,
            speakerGate = !defaults.speakerGate,
            voiceIsolation = !defaults.voiceIsolation,
            audioFocusMode = AUDIO_FOCUS_PAUSE,
            preferExternalMic = !defaults.preferExternalMic,
            externalMicExcludeDevices = "KIA MOTORS",
            autoEnterExcludePackages = "com.kakao.talk, com.Slack",
        )
        val encoded = Backup.encode(customized, "[]")
        val settingsJson = JSONObject(encoded).getJSONObject("settings")
        val restored = Backup.decode(encoded, defaults).settings

        val fields = Settings::class.java.declaredFields.filter {
            !Modifier.isStatic(it.modifiers) && !it.isSynthetic
        }
        assertTrue(fields.size >= 20)
        for (f in fields) {
            f.isAccessible = true
            val name = f.name
            val expected = f.get(customized)
            val defaultVal = f.get(defaults)
            val actual = f.get(restored)
            if (name in excluded) {
                assertFalse("제외 필드 '$name'가 백업 JSON에 포함되면 안 됩니다", settingsJson.has(name))
                assertEquals("제외 필드 '$name'는 기존 기기 값을 유지해야 합니다", defaultVal, actual)
            } else {
                assertNotEquals("테스트 설정 오류: '$name' 값이 기본값과 달라야 합니다", defaultVal, expected)
                assertTrue("필드 '$name'가 Backup.encode에 누락되었습니다", settingsJson.has(name))
                assertEquals("필드 '$name'가 Backup 라운드트립에서 보존되지 않았습니다", expected, actual)
            }
        }
    }
}
