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

    fun isKorean(): Boolean = korean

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
        "Dictation for other apps" to "다른 앱에서 받아쓰기",
        "Let apps that use Android's speech recognizer ask Soksak to transcribe. The text goes only to the app that asked and is not kept in history. If no sound arrives when Soksak is called off screen, turn on the floating bubble or Auto-insert." to
            "안드로이드 음성 인식을 쓰는 다른 앱이 속삭에 받아쓰기를 맡길 수 있어요. 받아쓴 글은 맡긴 앱에만 돌려주고 기록에 남기지 않아요. 화면 밖에서 불렸을 때 소리가 들어오지 않으면 플로팅 버블이나 자동 입력을 켜 보세요.",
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
        "Clear all data?" to "모든 데이터를 지울까요?",
        "This permanently deletes your dictation history, stats, saved recordings, personal dictionary, and voice profile on this device. This cannot be undone." to
            "이 기기에 저장된 받아쓰기 기록, 통계, 보관된 녹음, 개인 단어장, 목소리 프로필이 모두 영구 삭제돼요. 되돌릴 수 없어요.",
        "Clear" to "지우기",
        "All on-device data cleared" to "기기의 모든 데이터를 지웠어요",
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
        "Open app settings" to "앱 설정 열기",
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
        "For whispering in a quiet office: keeps the whole recording, stops on your own voice level instead of the speech detector, and uses its own model. Also in the bubble's menu (hold or flick up on the bubble)." to
            "조용한 사무실에서 속삭이듯 말할 때: 녹음을 자르지 않고 전부 쓰며, 음성 감지기 대신 내 목소리 크기로 자동 중지하고, 전용 모델을 써요. 버블을 길게 누르거나 위로 밀면 나오는 메뉴에서도 켜고 끌 수 있어요.",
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
        "PC could not type the text" to "PC에서 글을 입력하지 못했어요",
        "PC could not press Enter" to "PC에서 엔터를 누르지 못했어요",
        "PC timed out" to "PC 응답 시간이 초과됐어요",
        "Text is too long for PC" to "글이 너무 길어 PC로 보낼 수 없어요",
        "PC is busy; try again" to "PC가 바빠요. 잠시 후 다시 시도해 주세요",
        "Too many wrong codes; wait a moment" to "연동 코드 오류가 너무 많아요. 잠시 기다려 주세요",
        "PC rejected the request" to "PC가 요청을 거부했어요",
        "PC address is not valid" to "PC 주소가 올바르지 않아요",
        "Send dictations to" to "받아쓴 글 보낼 곳",
        "On the PC" to "PC에서",
        "PC" to "PC",
        "PC Auto Enter" to "PC 자동 엔터",
        "Presses Enter on the PC after typing. Only works when allow_enter = true is set in soksak-daemon config." to
            "PC에 입력한 직후 엔터를 눌러요. PC의 soksak-daemon 설정에 allow_enter = true가 켜져 있을 때만 동작해요.",
        "Clipboard" to "클립보드",
        "Type it in" to "바로 입력",
        "Copied to its clipboard; paste it where you want it." to "PC 클립보드에 넣어요. 원하는 곳에 붙여넣으세요.",
        "Typed into the window that has focus there, and copied too. The computer must allow it: allow_type = true in its soksak-daemon config." to
            "PC에서 포커스된 창에 바로 입력하고 클립보드에도 넣어요. 컴퓨터가 허용해야 해요: soksak-daemon 설정 파일에 allow_type = true.",
        "Connected. This computer only allows its clipboard; typing needs allow_type = true in its soksak-daemon config." to
            "연결됐어요. 이 컴퓨터는 클립보드만 허용해요. 바로 입력하려면 soksak-daemon 설정 파일에 allow_type = true가 필요해요.",
        "Connected. Typing works, but this computer did not allow Auto Enter (set allow_enter = true in its soksak-daemon config)." to
            "연결됐어요. 바로 입력은 되지만 자동 엔터는 허용되지 않았어요(soksak-daemon 설정 파일에 allow_enter = true 필요).",
        "Paste pairing link" to "연동 링크 붙여넣기",
        "No soksak://pair link found on clipboard." to "클립보드에 soksak://pair 연동 링크가 없어요.",
        "Filled from pairing link (%s)." to "연동 링크에서 불러왔어요 (%s).",
        "Invalid pairing link." to "올바르지 않은 연동 링크예요.",
        "Paired with %s" to "%s와 연동했어요",
        "Save profile" to "프로필 저장",
        "Save PC profile" to "PC 프로필 저장",
        "Give this computer a short name so you can switch between PCs quickly." to
            "여러 PC를 빠르게 전환할 수 있도록 짧은 이름을 붙여 주세요.",
        "e.g. Work laptop" to "예: 업무용 노트북",
        "Saved PCs" to "저장된 PC",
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
        // Model notes (WhisperModel.sizeLabel), looked up piece by piece in localizedModelNote.
        "tuned for short clips" to "짧은 말에 맞춤",
        "fast CPU (14 langs)" to "빠른 CPU · 14개 언어",
        "higher precision CPU (14 langs)" to "고정밀 CPU · 14개 언어",
        "largest, slower" to "가장 크고 느림",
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
        "Built-in mic" to "내장 마이크",
        "Bluetooth / external" to "블루투스 · 외부",
        "Not set" to "미등록",
        "Connected external mic: %s" to "연결된 외부 마이크: %s",
        "No external mic connected" to "연결된 외부 마이크 없음",
        "Used automatically when dictating with a Bluetooth or external mic. Falls back to the built-in profile if empty." to
            "블루투스·외부 마이크로 받아쓸 때 자동으로 적용돼요. 비어 있으면 내장 마이크 프로필을 대신 써요.",
        "No Bluetooth or external microphone connected. Connect your earphones or headset and try again." to
            "연결된 블루투스·외부 마이크가 없어요. 이어폰이나 헤드셋을 연결한 뒤 다시 시도해 주세요.",
        "Recording fell back to the built-in mic and was cancelled. Check your headset connection and try again." to
            "외부 마이크 대신 내장 마이크로 녹음돼 취소했어요. 헤드셋 연결 상태를 확인한 뒤 다시 시도해 주세요.",
        "Recording routed to an external mic and was cancelled. Disconnect the external mic and try again." to
            "내장 마이크 대신 외부 마이크로 녹음돼 취소했어요. 이어폰·헤드셋 연결을 끊은 뒤 다시 시도해 주세요.",
        "External voice profile is registered." to "블루투스·외부 마이크 목소리가 등록됐어요.",
        "External voice profile is ready." to "블루투스·외부 마이크 목소리를 등록했어요.",
        "Bluetooth permission is required to record from a Bluetooth mic." to
            "블루투스 마이크로 녹음하려면 근처 기기(블루투스) 권한이 필요해요.",
        "Excluded external mics" to "외부 마이크 제외 기기",
        "Devices listed here (e.g. car Bluetooth name) skip call-mode routing and use the phone mic instead (comma or newline separated)." to
            "여기에 적은 기기(예: 차량 블루투스 이름)는 통화 모드로 전환하지 않고 폰 내장 마이크를 써요(쉼표나 줄바꿈으로 구분).",
        "Exclude %s" to "%s 제외",
        "Mic: %s" to "마이크: %s",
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
        "Setup needed" to "설정 필요",
        "No model" to "모델 없음",
        "Bubble off" to "버블 꺼짐",
        "Download model" to "모델 받기",
        "Today %s" to "오늘 %s회",
        "Dict %s" to "사전 %s",
        "Search" to "검색",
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

        // Phase 3 & 4: Audio focus, external mic, Auto Enter exclusions, Voice lock test, Home/Vocab/Compare/Rewrite, Bubble/Tile
        "Mic busy" to "마이크 점유",
        "Cancelled" to "취소됨",
        "Undone" to "실행 취소",
        "Can't undo" to "취소 불가",
        "Fix last word" to "방금 말 고치기",
        "Undo last insert" to "직전 입력 되돌리기",
        "Soksak bubble" to "속삭 버블",
        "Auto Enter excluded apps" to "자동 엔터 제외 앱",
        "%s excluded" to "%s개 제외",
        "Package names where Auto Enter is skipped (comma or newline separated, e.g. com.kakao.talk, com.Slack)." to
            "자동 엔터를 적용하지 않을 앱 패키지명을 입력하세요(쉼표나 줄바꿈 구분, 예: com.kakao.talk, com.Slack).",
        "Audio focus while recording" to "녹음 중 오디오 포커스",
        "Choose what happens to music or videos playing on your phone while you dictate." to
            "받아쓰는 동안 재생 중인 음악이나 동영상을 어떻게 처리할지 선택해요.",
        "Lower volume" to "소리 줄이기",
        "Pause" to "일시정지",
        "Prefer Bluetooth or external mic" to "블루투스·외부 마이크 우선",
        "Route recording to a connected Bluetooth or wired microphone when available" to
            "블루투스나 유선 외부 마이크가 연결되어 있으면 우선 사용해요",
        "Voice test & tuning" to "목소리 테스트 · 보강",
        "Live voice test" to "실시간 목소리 테스트",
        "Speak normally to check your CAM++ match score and microphone level in real time." to
            "평소처럼 말하면서 CAM++ 유사도 점수와 마이크 입력 크기를 실시간으로 확인해요.",
        "Start" to "시작",
        "Stop" to "중지",
        "Play" to "재생",
        "Similarity %s" to "유사도 %s",
        "Clipping" to "클리핑",
        "Input %s dB" to "입력 %s dB",
        "Silence" to "무음",
        "Matched your voice" to "내 목소리 일치",
        "Below threshold" to "기준 미만",
        "Threshold %s" to "기준선 %s",
        "Couldn't start live voice test." to "실시간 목소리 테스트를 시작할 수 없어요.",
        "Reinforce with current room sample" to "현재 환경 샘플 보강",
        "Record 3 seconds of your voice here to adapt your profile to this environment." to
            "지금 환경에서 3초간 목소리를 녹음해 기존 프로필을 보강해요.",
        "Recording sample… %ss / 3.0s" to "샘플 녹음 중… %s초 / 3.0초",
        "Updating voice profile…" to "목소리 프로필 보강 중…",
        "Add room sample" to "현재 환경 샘플 보강",
        "Profile updated (similarity %s)." to "프로필을 보강했어요 (유사도 %s).",
        "Search history…" to "기록 검색…",
        "All" to "전체",
        "Sending to PC…" to "PC로 보내는 중…",
        "Changes saved" to "변경 사항을 저장했어요",
        "Learned: '%s' → '%s'" to "학습됨: '%s' → '%s'",
        "Learned %s: '%s' → '%s'" to "%s개 학습됨: '%s' → '%s'",
        "Not your voice" to "내 목소리 아님",
        "Nothing recognized" to "인식 결과 없음",
        "Transcription error" to "변환 오류",
        "Retry with model" to "모델 선택해 다시 시도",
        "original" to "원래 모델",
        "No matching dictations" to "일치하는 기록이 없어요",
        "Try a different keyword or app filter." to "다른 검색어나 앱 필터를 선택해 보세요.",
        "Recording" to "녹음",
        "This recording is no longer on the device." to "이 녹음은 더 이상 기기에 없어요.",
        "Models" to "모델",
        "No on-device model is downloaded." to "다운로드된 기기 내 모델이 없어요.",
        "Pick a recent dictation. It is re-run on every downloaded model with your current language, dictionary and style example." to
            "최근 받아쓰기를 고르면 현재 언어·단어장·말투 예시로 다운로드된 모든 모델에서 다시 돌려 봐요.",
        "Run all on every model (to log)" to "모든 녹음을 전체 모델로 실행 (로그)",
        "Running %s…" to "%s 실행 중…",
        "No saved recordings yet. Dictate something first (with history on)." to
            "저장된 녹음이 아직 없어요. 기록 보관을 켠 상태에서 먼저 받아써 보세요.",
        "(not transcribed)" to "(변환되지 않음)",
        "(empty)" to "(비어 있음)",
        "Edit word" to "단어 수정",
        "Search dictionary…" to "단어장 검색…",
        "Names and terms the recognizer gets wrong. We snap near-misses back to the correct spelling after you speak, fully on-device. Add known mishearings as aliases (comma-separated) for the tricky ones." to
            "음성 인식이 자주 틀리는 이름과 용어를 등록하세요. 말한 뒤 비슷한 오인식을 기기 안에서 올바른 표기로 자동 교정해요. 자주 틀리는 표현은 쉼표로 구분해 별칭으로 넣으세요.",
        "Word, or phrase to expand" to "단어 또는 확장할 문구",
        "Aliases (optional, comma-separated)" to "별칭 (선택, 쉼표로 구분)",
        "Expands to (optional snippet, e.g. an email)" to "확장 결과 (선택, 예: 이메일 주소)",
        "Add" to "추가",
        "No words yet." to "아직 등록된 단어가 없어요.",
        "No matching words." to "일치하는 단어가 없어요.",
        "Empty transcript. Try again." to "인식된 내용이 없어요. 다시 시도해 주세요.",
        "That recording is no longer on this device." to "해당 녹음이 더 이상 이 기기에 없어요.",
        "Didn't sound like your registered voice, so nothing was typed. Retry to transcribe it anyway." to
            "등록된 내 목소리와 달라 입력하지 않았어요. 다시 시도를 누르면 그대로 변환할 수 있어요.",
        "Didn't catch any audio. Tap and speak a little longer." to "소리가 잡히지 않았어요. 탭해서 조금 더 길게 말해 주세요.",

        // Phase 5: Bubble pills, notifications, LockHandle, Home saved units
        "No voice" to "음성 없음",
        "Not sent" to "미전송",
        "Copied" to "복사됨",
        "No access" to "권한 끊김",
        "No PC" to "PC 미연결",
        "PC clip" to "PC 복사",
        "PC typed" to "PC 입력",
        "To PC" to "PC 전송",
        "Not you" to "타인 음성",
        "No text" to "결과 없음",
        "Failed" to "실패",
        "Tap to dictate · hold for the menu" to "탭해서 받아쓰기 · 길게 눌러 메뉴 열기",
        "Soksak: dictate to PC" to "속삭: PC로 받아쓰기",
        "%sm" to "%s분",
        "%sh" to "%s시간",
        "%s (loading)" to "%s (불러오는 중)",

        // Phase 5: AccessibilityConsent
        "Turn on auto-insert" to "자동 입력 켜기",
        "Soksak uses Android's Accessibility service for one job: typing your dictated text into the field you're focused on." to
            "속삭은 Android 접근성 서비스를 오직 한 가지 목적에만 사용해요: 받아쓴 글을 현재 선택된 입력창에 바로 써 넣는 일이에요.",
        "What it accesses" to "접근하는 내용",
        "The text field you're currently focused in, so it can place your text there." to
            "글을 써 넣을 수 있도록 현재 포커스된 텍스트 입력창만 확인해요.",
        "How it's used" to "사용 방식",
        "Only to insert your text. Nothing is collected, stored, logged, or sent off your phone." to
            "오직 글을 입력하는 데만 쓰여요. 화면 내용을 수집·저장·기록하거나 기기 밖으로 보내지 않아요.",
        "You stay in control" to "언제든 제어 가능",
        "Turn it off anytime in Android Settings → Accessibility, or skip it and paste manually." to
            "Android 설정 → 접근성에서 언제든 끌 수 있고, 건너뛰고 직접 붙여넣기로 써도 돼요.",
        "I understand, open settings" to "이해했어요, 설정 열기",
        "Not now" to "나중에",

        // Phase 5: OnboardingActivity
        "%s arriving · %s%% · keep going" to "%s 받는 중 · %s%% · 계속 진행하세요",
        "Talk anywhere.\nKeep everything." to "어디서든 말하세요.\n내 폰에만 남겨요.",
        "Soksak turns your voice into text, right on your phone. Setup takes a minute." to
            "속삭은 내 폰에서 바로 목소리를 글로 바꿔요. 설정은 1분이면 끝나요.",
        "WhatsApp · Gmail · Slack · Notes · anywhere you type" to "카카오톡 · Gmail · Slack · 메모 · 입력하는 모든 곳",
        "Get started" to "시작하기",
        "100% on-device · open source" to "100% 기기 내 처리 · 오픈소스",
        "Your voice never leaves this phone" to "목소리는 이 폰 밖으로 나가지 않아요",
        "Other dictation apps send your voice to a server. Soksak doesn't, so it sets itself up here. Takes about a minute." to
            "다른 받아쓰기 앱은 목소리를 서버로 보내요. 속삭은 보내지 않아서 이 기기에 바로 준비해요. 약 1분 걸려요.",
        "Setting up" to "준비 중",
        "Works offline · no account · nothing uploaded" to "오프라인 동작 · 계정 없음 · 업로드 없음",
        "Try again" to "다시 시도",
        "Continue" to "계속",
        "Continue while it sets up" to "준비하는 동안 계속하기",
        "READY" to "준비됨",
        "FAILED" to "실패",
        "STARTING" to "시작 중",
        "Let Soksak hear you" to "속삭이 목소리를 들을 수 있게 해 주세요",
        "This is the one thing it genuinely can't work without. Your audio is turned into text by the model you just downloaded. Never uploaded." to
            "이 권한 없이는 받아쓰기가 동작할 수 없어요. 방금 받은 기기 내 모델이 목소리를 글로 바꾸며, 외부로 업로드하지 않아요.",
        "Microphone allowed" to "마이크 허용됨",
        "Microphone is blocked" to "마이크 권한이 차단되어 있어요",
        "Android won't ask again. Open App info → Permissions → Microphone and switch it on." to
            "Android에서 권한을 다시 묻지 않아요. 앱 정보 → 권한 → 마이크에서 직접 켜 주세요.",
        "Open settings" to "설정 열기",
        "Allow microphone" to "마이크 허용",
        "Set up later" to "나중에 설정하기",
        "Auto-insert is on" to "자동 입력이 켜졌어요",
        "Your text will drop straight into whatever you're typing in." to "받아쓴 글이 지금 입력 중인 창에 바로 들어가요.",
        "No problem, clipboard it is" to "괜찮아요, 클립보드로 쓸게요",
        "Without auto-insert, Soksak copies your finished text so you can paste it yourself. You can enable auto-insert anytime in Settings." to
            "자동 입력 없이도 받아쓴 글을 클립보드에 복사해 드려요. 설정에서 언제든 자동 입력을 켤 수 있어요.",
        "Let it type for you" to "대신 입력할 수 있게 해 주세요",
        "It only inserts your text. It never reads your screen." to "받아쓴 글만 입력해요. 화면 내용은 읽지 않아요.",
        "Downloaded app" to "설치된 앱",
        "Find this switch and turn it on." to "이 스위치를 찾아 켜 주세요.",
        "Android will ask you to confirm. That's normal." to "Android가 확인 창을 띄울 수 있어요. 정상적인 절차예요.",
        "Open Accessibility settings" to "접근성 설정 열기",
        "I've already turned it on" to "이미 켰어요",
        "Skip, I'll paste manually" to "건너뛰기, 직접 붙여넣을게요",
        "Show the tap-to-talk bubble" to "탭해서 말하는 버블 띄우기",
        "Appears when there's a text field to type into, and goes away when you're done." to
            "입력할 수 있는 창이 있을 때 나타나고, 끝나면 사라져요.",
        "Allow" to "허용",
        "Try it once" to "한 번 말해 보세요",
        "Tap the circle and read this aloud, or say anything you like." to
            "동그라미를 눌러 아래 문장을 읽거나, 아무 말이나 해 보세요.",
        "Let's meet with Sarah at two thirty tomorrow to go over the launch plan." to
            "내일 오후 두 시 반에 지수랑 만나서 출시 일정 같이 확인해 보자.",
        "Speech model %s%% · almost there" to "음성 모델 %s%% · 거의 다 됐어요",
        "Needs the microphone · go back a step" to "마이크 권한이 필요해요 · 이전 단계로 돌아가세요",
        "Tap to talk" to "눌러서 말하기",
        "That was all on your phone." to "모든 과정이 이 폰 안에서 끝났어요.",
        "No account, no upload, no server. Here's what you just said:" to "계정도, 업로드도, 서버도 없어요. 방금 하신 말이에요:",
        "Soksak wrote" to "속삭이 받아쓴 글",
        "Nice, that worked" to "좋아요, 잘 동작했어요",
        "Skip for now" to "지금은 건너뛰기",
        "You're all set." to "준비가 모두 끝났어요.",
        "Tap the bubble to talk, and tap again to finish. Hold it for models and settings. Everything stays on your phone." to
            "버블을 눌러 말하고, 다시 눌러 끝내세요. 길게 누르면 모델과 설정 메뉴가 열려요. 모든 내용은 이 폰에만 남아요.",
        "Downloading" to "받는 중",
        "Teach it your words" to "자주 쓰는 단어 가르치기",
        "Names, jargon, contacts. All learned on-device." to "이름, 전문 용어, 연락처까지 모두 기기 안에서 학습해요.",
        "%s set up" to "%s개 설정됨",
        "Set up" to "설정하기",
        "Every permission here can be changed later in Settings." to "모든 권한은 나중에 설정에서 언제든 바꿀 수 있어요.",
        "Start using Soksak" to "속삭 시작하기",

        // Phase 5: RewriteActivity
        "Dictation corrections" to "받아쓰기 교정",
        "Tap to fix a mis-heard name after dictation." to "받아쓰기 후 잘못 인식된 이름이나 단어를 탭해서 바로 고쳐요.",
        "Dictated ✓" to "받아쓰기 완료 ✓",
        "Got a name wrong? Tap to fix." to "틀린 단어가 있나요? 탭해서 고치세요.",
        "That took too long. Try again." to "응답 시간이 초과됐어요. 다시 시도해 주세요.",
        "Not enough memory for this model. Try a smaller model in Settings." to
            "이 모델을 돌리기에 메모리가 부족해요. 설정에서 더 작은 모델을 선택해 보세요.",
        "Transcription failed. Try again." to "변환에 실패했어요. 다시 시도해 주세요.",
        "Auto Enter %ss" to "자동 엔터 %s초",
        "Auto-stop %ss" to "자동 중지 %s초",
        "Auto-stop off" to "자동 중지 꺼짐",
        "Not enrolled yet" to "아직 등록되지 않음",
        "Registered" to "등록됨",
        "History off" to "기록 보관 꺼짐",
        "Keep history · %s" to "기록 보관 · %s",
        "Microphone permission denied." to "마이크 권한이 거부됐어요.",
        "Nothing to insert. Try again." to "입력할 내용이 없어요. 다시 시도해 주세요.",
        "On-device model not downloaded. Open Settings → Models & language." to
            "기기 내 모델이 아직 없어요. 설정 → 모델 · 언어에서 받아 주세요.",
        "Finishing setup" to "준비 마무리 중",
        "Your speech model is still downloading. I'll start listening the moment it's ready." to
            "음성 모델을 아직 받는 중이에요. 준비가 끝나면 바로 듣기 시작할게요.",
        "Speak now. I'll stop when you pause." to "지금 말씀하세요. 말을 멈추면 자동으로 끝나요.",
        "Speak now. Tap Done when you're finished." to "지금 말씀하세요. 다 말하면 완료를 누르세요.",
        "Discard" to "버리기",
        "Insert" to "입력",
        "Your recording is saved on this device. Nothing was lost." to
            "녹음은 이 기기에 안전하게 저장돼 있어요. 잃어버린 내용은 없어요.",
        "Record again" to "다시 녹음",

        // Phase 5: LearnedVocabActivity, ContactsImportActivity, FixDictationActivity
        "When you fix a name while reviewing dictation, Soksak remembers it so it's right next time. Tap ✕ to undo anything it learned by mistake." to
            "받아쓰기를 수정할 때 고친 이름이나 단어를 속삭이 기억해 다음부터 올바르게 써요. 잘못 학습된 항목은 ✕를 눌러 취소할 수 있어요.",
        "No auto-learned words yet." to "아직 자동으로 학습된 단어가 없어요.",
        "heard \"%s\", inserts \"%s\"" to "\"%s\"로 들리면 \"%s\"(으)로 입력",
        "Undo" to "되돌리기",
        "Names are split into individual words so company/role labels don't get added as one entry. Uncheck anything you don't want." to
            "회사명이나 직함이 한꺼번에 들어가지 않도록 이름을 단어별로 나눴어요. 필요 없는 항목은 체크를 풀어 주세요.",
        "Contacts permission denied. Enable it in system settings to import." to
            "연락처 권한이 거부됐어요. 가져오려면 시스템 설정에서 권한을 허용해 주세요.",
        "Reading contacts…" to "연락처 읽는 중…",
        "No new names found." to "새로 추가할 이름이 없어요.",
        "Select all" to "전체 선택",
        "Added %s to dictionary" to "단어장에 %s개를 추가했어요",
        "Add %s to dictionary" to "단어장에 %s개 추가",
        "Fix a word" to "단어 고치기",
        "No recent dictation to fix." to "고칠 최근 받아쓰기가 없어요.",
        "Close" to "닫기",
        "Tap the word the recognizer got wrong, then type the correct spelling. We'll remember it for next time." to
            "잘못 인식된 단어를 누르고 올바른 표기를 입력하세요. 다음부터 기억해서 맞게 써요.",
        "Tap each wrong word to edit it, then tap Save to remember them for next time." to
            "잘못 인식된 단어를 각각 눌러 고친 뒤 저장을 누르면 다음부터 기억해서 맞게 써요.",
        "Apply" to "적용",
        "Save (%s)" to "저장 (%s)",
        "Correct \"%s\"" to "\"%s\" 고치기",
        "Correct spelling" to "올바른 표기",
        "Learned: %s → %s" to "학습됨: %s → %s",
        "Learned %s words" to "%s개 단어를 학습했어요",

        // Phase 5: DeviceFit & AppUpdater
        "This phone is about %sMB short of free space for the speech model. Free some up and reopen Soksak, or the download will stop partway." to
            "음성 모델을 받기엔 저장 공간이 약 %sMB 부족해요. 공간을 조금 비우고 속삭을 다시 열어 주세요. 그렇지 않으면 다운로드가 중간에 멈출 수 있어요.",
        "unknown RAM" to "RAM 확인 불가",
        "This device: %s — recommended: %s" to "이 기기: %s — 추천: %s",
        "GitHub's hourly limit for anonymous checks is used up. Try again later." to
            "GitHub 익명 확인 시간당 한도를 모두 썼어요. 잠시 후 다시 시도해 주세요.",
        "Couldn't find %s." to "%s을(를) 찾을 수 없어요.",
        "GitHub returned %s." to "GitHub에서 오류 %s을(를) 반환했어요.",
        "release %s" to "릴리스 %s",
        "Release %s has no %s." to "릴리스 %s에 %s 파일이 없어요.",
        "GitHub didn't return a download link (%s)." to "GitHub에서 다운로드 링크를 받지 못했어요 (%s).",
        "the releases" to "릴리스 목록",
        "Latest release '%s' is not an app build." to "최신 릴리스 '%s'는 앱 빌드가 아니에요.",
        "Build %s has no APK attached." to "빌드 %s에 APK 파일이 없어요.",
        "the code patch" to "코드 패치",
        "Empty code patch." to "코드 패치 파일이 비어 있어요.",
        "Code patch download too large." to "코드 패치 용량이 너무 커요.",
        "Code patch size out of bounds: %s" to "코드 패치 크기가 허용 범위를 벗어났어요: %s",
        "Code patch exceeds expected size (%s bytes)." to "코드 패치 크기가 예상 크기(%s바이트)를 초과했어요.",
        "Code patch size mismatch: expected %s, got %s." to "코드 패치 크기가 일치하지 않아요(예상 %s, 실제 %s).",
        "the APK" to "APK 파일",
        "Empty download." to "다운로드된 파일이 비어 있어요.",
        "Installer opened. Confirm there to finish." to "설치 화면을 열었어요. 거기서 확인을 누르면 완료돼요.",
    )
}

/** [en] in the Settings language. */
fun tr(en: String): String = if (I18n.korean) I18n.KO[en] ?: en else en

/**
 * A model's "~264MB · tuned for short clips" in the app's language. The model table is data, not
 * a tr() call, so the note stayed English on a Korean screen; sizes and names pass through.
 */
fun localizedModelNote(sizeLabel: String): String = sizeLabel.split(" · ").joinToString(" · ") { tr(it) }

/** [tr] then `String.format` with [args] (templates use `%s`). */
fun trf(en: String, vararg args: Any?): String = tr(en).format(*args)
