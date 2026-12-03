package com.voicerewriter

import java.util.Locale

/**
 * Korean UI translations. Strings stay written in English at the call site and are looked up
 * here by that English text, so code still reads as before and a missing entry just shows
 * English. Templates use plain `%s` (no positional args: `$` would be a Kotlin template).
 *
 * Language follows the phone unless Settings → General → Language pins one ([mode]).
 */
object I18n {
    /** "auto" (phone language), "ko" or "en". Set from [Settings.uiLanguage]. */
    @Volatile var mode: String = "auto"

    val korean: Boolean
        get() = when (mode) {
            "ko" -> true
            "en" -> false
            else -> Locale.getDefault().language == "ko"
        }

    internal val KO: Map<String, String> = mapOf(
        // Header / setup card
        "Settings" to "설정",
        "You're all set" to "설정 완료",
        "Finish setup" to "설정 마무리",
        "Microphone · Bubble · Auto-insert all active" to "마이크 · 버블 · 자동 입력 모두 켜짐",
        "A couple of quick permissions" to "간단한 권한 몇 가지가 필요해요",
        "Microphone" to "마이크",
        "On" to "켜짐",
        "Needed to hear you" to "음성을 들으려면 필요해요",
        "Enable" to "켜기",
        "Floating bubble" to "플로팅 버블",
        "Tap-to-talk over any app" to "어느 앱 위에서든 탭해서 말하기",
        "Auto-insert" to "자동 입력",
        "Types text into the field you're in" to "지금 있는 입력창에 바로 써 넣어요",
        "Manage" to "관리",
        "Permission needed to show the bubble" to "버블을 띄우려면 권한이 필요해요",

        // Voice
        "Dictation" to "받아쓰기",
        "Models & language" to "모델 · 언어",
        "Model, dictation language, style example" to "모델, 받아쓰기 언어, 말투 예시",
        "Recording & inserting" to "녹음 · 입력",
        "Auto-stop, Auto Enter, Quiet mode" to "자동 중지, 자동 엔터, 조용히 말하기",
        "Enroll your voice, speaker gate, isolation" to "목소리 등록, 화자 게이트, 음성 분리",
        "Bubble & PC" to "버블 · PC",
        "App" to "앱",
        "History, kept audio, clear all data" to "기록, 녹음 보관, 전체 삭제",
        "Troubleshooting" to "문제 해결",
        "Debug log, report a problem" to "디버그 로그, 문제 신고",
        "Language, backup, licenses" to "언어, 백업, 라이선스",
        "Back" to "뒤로",
        "Models download once, then run fully offline." to "모델은 한 번 받으면 완전히 오프라인으로 돌아가요.",
        "Import" to "가져오기",
        "Get" to "받기",
        "Use" to "사용",
        "Recommended" to "추천",
        "Active" to "사용 중",
        "Delete %s" to "%s 삭제",
        "Dictation language" to "받아쓰기 언어",
        "The language you speak while dictating" to "받아쓸 때 말하는 언어",
        "Speech is transcribed in this language, never translated." to "이 언어로 받아쓰고, 번역하지는 않아요.",
        "Selected" to "선택됨",
        "Done" to "완료",
        "Style example" to "말투 예시",
        "A sentence the way you usually dictate. Whisper copies its style: English terms stay in English, punctuation matches. Leave blank to turn off." to
            "평소 받아쓰는 말투의 문장 하나. Whisper가 그 스타일을 따라 해요: 영어 용어는 영어로, 문장부호도 비슷하게. 비우면 꺼져요.",
        "e.g. GitLab에 MR 올려줘." to "예: GitLab에 MR 올려줘.",
        "Transcribe while you talk" to "말하는 동안 변환",
        "Whisper models start on what you've said at each pause, so only the last few seconds are left when you stop. Also keeps long dictations from losing sentences." to
            "Whisper 모델이 말을 쉴 때마다 앞부분을 미리 변환해서, 멈추면 마지막 몇 초만 남아요. 긴 받아쓰기에서 문장이 빠지는 것도 막아요.",
        "Auto-stop on pause" to "쉬면 자동 중지",
        "End recording when you stop talking" to "말을 멈추면 녹음을 끝내요",
        "Auto-stop wait" to "자동 중지 대기",
        "Stops after %ss of silence · tap to change" to "%s초 동안 조용하면 멈춰요 · 탭해서 변경",
        "Auto Enter" to "자동 엔터",
        "Off · tap to change" to "꺼짐 · 탭해서 변경",
        "Presses Enter %ss after inserting; tap the bubble to stop it · tap to change" to "입력하고 %s초 뒤 엔터를 눌러요. 그사이 버블을 누르면 취소 · 탭해서 변경",
        "%ss" to "%s초",
        "Record without the sheet" to "시트 없이 녹음",
        "Keep the app you're typing in focused. On-device only; open Soksak once after a reboot" to
            "입력 중인 앱의 포커스를 유지해요. 기기 내 엔진 전용, 재부팅 후 속삭을 한 번 열어 주세요",
        "Review before inserting" to "넣기 전에 확인",
        "Show the text and wait, instead of typing it straight into the field" to "입력창에 바로 넣지 않고 텍스트를 보여 주고 기다려요",

        // Bubble
        "Bubble" to "버블",
        "Show bubble" to "버블 표시",
        "The floating tap-to-talk button" to "탭해서 말하는 플로팅 버튼",
        "Only on text fields" to "입력창에서만",
        "Needs auto-insert. The bubble stays visible until you turn it back on." to "자동 입력이 필요해요. 다시 켤 때까지 버블은 계속 보여요.",
        "Appear only when you can type" to "입력할 수 있을 때만 나타나요",
        "Always shown. With the keyboard down, the text goes into the field on screen." to "항상 보여요. 키보드가 없으면 화면의 입력창에 넣어요.",

        // Privacy
        "Privacy" to "개인정보",
        "Keep history" to "기록 보관",
        "Stored on this device · powers personalization" to "이 기기에만 저장 · 맞춤 기능에 쓰여요",
        "Keep audio" to "녹음 보관",
        "Recordings stay on this device so a dictation that fails can be run again. Never uploaded." to
            "실패한 받아쓰기를 다시 돌릴 수 있게 녹음을 이 기기에 남겨요. 업로드하지 않아요.",
        "7 days" to "7일",
        "30 days" to "30일",
        "90 days" to "90일",
        "Forever" to "계속",
        "Clear all data" to "모든 데이터 지우기",
        "On-device history cleared" to "기기 내 기록을 지웠어요",

        // Personalization
        "Personalization" to "맞춤 설정",
        "Personal dictionary" to "개인 단어장",
        "Names & terms you taught it" to "가르친 이름과 용어",
        "Compare models" to "모델 비교",
        "Re-run a recent dictation on every model" to "최근 받아쓰기를 모든 모델로 다시 돌려 봐요",
        "Learned from edits" to "수정에서 배운 것",
        "Corrections it remembered" to "기억해 둔 고침",
        "Import from contacts" to "연락처에서 가져오기",
        "Matched on-device · never uploaded" to "기기 안에서만 맞춰요 · 업로드 안 함",

        // Reliability
        "Reliability" to "안정성",
        "Last clipboard fallback" to "마지막 클립보드 대체",
        "Auto-start helper" to "자동 실행 도우미",
        "For Samsung, Xiaomi, OnePlus, Oppo" to "삼성, 샤오미, 원플러스, 오포용",

        // Feedback
        "Feedback" to "피드백",
        "Report a problem" to "문제 신고",
        "Open an issue on GitHub" to "GitHub에 이슈 올리기",
        "Couldn't open a browser." to "브라우저를 열 수 없어요.",

        // Updates
        "Updates" to "업데이트",
        "Checking…" to "확인 중…",
        "Build %s is available." to "빌드 %s 업데이트가 있어요.",
        "Accessibility is on but not connected, so text goes to the clipboard. Turn Soksak off and on again in Accessibility." to "접근성이 켜져 있지만 연결되지 않아 글이 클립보드로 들어가요. 접근성에서 속삭을 껐다 켜 주세요.",
        "Open" to "열기",
        "Up to date (build %s)." to "최신이에요 (빌드 %s).",
        "Check failed." to "확인에 실패했어요.",
        "Build %s is available (installed: %s)." to "빌드 %s 업데이트가 있어요 (설치됨: %s).",
        "Installed: %s" to "설치됨: %s",
        "Allow Soksak to install updates, then tap Update again." to "속삭의 앱 설치를 허용한 뒤 업데이트를 다시 눌러 주세요.",
        "Installing… confirm if Android asks." to "설치 중… Android가 물으면 확인해 주세요.",
        "Update failed." to "업데이트에 실패했어요.",
        "Update" to "업데이트",
        "Patch" to "패치",
        "Check" to "확인",
        "Quick code patch (%s · restarts app)" to "빠른 코드 패치 (%s · 앱만 재시작)",
        "Quick code patch (restarts app)" to "빠른 코드 패치 (앱만 재시작)",
        "Full app update (%s · Android installer)" to "전체 앱 업데이트 (%s · 설치 확인 필요)",
        "Full app update (Android installer)" to "전체 앱 업데이트 (설치 확인 필요)",
        "Code patch applied. Restarting…" to "코드 패치를 적용했어요. 재시작 중…",
        "Code patch active (build %s)" to "코드 패치 적용 중 (빌드 %s)",
        "Base APK: build %s · Tap to revert to base APK" to "기본 APK: 빌드 %s · 탭해서 원본 APK로 복구",
        "Tap to revert to base APK" to "탭해서 원본 APK로 복구",
        "Code patch build %s rolled back after a startup crash." to "코드 패치 빌드 %s가 시작 오류로 자동 복구되었어요.",

        // Models: download/delete
        "Import failed" to "가져오기에 실패했어요",
        "Download failed" to "다운로드에 실패했어요",
        "Deleted %s — %sMB freed" to "%s 삭제됨 — %sMB 확보",
        "Deleted %s" to "%s 삭제됨",
        "Delete %s?" to "%s 삭제할까요?",
        "This frees %s on this device. The model stays available — you can download it again from this screen whenever you want it, which needs a connection." to
            "이 기기에서 %s를 비워요. 모델은 언제든 이 화면에서 다시 받을 수 있어요(인터넷 연결 필요).",
        "Delete" to "삭제",
        "Keep" to "유지",

        // General
        "General" to "일반",
        "Replay onboarding" to "온보딩 다시 보기",
        "Walk through setup again" to "설정 과정을 다시 진행해요",
        "Back up dictionary & settings" to "단어장·설정 백업",
        "Save a file to move them to another install (no tokens or keys)" to "다른 설치로 옮길 파일을 저장해요 (토큰·키는 빼고)",
        "Restore from backup" to "백업에서 복원",
        "Replaces the dictionary and settings with the file's" to "단어장과 설정을 파일 내용으로 바꿔요",
        "Backup saved." to "백업을 저장했어요.",
        "Backup failed." to "백업하지 못했어요.",
        "Backup restored." to "백업을 복원했어요.",
        "Restore failed." to "복원하지 못했어요.",
        "Open source licenses" to "오픈소스 라이선스",
        "Libraries, fonts and models this app uses" to "이 앱이 쓰는 라이브러리·폰트·모델",
        "Version" to "버전",
        "Language" to "언어",
        "Follow phone (%s)" to "휴대폰 설정 따름 (%s)",
        "한국어" to "한국어",
        "English" to "English",
        "Tap to change" to "탭해서 변경",

        // Quiet mode + bubble model menu
        "Quiet mode" to "조용히 말하기",
        "For whispering in a quiet office: keeps the whole recording, stops on your own voice level instead of the speech detector, and uses its own model. Also in the bubble's menu (tap the model tab under the bubble)." to
            "조용한 사무실에서 속삭이듯 말할 때: 녹음을 자르지 않고 전부 쓰며, 음성 감지기 대신 내 목소리 크기로 자동 중지하고, 전용 모델을 써요. 버블 아래 모델 표시를 누르면 나오는 메뉴에서도 켜고 끌 수 있어요.",
        "Quiet mode model" to "조용히 말하기 모델",
        "%s · tap to change" to "%s · 탭해서 변경",
        "Speech model" to "음성 모델",
        "Download more in Settings" to "설정에서 더 받기",
        "Models…" to "모델…",
        "Off" to "꺼짐",
        // Send to PC (PcLink)
        "Send to PC" to "PC로 보내기",
        "Copies each dictation to the clipboard of your computer, directly over Tailscale. The computer runs soksak-daemon; `soksak-daemon pair` there shows the address and code. Nothing is sent while this is set to this phone only." to
            "받아쓴 글을 Tailscale로 내 컴퓨터에 바로 보내 클립보드에 넣어요. 컴퓨터에서 soksak-daemon을 실행하고, 거기서 `soksak-daemon pair`를 치면 주소와 코드가 나와요. \"이 폰만\"일 때는 아무것도 보내지 않아요.",
        "PC address" to "PC 주소",
        "Pairing code" to "연동 코드",
        "Check that the computer answers." to "컴퓨터가 응답하는지 확인해요.",
        "Test" to "시험",
        "Connecting…" to "연결 중…",
        "Connected." to "연결됐어요.",
        "Enter the PC address and pairing code first." to "PC 주소와 연동 코드를 먼저 입력하세요.",
        "PC not reachable" to "PC에 연결할 수 없어요",
        "PC refused the pairing code" to "PC가 연동 코드를 거부했어요",
        "PC could not copy the text" to "PC에서 글을 복사하지 못했어요",
        "PC address is not valid" to "PC 주소가 올바르지 않아요",
        "Send dictations to" to "받아쓴 글 보낼 곳",
        "On the PC" to "PC에서",
        "Clipboard" to "클립보드",
        "Type it in" to "바로 입력",
        "Copied to its clipboard; paste it where you want it." to "PC 클립보드에 넣어요. 원하는 곳에 붙여넣으세요.",
        "Typed into the window that has focus there, and copied too. The computer must allow it: allow_type = true in its soksak-daemon config." to
            "PC에서 포커스된 창에 바로 입력하고 클립보드에도 넣어요. 컴퓨터가 허용해야 해요: soksak-daemon 설정 파일에 allow_type = true.",
        "Connected. This computer only allows its clipboard; typing needs allow_type = true in its soksak-daemon config." to
            "연결됐어요. 이 컴퓨터는 클립보드만 허용해요. 바로 입력하려면 soksak-daemon 설정 파일에 allow_type = true가 필요해요.",
        "This phone only" to "이 폰만",
        "Phone and PC" to "폰과 PC",
        "PC only" to "PC만",
        "The bubble stays visible everywhere, and the text is typed on this phone only if the computer can't be reached." to
            "버블이 어디서나 보이고, 컴퓨터에 닿지 않을 때만 이 폰에 입력해요.",
        "NPU diagnostics" to "NPU 진단 로그",
        "Adds step-by-step NPU timings to the debug log. Can slow the NPU, so leave it off normally" to "NPU 단계별 시간을 디버그 로그에 남겨요. NPU가 느려질 수 있어 평소에는 꺼 두세요",
        "Copy debug log" to "디버그 로그 복사",
        "This app's recent log, for reporting a problem" to "문제를 알려줄 때 쓰는 이 앱의 최근 로그",
        "Copied %s lines" to "%s줄 복사함",
        "Nothing was recognized." to "인식된 말이 없어요.",
        // lock-screen dictation screen
        "Starting" to "시작하는 중",
        "Listening" to "듣는 중",
        "Transcribing" to "변환하는 중",
        "Sent to PC" to "PC로 보냈어요",
        "On the PC clipboard" to "PC 클립보드에 넣었어요",
        "PC not reached" to "PC에 못 보냈어요",
        "Didn't sound like your voice" to "내 목소리로 들리지 않았어요",
        "Typed on the phone" to "폰에 입력했어요",
        "Copied on the phone" to "폰 클립보드에 넣었어요",
        "Couldn't start dictation" to "받아쓰기를 시작하지 못했어요",
        "Tap anywhere to finish" to "화면을 누르면 끝나요",
        "Finishing · tap to finish now" to "곧 끝나요 · 누르면 바로 끝",

        // Voice lock (speaker gate + VoxLock isolation)
        "Voice lock" to "내 목소리 학습 · 차단",
        "Learn your voice once on this device to keep TV or nearby voices out and unlock voice isolation for noisy cafes." to
            "이 기기에 내 목소리를 한 번 등록해 두면 TV나 주변 말소리를 걸러 내고, 시끄러운 카페용 내 목소리만 듣기 기능을 쓸 수 있어요.",
        "Voice lock models" to "목소리 인식·분리 모델",
        "%s · speaker gate + voice isolation" to "%s · 화자 게이트 + 음성 분리",
        "Your voice is registered." to "내 목소리가 등록됐어요.",
        "In a quiet spot, read %s short phrases one at a time. Each recording stops by itself when you pause." to
            "조용한 곳에서 짧은 문구 %s개를 하나씩 읽어 주세요. 말을 멈추면 녹음이 저절로 끝나요.",
        "Phrase %s of %s — read it at your normal pace:" to "문구 %s / %s — 평소 말하는 속도로 읽어 주세요:",
        "Listening… %ss" to "듣는 중… %s초",
        "Record phrase %s" to "문구 %s 녹음",
        "Start over" to "처음부터 다시",
        "Cancel" to "취소",
        "Phrase %s didn't sound like the others. Please read it again." to
            "문구 %s의 목소리가 다른 녹음과 달라요. 그 문구만 다시 읽어 주세요.",
        "Didn't catch enough of your voice. Please read the phrase again." to
            "목소리가 충분히 잡히지 않았어요. 문구를 다시 읽어 주세요.",
        "Could not initialize speaker embedding model." to "화자 인식 모델을 불러오지 못했어요.",
        "Could not extract your voice signature. Please speak a little louder." to "목소리 특징을 뽑지 못했어요. 조금 더 크게 말해 주세요.",
        "Saving voice signature…" to "목소리 특징을 저장하는 중…",
        "Re-record" to "다시 녹음",
        "Record my voice" to "내 목소리 녹음",
        "Clear voice" to "등록 지우기",
        "Your voice profile is ready." to "내 목소리를 등록했어요.",
        "Not enough clear speech captured (need at least 3 seconds of your voice). Please try again in a quiet spot." to
            "또렷한 목소리가 3초 미만으로 잡혔어요. 조용한 곳에서 다시 시도해 주세요.",
        "Failed to save voice profile." to "목소리 프로필을 저장하지 못했어요.",
        "Couldn't start the mic." to "마이크를 시작할 수 없어요.",
        "Speaker gate" to "상시 화자 게이트",
        "Always-on lightweight guard (~7% 1 core): ignores TV or other people between sentences and keeps auto-stop working" to
            "평상시 초경량 차단(1코어 약 7%): 쉬는 틈의 TV·타인 말소리를 걸러 내고 자동 중지가 안 끊기게 지켜 줘요",
        "Isolate my voice" to "내 목소리만",
        "Deep neural extraction on NPU when others talk over you at the same time (recommended only in noisy places). You can also toggle it from the bubble menu." to
            "카페나 큰 TV처럼 내 말과 겹칠 때 NPU로 실시간 목소리를 분리해요(시끄러운 곳에서만 켜는 걸 권장). 버블 메뉴에서도 켜고 끌 수 있어요.",
        "Deep neural extraction when others talk over you at the same time (uses more CPU). You can also toggle it from the bubble menu." to
            "카페나 큰 TV처럼 내 말과 겹칠 때 실시간으로 목소리를 분리해요(CPU 사용 증가). 버블 메뉴에서도 켜고 끌 수 있어요.",

        // Home & bottom nav
        "Soksak" to "속삭",
        "Ready" to "준비됨",
        "Home" to "홈",
        "Talk" to "말하기",
        "Words" to "단어",
        "Saved" to "절약 시간",
        "Streak" to "연속 일수",
        "Accept" to "채택",
        "On-device" to "기기 내",
        "on-device" to "기기 내",
        "n/a" to "없음",
        "Unfinished" to "미완료",
        "Show fewer" to "접기",
        "See all %s" to "전체 %s개 보기",
        "This didn't finish transcribing. The audio is still on this device." to
            "변환이 끝나지 않았어요. 녹음은 이 기기에 남아 있어요.",
        "These didn't finish transcribing. The audio is still on this device." to
            "변환이 끝나지 않은 녹음이 있어요. 이 기기에 남아 있어요.",
        "Recording deleted" to "녹음을 삭제했어요",
        "audio saved" to "녹음 보관됨",
        "Retry" to "다시 시도",
        "Recent" to "최근 기록",
        "Today" to "오늘",
        "Yesterday" to "어제",
        "%s words" to "%s단어",
        "Before" to "수정 전",
        "After" to "수정 후",
        "Edit" to "수정",
        "Copy" to "복사",
        "Teach" to "가르치기",
        "Copied to clipboard" to "클립보드에 복사했어요",
        "Saved & learned" to "저장하고 학습했어요",
        "Dictation deleted" to "기록을 삭제했어요",
        "Correction saved" to "교정을 저장했어요",
        "%s corrections saved" to "교정 %s개를 저장했어요",
        "Teach a correction" to "교정 가르치기",
        "Teach corrections" to "교정 여러 개 가르치기",
        "When I say" to "이렇게 말하면",
        "Write" to "이렇게 쓰기",
        "Remove" to "지우기",
        "+ Add another" to "+ 하나 더 추가",
        "Save" to "저장",
        "Tap a word to fix it" to "고칠 단어를 탭하세요",
        "Edit full text" to "전체 글 수정",
        "Fix “%s”" to "“%s” 고치기",
        "Set" to "적용",
        "Fix words" to "단어별로 고치기",
        "History is off" to "기록 보관이 꺼져 있어요",
        "Nothing is saved to disk. Tap to turn it on in Settings." to
            "기기에 저장되는 내용이 없어요. 탭해서 설정에서 켤 수 있어요.",
        "No history yet" to "아직 기록이 없어요",
        "Your dictations will appear here." to "받아쓴 내용이 여기에 표시돼요.",

        // Update dialog
        "Update available · build %s" to "업데이트 있음 · 빌드 %s",
        "A new build of Soksak is ready." to "속삭 새 빌드가 준비되었어요.",
        "Allow Soksak to install updates, then come back and tap Update." to
            "속삭의 앱 설치를 허용한 뒤 돌아와 업데이트를 눌러 주세요.",
        "Later" to "나중에",
    )
}

/** [en] in the Settings language. */
fun tr(en: String): String = if (I18n.korean) I18n.KO[en] ?: en else en

/** [tr] then `String.format` with [args] (templates use `%s`). */
fun trf(en: String, vararg args: Any?): String = tr(en).format(*args)
