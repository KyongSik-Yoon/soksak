# 속삭 (Soksak) — Sam의 OpenWispr 포크 (KyongSik-Yoon/soksak, 공개)

이 문서는 어느 세션에서든 개발을 바로 이어가기 위한 기준 문서다. 코드와 어긋나면 `/resync`로 맞춘다.
변경 이력은 `.claude/CHANGELOG.md`, 경로 검증은 `scripts/check-harness-refs.sh`.

## 세션 시작 체크리스트
1. 이 파일과 `.claude/CHANGELOG.md` 맨 위 항목을 읽는다 (마지막 상태, 사용자 폰 확인 결과).
2. `scripts/check-harness-refs.sh` — 실패하면 먼저 `/resync`.
3. 원본 반영이 필요할 때만: `git remote add upstream https://github.com/RohitAg13/openWispr.git && git fetch upstream`
   후 필요한 커밋만 cherry-pick (제거한 Parakeet/LLM 관련 변경은 가져오지 않는다).
4. 배포는 `/release`, 모델 추가는 `/convert-model`.

## 목적과 결정 사항
- 목표: 휴대폰만으로 Claude에게 **한국어 음성 프롬프트**를 내려 개발한다. Typeless/Wispr Flow 수준의 인식과
  플로팅 버튼 사용성을 **로컬 Whisper**로 구현한다. 앱스토어 배포 없음, 개인용.
- 원본: RohitAg13/openWispr (MIT). 포크 네트워크에서 분리(detach). 2026-11-10 공개 전환(저작권 점검·고지·서명 키 교체·앱 ID 변경 후). 원본 업데이트는 `upstream` remote로 수동 반영.
- 이름: 2026-11-10 OpenWispr → **속삭(Soksak)**으로 바꿨다. 원작이 Play 스토어에 같은 이름으로 있어 혼동을 피하고, README 맨 위에 포크임을 밝힌다.
  저장소도 `soksak`으로 rename(옛 주소는 GitHub가 리다이렉트). 아이콘은 Dusk 그라데이션 배경 위 투톤 'S' 파동 리본 모노그램(`ic_mark` · `ic_launcher_foreground` · `ic_launcher_monochrome`), 스플래시 배경은 자주색 #3B2F4A.
  앱 색도 원작의 코랄 "muted sunset"에서 보라 계열 "dusk"(`android/app/src/main/java/com/voicerewriter/ui/Theme.kt`, 버블·모델 메뉴·레일은 같은 값을 자체 상수로)로 바꿨다 — 원작과 똑같아 보이지 않게. 레이아웃·폰트는 원작 것 유지.
  화면 문구만 바꾸고 저장·등록된 식별자는 유지: `OpenWisprAccessibilityService`(접근성 활성화가 컴포넌트 이름에 묶임), 로그 태그 `OpenWisprA11y`,
  Kotlin 패키지 `com.voicerewriter`. 앱 ID는 공개 준비 때 서명 키와 함께 바꿨다(아래 빌드·배포 절).
- 확정된 결정
  - 음성 인식: Whisper(CPU `whisper.cpp`, NPU `sherpa-onnx` QNN) + **Cohere 2 Nano**(CPU `sherpa-onnx` ONNX Runtime, 2026-12-09 추가). 기본 Tiny/Base/Small과 SenseVoice는 쓰지 않아 2026-11-09 제거했다(`ModelDownloader`의 RETIRED 목록이 폰에서 파일을 지운다). Moonshine(tiny→Base Korean)은
    2026-11-08 추가했다가 2026-11-09 제거 — 라우팅 벤치에서 소음에 매우 약하고(0dB 97% CER) 다른 모델 대비 장점이 없었다. Parakeet, Hinglish, LLM(AI polish, Rewrite), Smart cleanup(규칙 기반 정리)은 제거 상태 유지.
  - 클라우드 STT(Groq/OpenAI/Custom, 원작에서 물려받음)는 2026-11-11 제거했다. 음성 인식은 온디바이스뿐이다. 저장된 `sttProvider`·`sttEndpoint`·`sttKey`는 다음 설정 저장 때 폰에서 지워진다.
  - 기본 언어 한국어. 한국어+영어 개발 용어가 섞인 발화가 주 사용 사례. 받아쓰기 언어가 저장돼 있지 않으면(새 설치, 설정을 한 번도 저장하지 않은 설치) 폰 언어로 받아쓴다(`DictationLanguage.forDevice`, Whisper가 모르는 언어면 영어; 2026-12-10 — 그전엔 코드 기본값이 영어라 한국어 폰의 첫 받아쓰기가 영어였다). 설정을 한 번 저장하면 그 값이 고정된다.
  - 조용히 말하기는 주변이 조용할 때만 쓴다(2026-11-22 결정). TV·다른 목소리가 있으면 조용히 말하기를 끄고 평소 목소리로 — 상시 화자 게이트가 자동 중지를 지키고, 겹치면 "내 목소리만". 조용히 말하기의 자동 중지가 TV 소리에 안 끝나는 것은 고치지 않는다: 크기 차이 규칙과 속삭임 프로필 게이트(로컬 브랜치 `whisper-gate`, 미병합)를 합성 시뮬레이션으로 봤는데 둘 다 말 도중 끊김으로 바뀌었다(`.claude/CHANGELOG.md` 2026-11-22). 실제 속삭임 녹음으로 다시 재기 전에는 되살리지 않는다.
  - Turbo q5_0은 느리고 이득이 없어 제거, q4_0만 유지.
  - GPU 가속은 Vulkan, OpenCL 모두 CPU보다 느려 제거(아래 GPU 절). 다시 시도하지 않는다.
  - Android 전용. macOS 앱은 사용자가 맥을 쓰지 않아 2026-11-10 지웠고, 원본의 홍보 사이트·Play 스토어
    메타데이터(fastlane)·태그 릴리스 워크플로·브랜드 자료도 함께 지웠다. 되살리지 않는다.
    벤치·모델 패키징 워크플로 변경은 CI를 돌리지 않는다(paths-ignore).
  - 홈페이지: `docs/index.html` 한 파일(빌드 없음)을 GitHub Pages(main의 /docs)로 낸다 — https://soksak.ksyoon.com/ (2026-11-15부터, 저장소 homepage도 이 주소; 옛 주소 kyongsik-yoon.github.io/soksak/은 GitHub가 301로 넘긴다).
    도메인 `ksyoon.com`은 사용자가 Cloudflare Registrar에서 샀다. DNS도 Cloudflare: `soksak` CNAME → `kyongsik-yoon.github.io`(**DNS only** — 프록시를 켜면 GitHub가 HTTPS 인증서를 못 갱신), TXT `_github-pages-challenge-KyongSik-Yoon`(GitHub 계정의 도메인 소유 인증, 지우지 말 것). `docs/CNAME`이 커스텀 도메인 설정이라 지우면 연결이 풀린다.
    한 가지 차분한 화풍(고운바탕 제목, dusk 색, 둥근 시트가 겹쳐 넘어감; 첫 화면은 소리 파형이 마크를 지나 글 리본으로 나오는 그림). 같은 분야 제품(Wispr Flow 등)의 배색·문구를 닮게 만들지 않는다.
    버블 장 바로 다음이 "PC로 보내기" 장(`#pc`, 2026-11-11 — 사용자에게 가장 중요한 기능이라 따로 크게): 잠긴 폰의 위젯(또는 PC 전송을 켠 버블)을 누르면 듣고, 글 조각이 점선을 타고 날아가 컴퓨터 화면의 입력창에 찍히는 시연. 두 방식을 번갈아 돌고 탭·위젯·버블을 눌러 다시 볼 수 있다. 실제 동작대로 글은 말이 끝난 뒤 한 번에 간다.
    조용히 말하기 장 다음은 "내 목소리 등록" 장(`#voice`): CAM++ 상시 화자 게이트와 시끄러운 곳용 수동 VoxLock NPU 음성 분리를 탭으로 시연하고, 버블 시연에도 진행률 링·길게 눌러 여는 메뉴·`내 목소리만` 토글(세이지 그린 배지)을 반영했다.
    이전 판은 `docs/scenes.html`(장마다 화풍이 다른 판)과 `docs/classic.html`(첫 버전)로 보존.
    dusk 팔레트·마크를 그대로 쓰고, 숫자(CER 등)는 이 문서의 벤치 값과 맞춘다. 기능·모델이 바뀌면 함께 고친다. `docs/**`만 바뀐 커밋은 CI를 돌리지 않는다.

## 빌드·배포 흐름 (폰에 올리는 빌드는 CI가 만든다)
로컬 확인: SDK는 `~/Android/Sdk`(`android/local.properties`, gitignore), JDK 25(CI와 동일, 컴파일 대상은 Java 17) → `cd android && ./gradlew :app:assembleRelease :app:testReleaseUnitTest`.
로컬 APK에는 sherpa JNI가 없어(CI `sherpa-qnn` 잡 산출물) NPU 모델은 동작하지 않는다.
1. `main`에 push(`*.md`, `.claude/**`, `scripts/**`, `docs/**`, `daemon/**`, 벤치·모델 워크플로만 바뀐 경우 제외) → `.github/workflows/ci.yml`(`concurrency` 그룹 `android-ci-<ref>`로 릴리스 순서 직렬화)의 "Android build & unit tests"가 `scripts/check-harness-refs.sh` 검증 후 `:app:assembleRelease :app:packageCodePatch :app:testReleaseUnitTest` 실행 (~4.5분).
2. 성공하면 Release `build-<run_number>`(제목 `Soksak <version> (build <run>)`, 구버전 자동 업데이트 무중단 호환용 태그 유지)에 `soksak-<version>.apk`, `soksak-patch-<run>.json`, `soksak-patch-<run>.dex.gz`를 올리고 최근 5개만 남긴다.
   versionCode = `1000 + run`, versionName = `<version>+<run>` (`android/gradle.properties`의 `soksak.version`, 현재 `1.0.0` — 2026-12-07 정식 1.0.0 전환).
   설정 화면에는 `1.0.0 · build N`으로 보인다.
3. 폰의 앱이 Home에 돌아올 때 새 빌드를 감지해 업데이트 창과 배너를 띄운다 (`UpdatePrompt.kt`, `AppUpdater.kt`).
- 의존성: `settings.gradle.kts`가 Google의 Maven Central 미러를 Central보다 먼저 쓰고, 미사용 `flatDir`은 제거했다. Central은 Kotlin 컴파일러 jar를 GitHub
  릴리스 다운로드로 넘기는데, 그게 504를 내던 2026-11-08 저녁 내내 CI가 실패했다. sherpa는 AAR을 쓰지 않고 CI `sherpa-qnn` 잡이 컴파일용 QNN 헤더(`qnn-include`)만 `gh release download`(토큰)로 받아 JNI를 빌드한다.
- 상태 확인: `scripts/ci-wait.sh` (커밋 SHA의 CI를 기다려 결과·APK 링크·실패 로그 출력).
- 서명: 저장소 밖의 고정 키(사용자 PC `~/.config/soksak-signing/`, alias `soksak`, 비밀번호 파일 포함 — 잃으면 다시 재설치)로 서명 → 덮어 설치 가능.
  CI는 Secret `SOKSAK_KEYSTORE_BASE64`·`SOKSAK_KEYSTORE_PASSWORD`를 풀어 `SOKSAK_KEYSTORE_FILE`/`_PASSWORD`로 넘기고, main push에 Secret이 없으면 실패한다.
  로컬 빌드는 서명 없는 APK(`app-release-unsigned.apk`)라 폰에 업데이트로 못 깐다. 폰 빌드는 2026-11-19부터 release(debuggable 아님 — adb `run-as`로 연동 코드·녹음을 읽을 수 없게)이고, 단위 테스트도 release 변형에서 돈다(`testBuildType`). 예전 커밋 키(debug.keystore, pw android)는 공개 전 2026-11-10 교체·삭제했다.
- 앱 ID: `io.github.kyongsikyoon.soksak` (2026-11-10, 이전 `com.voicerewriter.dev` — 바꿀 때 폰에서 새 앱으로 설치, 설정 → General 백업/복원으로 단어장·설정을 옮김).

## 모델
- 목록: `WhisperModelManager.MODELS` — `small-acft`(FUTO, 기본 — FUTO 서버의 q8_0 파일을 그대로 이 저장소 Release `model-acft-small-q8_0`에 올려 거기서 받는다, 2026-11-13), `cohere-transcribe-2-nano`(`Cohere 2 Nano`, `SpeechEngine.SHERPA_COHERE`, 배지 `CN`, 2026-12-09 추가 — `Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4` Apache 2.0 4-bit ONNX를 `.github/workflows/cohere-model.yml` 경로로 Release `model-cohere-transcribe-2.0-nano-int4`에 `tar.bz2`(274MB)로 패키징; 14개 지원 언어 정규화·28초 창 분할·`<|clean|>` 모드·`.github/patches/sherpa-qnn.patch` 6→12 tok/s 상한 완화. 로컬 144클립 벤치: 전체 CER 22.6% / FLEURS 한국어 3.6·4.3·43.8·4.3% / RTF 0.042로 `small-acft` 대비 4.3배 빠르고 무음 환각 0건; 프롬프트 미지원이라 영어 개발 용어는 한글 음차 경향이 있어 `VocabCorrector`와 병용; 폰 실사용 확인(build-214): 한국어 인식 매우 우수), `turbo-acft-q4`(Large v3 Turbo ACFT q4_0), `medium-npu`, `turbo-acft-npu`.
- 라우팅 벤치(`route-bench.yml`, 깨끗함/카페소음 10dB/0dB/아주 작은 소리, CER): Turbo 12.0/15.2/63.2/12.7%,
  Small ACFT 13.1/19.5/56.4/16.3%(Turbo의 1/5 시간), SenseVoice 20.6/27.8/51.7/21.4%(가장 빠름), Moonshine Base 21.4/40.9/97.5/38.7%.
  소리 크기·SNR 기반 자동 선택은 아직 검증 안 됨(첫 규칙은 SNR 기준값이 틀려 발동 안 함). 사용자 경험: 속삭임은 Whisper(Small ACFT)가 잘 들음.
  실제 속삭임 10문장(폰, 2026-11-11, Compare "Run all" → logcat `SoksakBench`, 로드 제외): Small ACFT CPU 35.1% / 문장당 1.4초, Medium NPU 35.5% / 2.1초, Small ACFT NPU 38.9% / 0.7초 — Medium의 합성 "아주 작은 소리" 우위(14.4 vs 19.7%)는 실제 속삭임에선 안 나타남. 화자 1명·표본 10개, 영어 용어 음역은 오답으로 셈.
- 벤치마크: `.github/workflows/bench-models.yml` + `scripts/bench_models.py` — FLEURS ko_kr test 40문장(539초)을 앱과 같은 설정으로.
  2026-11-08 결과(CER / x86 4스레드 RTF): Turbo 3.3%/2.43, Moonshine Base 5.0%/0.20, Small ACFT 5.7%/0.53, SenseVoice int8 7.1%/0.14,
  SenseVoice fp32 7.3%/0.17(→ 제거), Moonshine tiny 7.7%/0.13. 낭독체라 개발 용어 섞인 발화는 반영 못 함. 속도 비율만 폰에 옮겨진다. `engine` 필드(`SpeechEngine`)로 런타임을 나눈다(`OnDeviceStt`가 분기).
- sherpa 모델(`LocalSherpaStt.kt`): NPU용 tar.bz2 번들을 이 저장소 Release에서 받아 `models/<bundle>/`에 필요한 파일만 풀고
  압축본은 지운다(commons-compress). sherpa는 AAR을 쓰지 않는다(2026-11-09): Kotlin API를 `android/app/src/main/java/com/k2fsa/sherpa/onnx`에 vendoring(sherpa@347ec76),
  JNI .so는 CI `sherpa-qnn` 잡이 같은 커밋으로 빌드해 `app/src/main/jniLibs/arm64-v8a`(gitignore)에 넣는다. 둘의 커밋이 다르면 JNI가 필드를 못 찾는다.
- ACFT 모델(`acft = true`)은 audio_ctx 하한 128로 클립 길이에 맞춰 돌린다 (일반 모델은 768). `jni.c`의 `audio_ctx_floor`.
  일반 Whisper를 짧은 audio_ctx로 돌리면 반복·붕괴한다 — 하한을 낮추지 말 것.
- Turbo는 공개 ggml이 없어 `.github/workflows/convert-model.yml`(workflow_dispatch)로 HF safetensors → ggml → 양자화 후
  이 저장소 Release(`model-*`, pre-release)에 올린다. 앱이 받는다(`releaseTag` 필드, 공개라 토큰 불필요).
- **Medium (NPU)**(`medium-npu`, `SpeechEngine.QNN_WHISPER`): OpenAI whisper-medium의 SM8850용 QNN 컨텍스트 바이너리
  (encoder.bin/decoder.bin + tokens.txt). `.github/workflows/npu-model.yml`이 sherpa의 QNN 모델 라이브러리(`asr-models-qnn-2`의 linux-x64판)를
  sherpa `ghcr.io/k2-fsa/qnn-sdk:2.40` 이미지에서 `qnn-context-binary-generator`로 컴파일해 Release `model-qnn-whisper-medium-sm8850`(pre-release)에 올리고,
  앱이 받는다. 폰에서 모델 라이브러리를 컴파일하는 방식(build-66~70)은 디코더 그래프 최종 처리 중 프로세스가 끝나 버렸다 → 쓰지 않음
  (APK에서 libQnnHtpPrepare.so도 뺌). sherpa QNN 디코더는 토큰을 `입력 초 × 6`개(시작·힌트 토큰 포함)에서 끊으므로, `LocalSherpaStt.windows`로 14초 이하 창으로 자르고 `paddedForTokenBudget`로 무음을 붙여 초당 12토큰을 보장한다. 단어장 프롬프트는 넣지 않는다 — 토큰마다 디코더 1스텝(창마다 반복, 단어장을 채우면 Medium 31초 기준 약 12초 추가)이라 만들지 않기로 결정(2026-11-10). 단어장 사후 교정(`VocabCorrector.correct`)은 NPU에도 적용된다. 예외로 Medium 한국어에만 문장부호 힌트 6토큰(`<|startofprev|> 네, 알겠어.`, `LocalSherpaStt.qnnHint`, 패치의 `promptTokens`)을 디코드 앞에 넣는다: 힌트가 없으면 14초 창 전체에 부호가 안 찍히는 일이 있었고, PC 비교(같은 가중치, 3분 연기 음성)에서 마침표 30→52, 쉼표 11→23, 누락 없음. Small ACFT는 같은 힌트로 문장이 빠지고 반복 붕괴가 나와 적용하지 않는다. 무음에서는 `네.`/`네, 알겠습니다.`가 나오므로 Silero가 말(0.1초 이상 연속)을 못 찾은 창의 그 출력만 버린다(`isHintEcho`, 자체 인스턴스 — 음량 비교는 실제 환경의 빈 입력에서 뚫렸다). 조용히 말하기에서는 Silero가 속삭임을 못 들으므로 대신 `QuietSpeechDetector.hasSpeech`(방 소음 대비 음량, 0.1초 연속)로 판단한다 — 처음엔 아예 버리지 않았는데 무음에서 "네."가 남았다(2026-11-11). 다만 그 음량 검사는 0.1초짜리 소리면 통과하고 조각은 같은 검사를 통과해야 디코더로 가므로(`StreamingWhisper.decode`), 조용히 말하기에서는 힌트 글 자체("네, 알겠어.")만 나온 창은 오디오와 상관없이 버린다(`dropsEcho`, 2026-11-23 — 아무 말 없이 0.4초 소리 하나 든 2.4초 녹음이 "네, 알겠어."를 입력했다, 폰 로그; 대가는 정확히 그 말을 속삭인 답). "네."·"네, 알겠습니다."는 여전히 오디오로 판단. 힌트가 실제 말 앞에 붙는 경우는 "네, 알겠어."가 실제 답이기도 해 잘라내지 않는다(관측된 적 없음). 말이 있는 창에서 힌트 글("네, 알겠어.")만 나오면(조용히 말하기 제외) 그 창을 CPU Small ACFT로 다시 변환한다(`retriesEcho`/`echoRetry`, 2026-11-26 사용자 결정 — Turbo NPU가 -46dB 분리 녹음 2.6초를 "네, 알겠어."로 냈고 Small ACFT는 실제 말을 받아 적었다, Compare. 힌트는 모델 로드 때 고정이라 NPU로 힌트 없이 다시 못 돌린다. Small이 없으면 그 창은 버림. 로그 `hint echo, small-acft -> N chars`). CI는 sherpa 소스에 `.github/patches/sherpa-qnn.patch`를 적용한다(인코더 출력을 디코드당 한 번만 복사, 괄호·음표 같은 non-speech 토큰 억제(CPU의 `suppress_nst`와 동일), 입력·출력 버퍼를 rpcmem 한 덩어리로 등록해 실행마다 복사하지 않음(안 되면 복사로 폴백, 로그 `QNN shared memory`), `promptTokens` 필드로 지정한 토큰을 시작 토큰 앞에서 디코드, 단계별 시간·QNN 프로파일 로그 — 설정 "NPU 진단 로그"(`npuDiagnostics`, 기본 끔)를 켰을 때만 동작. 캐시 키가 패치 해시라 바꾸면 자동 재빌드).
  `NpuSupport`가 칩을 판별한다(SM8850 = Hexagon v81, SM8750 = v79). NPU 모델은 그 칩용 번들이 있는 것만 목록에 보인다(`WhisperModel.socs`, `availableOn`): Medium은 SM8850만, Turbo는 둘 다. CI `sherpa-qnn` 잡이 sherpa v2.0.1 JNI를 QNN 켜고(정적 ORT, TTS 끔) 빌드해
  jniLibs로 넣는다(actions/cache, sherpa의 QNN 헤더만 씀). QNN 런타임(libQnnHtp/System, v79·v81 Stub/Skel)은 Qualcomm이 Maven에 올린 `com.qualcomm.qti:qnn-runtime:2.40.0`에서 Gradle이 받고 나머지 .so는 `packaging.jniLibs.excludes`로 뺀다(2026-11-13 — 전에는 sherpa가 재배포한 묶음이었는데 라이선스 파일이 없고 Qualcomm 원본과 크기도 달랐다).
  라이선스는 Qualcomm AI Stack License(POM 표기 "Qualcomm AI Hub Model License"): 앱에 포함된 오브젝트 코드로만 배포 가능하고 **NOTICE 파일을 지우면 안 된다** → `qnnNotice` 태스크가 AAR의 NOTICE.txt를 `qualcomm_qnn_notice.txt` asset으로 꺼내 라이선스 화면 끝에 보여 준다. 버전을 올리면 헤더(sherpa `qnn-include`)·AAR·모델 컴파일 SDK를 같은 QAIRT로 맞춘다.
  `OfflineRecognizer.prependAdspLibraryPath(nativeLibraryDir)`가 없으면 HTP 오류 1008. 매니페스트 `<uses-native-library libcdsprpc.so>`가
  없으면 deviceCreate 14001 → sherpa QNN 코드가 **프로세스를 exit**한다(build-66에서 버블 warm 때문에 실행할 때마다 꺼짐).
  `NpuLoadGuard`: 모델 폴더의 `.npu-loading` 표식이 다음 로드 때 남아 있으면 그 빌드에서는 NPU 모델 로드를 거부(재다운로드나 새 빌드로 해제).
  NPU 전사 중 런타임 예외나 `NpuLoadGuard` 차단이 발생하면 설치된 CPU 모델로 자동 1회 폴백(`OnDeviceStt.transcribeWithNpuFallback`, 취소·OOM 제외)하며, `LocalSherpaStt.echoRetry`도 가용 CPU 모델에 `biasPrompt`를 전달해 재시도한다.
- 상주 모델 메모리 관리(`OnDeviceStt.trimMemory`, `BubbleService.onTrimMemory`, `VoiceLockManager.trimMemory`): 엔진 전환(CPU↔NPU) 시 비활성 엔진 메모리를 먼저 반납하고, 10분 유휴 시 자동 언로드(`IDLE_UNLOAD_MS`)하며 시스템 메모리 압박(`onTrimMemory`) 시 유휴 모델을 해제한다.
- Small ACFT (NPU)(`small-acft-npu`)는 2026-11-11 제거했다: 실제 속삭임에서 CPU판·Medium NPU보다 낮고(38.9% vs 35.1/35.5%), 단어장 프롬프트를 못 받고, 남는 장점인 속도(문장당 0.7초)는 "말하는 동안 변환" 때문에 체감이 작다. NPU는 Medium, 작은 모델은 CPU판으로 정리. `RETIRED_DIRS`가 폰의 번들을 지운다.
  그 변환 경로는 남겨 일반화했다: `scripts/npu_acft_export.py <sherpa export_onnx.py> <HF 저장소> <OpenAI 크기>`가 `whisper.load_model`을 파인튜닝 가중치로 바꿔 sherpa 방식 ONNX를 내고(HF 출력과 logit 일치 확인), `scripts/npu_compile.sh`가 QAIRT 이미지에서 `$SOC`(기본 SM8850) 칩용으로 컴파일한다. 파인튜닝한 가중치를 NPU에 올릴 때 이 경로를 쓴다.
- **Large v3 Turbo (NPU)**(`turbo-acft-npu`, 배지 TN, 2026-11-11): CPU판과 같은 Turbo ACFT 가중치를 `.github/workflows/npu-turbo.yml`이 위 경로로 SM8850 바이너리(인코더 1.35GB + 디코더 0.45GB, 받는 파일 1.59GB)로 만든다. Release `model-qnn-whisper-turbo-acft-sm8850`. sherpa는 Medium 위로 QNN 빌드를 내지 않아 두 가지를 직접 맞췄다: ① float32 인코더는 모델 라이브러리가 2GB를 넘어 x86-64 링크가 깨짐(relocation truncated) → 변환기에 `--float_bitwidth 16`(`CONVERT_ARGS`). ② large-v3 계열은 언어가 하나 늘어 transcribe·notimestamps 토큰이 한 칸 뒤(50360/50364)인데 sherpa QNN 런타임은 v2 번호 고정이고 `turbo` 접두어를 모르면 프로세스를 exit → 패치의 `HasV3Vocabulary`. 멜 128채널. 문장부호 힌트는 Medium과 같은 글에 시작 토큰만 50362(`TURBO_KO_HINT`, 2026-11-11 — 힌트 없이는 긴 문장에 부호가 거의 없었다. 같은 녹음 17개 재측정(build-125): 부호 14→26개, 빠진 문장·반복 없음, 시간 +13%; 1.2초짜리 소음 같은 녹음 하나는 "고고고"→빈 결과). NPU라 audio context 30초 고정이므로 ACFT 이점은 없다. 사용자 폰 확인(build-122, 2026-11-11): 한 번에 동작, Medium (NPU)보다 빠르고 인식률도 좋다는 체감. Run all(build-124, 최근 녹음 20개·102초, 로드 제외, 정답 전사 없음): 문장당 Turbo NPU 0.95초 / Small ACFT CPU 1.39초 / Medium NPU 2.18초. 눈으로 본 차이: Turbo NPU는 긴 문장에 문장부호가 거의 없고(힌트 없음) 용어 표기는 가장 낫다(인식률, Small NPU, ACFT); 언어가 한국어로 고정돼 있어도 실제 영어 발화("Hi, nice to meet you.")를 영어 그대로 냈다(Small ACFT·Medium은 한국어로 옮겨 씀); 18초 녹음의 끝 문장은 NPU 둘 다 틀리고 CPU만 맞음. `MODELS`의 맨 끝(폴백 `OnDeviceStt.pick`이 고르는 가장 강한 모델).
  SM8750(Snapdragon 8 Elite, Galaxy Z Fold7)용 번들도 만든다(2026-11-11, 사용자 요청): `gh workflow run npu-turbo.yml -f soc=SM8750` → Release `model-qnn-whisper-turbo-acft-sm8750`. 워크플로는 수동 실행만(칩 하나씩). 번들 폴더·Release 이름에 칩이 들어가고 앱은 `NpuSupport.bundleSoc`으로 자기 칩 것을 받는다. APK에 v79 Stub/Skel도 넣는다. CI에서 번들(1.58GB)과 `build-130`이 만들어졌다. SM8750 실기기에서 동작 확인(사용자, 2026-11-16) → 모델 설명의 "not yet tried on this chip"을 떼고 README·홈페이지에 지원 칩으로 적었다.
- 디바이스 추천: `DeviceFit.kt` — 언제나 small-acft(가장 작은 모델), 저장공간 부족만 미리 알린다.

## GPU — 두 번 시도, 둘 다 제거 (2026-11-08)
- Vulkan(build-30): 사용자 폰(스냅드래곤)에서 CPU보다 훨씬 느리고 발열 → 제거.
- OpenCL + Adreno 커널(build-35~39): 크래시 2건(토큰 임베딩 51866행 업로드, 지연 초기화 전 get_alignment)과 빈 결과(flash attention)를
  고쳐 동작까지 갔으나 CPU보다 느림 → 제거. 경위와 패치는 `.claude/CHANGELOG.md`와 커밋 e4c51c4~b71a8b8에 있다.
- 결론: 이 앱의 Whisper는 GPU를 쓰지 않는다. 속도는 모델 선택과 NPU로 해결한다.

## 인식 품질 관련 장치
- 비영어 디코딩: beam 5 + 자연 분할 (`LocalWhisperStt.kt`, `previousText` 전달로 조각 연속성 보강).
- 프롬프트 = 단어장(한국어면 `용어:` 접두, `textproc/AppContext.kt`로 현재 앱 맥락에 맞게 320자 우선순위 정렬) + 사용자 "Style example" 문장 (`buildPrompt`, `localizeGlossary`).
- 단어장 별칭·자동 학습: `textproc/VocabCorrector.kt`가 특수문자·기호(`Next.js`, `C++`, `CI/CD`, `whisper.cpp`)와 한영 혼합, 한글 자모 분해(NFD) 근사 매칭, 조사/하다 어미 보존(`particleHit`)을 처리한다(한글에는 Soundex 가산점 없음). `VocabRepository.learnFromEdit`은 Myers/LCS 단어 diff와 한국어 조사 접미사 분리로 수정 내용을 자동 학습하고, 버블 메뉴 "방금 말 고치기"(`FixDictationActivity.kt`) 및 홈 인라인 편집에서도 바로 학습 피드백을 준다.
- 환각 거르기(`textproc/HallucinationFilter.kt`, 모든 Whisper 결과): 거의 빈 클립에서 Whisper가 프롬프트(Style example·단어장)
  끝을 그대로 내거나 "이 시각 세계였습니다" 같은 방송 상투구를 낸다 → 문장 단위 에코 검사 포함해 프롬프트 조각(6자 이상)이면 버리고 상투구 문장은 지운다.
- 반복 붕괴(`textproc/RepetitionLoop.kt`, NPU만, 2026-11-22): sherpa QNN 디코더는 탐욕 디코드라 한 번 반복에 빠지면 토큰 한도까지 같은 말을 쓰고 뒤 문장을 잃는다(Turbo NPU "이제, 이제, …"). 창의 글이 반복으로 **끝나면**(단어·구 5번 이상 및 다단어 절단 루프 탐지 — 문장 중간의 반복은 실제 말일 수 있어 안 건드림) 그 창을 둘로 나눠 다시 디코드하고(`LocalSherpaStt.transcribe`), 남은 반복은 한 번만 남기고 자른다. CPU(whisper.cpp)는 자체 폴백이 있어 적용 안 함.
- 모델 비교·히스토리·미완료 녹음: `DictationHistory.kt`는 최대 500건 보관(`LazyColumn` 목록 + 검색·앱 필터·원탭 PC 재전송), `PendingAudio.kt`는 실패 사유·녹음 모드(`quietMode`/`voiceIsolation`) 메타데이터 기록 및 내장 WAV 재생·모델 지정 재시도를 지원하며, `CompareActivity.kt`는 원래 녹음 모드를 재현해 모든 모델로 재실행한다. JSONL/단어장은 원자적 쓰기(`tmp -> renameTo`)·손상 줄 복구·고아 WAV 정리로 보호한다.

## 녹음·입력 구조
- 플로팅 버튼 서비스(`BubbleService.kt`)가 앱 UI가 보일 때 **microphone 타입 FGS**로 승격(`enterForeground`, `micReady`).
  이후 `HeadlessDictation.kt`가 액티비티 없이 녹음→변환→삽입 → 대상 앱이 포커스/키보드를 잃지 않는다.
  상단 퀵 설정 타일(`BubbleTileService.kt`)로 버블을 원탭 켜고 끌 수 있고, 녹음·변환 중 아래 스와이프/X 드래그로 취소하거나 버블 메뉴에서 직전 입력을 되돌릴 수 있다(`LastDictation.kt` 기반 Undo).
  자동 중지 대기: 설정 "Auto-stop wait"(탭할 때마다 1.6/2.2/3/5초, `AUTO_STOP_CHOICES`, `AudioRecorder.start(hangoverSeconds)`).
  재부팅 직후 등 `micReady=false`면 `RewriteActivity`(투명 시트, `StreamingWhisper`·`TranscribeProgress` 통합)로 폴백. API 29+에서는 `AudioRecordingCallback.isClientSilenced`로 타 앱 마이크 점유("Mic busy")와 FGS 차단을 구분하며, 녹음 중 오디오 포커스(덕킹/일시정지)와 블루투스·외부 마이크 우선 라우팅 옵션도 지원한다. 0.7초간 마이크가 디지털 0이면 막힌 것으로 보고 폴백.
- 받아쓰기 위젯(`DictateWidget.kt`, 1×1, `home_screen|keyguard`): 탭하면 `BubbleService`에 `ACTION_DICTATE`를 보내 버블 탭(`onTap`)과 같게 시작/중지.
  용도는 폰을 잠근 채 PC로 말 보내기라, 위젯으로 시작한 받아쓰기는 PC 전송 설정과 상관없이 `pc`(실패하면 폰 입력)로 보내고, 조용히 말하기 방식으로 녹음하되 모델은 버블이 지금 쓰는 모델(조용히 말하기가 꺼져 있으면 sttModel, 켜져 있으면 quietModel — 이미 로드된 모델이라 시작이 안 늦는다. 2026-11-11: 그전엔 항상 quietModel이라 다르면 로드를 기다렸고, 위젯 전용 모델 설정은 한 빌드 만에 뺐다)을 쓰고, 무음 2.2초면 끝낸다(`WIDGET_AUTO_STOP_S`; 전체 화면이 남은 대기를 원 둘레로 보여 줌 — `AudioRecorder.silenceProgress`)(`Settings.forWidgetTake`, 설정은 안 바꿈). 시트 폴백 경로에는 적용 안 됨.
  위젯 받아쓰기는 `LockDictationActivity`(잠금화면 위 전체 화면, showWhenLocked + 화면 켜 둠)가 상태를 보여 준다: 듣는 중/변환/결과(`DictationStatus` — `BubbleService`의 show*가 유일한 작성자),
  아무 데나 누르면 끝, 뒤로는 버림, 결과 뒤 스스로 닫힘. 받아쓴 글은 화면에 안 띄운다(잠긴 폰). 녹음은 서비스가 먼저 시작하고 화면은 보기만 하므로 화면이 안 떠도 녹음은 된다.
  마이크를 못 잡은 경우만 화면이 뜬 뒤 한 번 재시도(`widgetTakeFromScreen`).
  위젯 클릭은 백그라운드 FGS 시작이 허용돼 버블이 꺼져 있어도 서비스를 띄운다. 잠금화면(One UI)에 올려 쓰고 있다.
  앱을 업데이트하면 잠금화면 위젯이 "위젯 정보를 불러오는 중"에 멈춰 매번 다시 등록해야 했다 → `DictateWidget.refreshAll`이 패키지 교체·부팅(`BootReceiver`)·버블 서비스 시작·앱 열기 때 RemoteViews를 다시 보낸다(2026-11-11, build-124·125 업데이트에서 사용자 확인: 멈추지 않음). 멈춘 정확한 원인은 로그로 확인하지 못했다.
- 잠금화면 핸들(`LockHandle.kt`, 2026-11-20 사용자 아이디어): 버블이 항상 보이는 상태(`gateFor` false)이고 PC 연동(`PcLink.configured`)이 있으면, 화면이 켜진(`PowerManager.isInteractive`) 잠금 중에 버블의 숨은 탭과 같은 모양·자리(쪽·높이)의 탭을 띄우고 한 번 탭하면 위젯과 똑같이 받아쓴다(`BubbleService.dictateFromWidget`). 화면 꺼짐·AOD(`isInteractive == false`, 어차피 터치 불가 + 번인 위험)에서는 숨기고, 끌기·시스템이 가져간 제스처는 무시, 받아쓰는 동안(LISTENING/WORKING)은 숨김, 잠금 해제(USER_PRESENT)면 없앤다.
  버블 창(`TYPE_APPLICATION_OVERLAY`)은 잠금화면 아래에 그려져서 접근성 서비스가 `TYPE_ACCESSIBILITY_OVERLAY` 창으로 따로 띄운다 — 이 창 종류는 그 서비스의 WindowManager로만 붙일 수 있어 서비스가 소유한다. 잠금 상태 콜백이 앱에 없어 SCREEN_ON/OFF·USER_PRESENT마다 `isKeyguardLocked`·`isInteractive`를 다시 보고, USER_PRESENT 뒤에는 다음 SCREEN_OFF까지 띄우지 않으며, 떠 있는 동안 창 변경 접근성 이벤트마다 다시 본다 — build-160에서 잠금을 풀어도 남았다(USER_PRESENT 때 아직 잠김으로 읽혔거나 안 왔을 것, 로그로는 미확인). 로그 `lock handle shown/removed/tapped/moved`(태그 `OpenWisprA11y`).
  번인 방지(2026-11-29): 화면이 켜진 잠금화면에 표시 중인 동안만 `Intent.ACTION_TIME_TICK`(1분 주기 시스템 브로드캐스트, 추가 웨이크업 없음)을 받아 `System.currentTimeMillis() / 60_000L` 기준 삼각파(`LockHandle.shiftSlot`)로 매 분 4dp씩 버블 자리 ±64dp(64분 왕복, 탭 높이 64dp의 2배) 범위를 부드럽게 오간다. 화면 꺼짐·AOD·잠금 해제 중에는 뷰와 리시버를 모두 내려 오버헤드와 번인 위험을 없앤다.
- 모델 전환: 버블을 **길게 누르거나**(450ms 움직임 없이, `LONG_PRESS_MS`; 손이 닿은 채로 메뉴가 뜨고 떼면 아무것도 안 함. 녹음 중에는 메뉴 없이 뗄 때 탭=중지, 변환 중·결과 표시 중에는 아무것도 안 함) 버블을 **위로 휙 밀면**(250ms 안에 36dp 이상, 수직 위주; `isFlickUp`) `ModelPicker.kt` 오버레이 메뉴가 뜬다
  (FLAG_NOT_FOCUSABLE이라 대상 앱 포커스 유지, 바깥 터치·6초 무동작이면 닫힘). 상단은 2×2 퀵 토글 타일(조용히 말하기·내 목소리만·PC 전송·자동 엔터, ON 시 기능 고유 색 틴트·테두리 강조) + 조건부 1줄 PC 서브 바, 중단은 2열 컴팩트 모델 칩(헤더 우측 `관리 ›` 통합), 하단은 직전 작업 2분할 바(`방금 말 고치기` | `되돌리기`). 고르면 `sttModel` 저장 + 백그라운드 warm.
  길게 누르기는 원래 누르는 동안 녹음(hold-to-talk)이었는데, 조금 오래 누르면 의도치 않게 녹음이 시작돼 2026-11-17 없앴다(사용자 요청). 받아쓰기는 탭으로 시작·중지만 한다.
  모델 탭(배지)을 누르면 메뉴가 열리던 것(2026-11-13, 위로 밀기를 다른 개발자들이 어려워해서 추가)도 같은 날 뺐다 — 실수로 눌렸다. 배지는 표시만 하고, 그 자리를 누르면 버블 탭이다. 메뉴는 길게 누르기(주)와 위로 밀기로만.
  버블 아래쪽 작은 탭에 현재 모델 약자(`WhisperModel.badge`: SA CN T MN TN)를 표시. 느린 끌기는 그대로 위치 이동.
- **조용히 말하기**(설정 "Quiet mode", 버블 메뉴 맨 위 행): 받아쓰기 때 `Settings.forDictation()`이 모델을 `quietModel`
  (기본 Small ACFT)로 바꾸고, `AudioRecorder.start(quiet = true)`가 Silero 대신 `QuietSpeechDetector`(500~2500Hz 대역에서 소음 바닥 대비 2.5배·절대 3e-4 이상이 0.1초 이어지면
  말로 봄, 마이크 시작 0.3초는 무시 — 전체 음량으로는 실제 폰에서 한 번도 발동 안 했다: 첫 조각이 0이라 바닥이 -90dB로 잡히고, 500Hz 아래 방 소음이 속삭임보다 15~20dB 큼. 2026-11-11, 속삭임 녹음 20개로 확인)로 자동 중지하며 녹음을 자르지 않는다(속삭임을 Silero가 못 잡아서). 켜져 있으면 배지가 장밋빛(#B4608E, 어두운 테마 #E8A3C6 — 보라 마크와 어울리되 구분됨; 처음엔 청록이었는데 보라와 안 어울려 2026-11-11 변경), 메뉴에서 고른 모델은 quietModel에 저장.
- 버블 축소: 8초 무활동이면 작아지고(`scheduleShrink`, `IDLE_SHRINK_MS`; 2026-11-13 3.5초에서 늘림 — 말할 내용을 생각하는 동안 작아졌다), 다른 앱에서 타이핑(text changed/selection/focus 접근성 이벤트,
  `noteTyping`)하거나 입력창에 다시 들어오면 커진다. WINDOW_CONTENT_CHANGED는 활동으로 치지 않는다(스트리밍 응답이 계속 발생시킴).
  버블이 항상 보이는 상태(`gateActive()` false — "Only on text fields" 끔, PC only, 접근성 꺼짐)에서는 작아지는 대신 같은 8초 뒤 가장자리로 미끄러져 들어가 탭(`BubbleView.State.TUCKED`; 보이는 탭 14×64dp `TUCKED_TAB_DP`, 터치 창 24dp `TUCKED_W_DP` — 12dp 창은 엄지로 자주 빗나갔다, 2026-11-18; 버블과 같은 재료 — 바탕색 채움·부드러운 그림자·옅은 실선 테두리·같은 불투명도(어두운 테마 80%/밝은 테마 72%), 손잡이 선만 모드와 상관없이 속삭 보라(2026-12-01 사용자: 보라로 꽉 채운 탭은 버블보다 튀었고, 보라 외곽선만 두른 판은 버블보다 싸 보였다); 번인 방지로 안쪽 경계·손잡이가 1분마다 0~2dp 좌우로 움직임(`BubbleView.tabGrowDp`, 그리기 폭만 바뀌고 창은 그대로 — 앱 위 탭·잠금화면 핸들 공통) — 처음엔 모델 배지 색이라 조용히 말하기 때 장밋빛이 다른 브랜드 색처럼 보였다(2026-11-19))만 남긴다(`tuck`/`untuck`, 2026-11-18 사용자 요청: 큰 버블이 앱 오른쪽 끝의 버튼을 가렸다). 축소는 2026-11-17에 뺐었다 — 키보드가 없으니 다시 커질 계기가 없고 작고 흐려서 찾기·누르기 어려웠다. 터치 창은 앱의 가장자리 여백(16dp)을 조금 넘는다. 숨은 탭을 가장자리를 따라 위아래로 끌면 꺼내지 않고 높이만 옮긴다(세로 우세 움직임만 — 안쪽으로 미는 건 One Hand Operation+ 몫, 2026-11-18 사용자 요청). 끌지 않고 떼면(탭·길게 모두) 버블이 미끄러져 나오기만 하고, 받아쓰기·메뉴·이동은 나온 버블에서 한다(숨은 상태에서 받아쓰기는 두 번 누름). 탭이 삼성 One Hand Operation+ 가장자리 영역 안이라 끌기는 그쪽이 가져가고 길게 누르기도 어려웠다 — 그 영역은 아무리 줄여도 탭보다 넓다(2026-11-18, 사용자; build-148은 탭=바로 받아쓰기·길게=메뉴, build-149는 길게=꺼내기만이었다). 시스템이 제스처를 가져가면(ACTION_CANCEL) 탭·위로 밀기·버리기로 치지 않는다. 키보드가 올라오면 숨은 탭이 저절로 버블로 나온다(`KeyboardEdge`, 2026-11-23 사용자 요청; 올라오는 순간 한 번만 — 키보드가 떠 있어도 8초 뒤 다시 숨고, 타이핑으로는 안 나온다: 계속 나와 있으면 오른쪽 끝 보내기 버튼을 가린다. 로그 `keyboard opened: tucked bubble out`, 태그 `BubbleService`). 받아쓰기가 시작되면 상태가 바뀌어 저절로 나오고, 받아쓰기 종료의 `showIdle`은 숨은 탭을 꺼내지 않는다. 메뉴가 열려 있으면 숨지 않는다.
- **자동 엔터**(설정 "Auto Enter", 버블 메뉴 행, `autoEnterSeconds` 끔/1/2/3/5초, 기본 끔, 2026-11-16 사용자 아이디어): 폰 입력창에 넣은 뒤 버블이 초록 원 + ⏎ + 줄어드는 링(`BubbleView.State.ENTER_PENDING`)으로 세고, 끝나면 `OpenWisprAccessibilityService.pressEnter`가 같은 앱의 포커스된 입력창에 Enter를 누른다(`AutoEnter.kt`). 앱별 제외 목록(`Settings.autoEnterExcludePackages`)에 등록된 패키지는 자동 엔터를 건너뛴다.
  순서: `ACTION_IME_ENTER`(API 30+) → 0.45초 뒤 입력창을 다시 읽어 글이 남아 있으면 창 안에서 가장 가까운 보내기 버튼(라벨·리소스 ID, 음성·첨부 제외) 클릭(IME 동작이 줄바꿈을 넣었으면 되돌린 뒤) → 없으면 접근성 입력 연결(API 33+)로 editor action 또는 Enter 키(터미널). 못 보냈으면(줄바꿈만 들어가고 보내기 버튼을 못 찾은 경우 포함 — 줄바꿈은 그대로 둠) 버블 알약 "Not sent"(2026-11-24, 그전엔 조용히 idle로 돌아가 보낸 것과 구분이 안 됐다). 취소: 카운트다운 중 버블 터치(그 제스처는 삼킴), 그 앱에서 타이핑(삽입 직후 0.7초는 우리 이벤트라 무시), 다른 앱으로 전환, 새 받아쓰기. 위젯 받아쓰기·"PC only"의 폰 폴백에는 걸지 않는다(`Settings.autoEnterMs`). 보내기 버튼은 입력창 조상부터 가까운 순으로 찾고, 이름(설명·버튼 텍스트·hint·tooltip)에 send/전송이 있는 게 없으면 입력창 줄 끝의 **이름 없는** 버튼을 누른다(`AutoEnter.trailingButton`) — Chrome은 토글 버튼(`aria-pressed`)의 aria-label을 노출하지 않아 Collie(PWA)의 "전송"이 이름 없이 왔다(2026-11-17, 사용자 debug log). 못 찾으면 주변 노드 전체를 로그에 남긴다(`buttonsNear`, 설정 → Troubleshooting → Copy debug log). 웹 페이지(조상에 `android.webkit.WebView`) 안의 보내기 버튼은 접근성 클릭 대신 버튼 가운데에 실제 탭(`dispatchGesture`, 서비스 설정 `canPerformGestures`)을 보낸다 — Collie에서 접근성 클릭은 clicked=true인데 전송이 안 되고 키보드만 닫혔다(손가락 탭은 전송됨). 버블 창이 그 점을 덮으면 클릭으로(키보드 창이 덮어도 클릭 — 탭이 글자를 친다). 보이는 보내기 버튼이 없으면 입력창 조상 3단계 안에서 화면 밖(`isVisibleToUser` false) 보내기 버튼을 찾아 `ACTION_SHOW_ON_SCREEN`으로 스크롤하고 0.4초 뒤 누른다(`hiddenSendButton`, 2026-11-20 — agent world에서 이미지를 첨부한 채 긴 글을 넣으면 커진 입력창이 키보드 윗선까지 닿아 아래 줄의 "보내기"가 키보드 뒤로 갔다, 로그 `send button … is off screen`). 보내기 버튼이 없고 입력창 옆에 취소(취소/Cancel/닫기/Close)가 하나 있으면 그 줄의 유일한 다른 버튼을 누른다(`AutoEnter.confirmButton`, 2026-11-25 — agent world 새 세션 대화상자의 "취소 | 짓기", 로그 `taking "짓기" beside Cancel`; 삭제·나가기·결제 같은 이름은 안 누름). 이름 없는 끝 버튼 추측은 그 뒤. 웹 페이지에서 줄바꿈을 되돌렸으면 0.25초 뒤 버튼 자리를 다시 읽고 탭한다(입력창이 줄면 아래 버튼이 움직인다). 사용자 확인(build-144): Collie에서 전송됨. PC 쪽 자동 엔터는 아래 PC로 보내기 절 참고(데몬 `allow_enter = false` opt-in). 사용자 폰 확인(build-136, 2026-11-16): "잘 된다". 앱별 결과는 로그 `auto Enter`로 본다.
- **키보드 없이 화면 입력창에 넣기**(2026-11-17, 사용자 아이디어): 새 설정 없이 "Only on text fields"(`bubbleOnlyOnFields`)를 끄면(버블 항상 표시) 켜진다 — `Settings.fieldOnScreen()`, PC only(`pcSend` 값 자체, 위젯 받아쓰기 포함)에서는 끔.
  포커스 입력창·입력 연결·`lastEditable`이 모두 없을 때 마지막 단계로 앞 창(`isHostPackage`만, 잠금 중·비밀번호 칸 제외)의 보이는 editable을 훑어(`fieldOnScreen`) 고른다(`AutoEnter.pickField`): 하나면 거기에 넣고 자동 엔터도 건다. 여럿이면 옆에 보내기 버튼이 있는 유일한 칸에 **넣기만**(엔터 안 함 — 고르지 않은 칸에 보내는 건 못 되돌림), 그래도 모호하면 클립보드.
  키보드가 안 뜨게 FOCUS·CLICK 없이 SET_TEXT(끝에 붙임, 붙여넣기 안 씀). 이 모드에서는 기억한 입력창(`lastEditable`)도 다시 포커스·클릭하지 않고 같은 방식으로 넣는다(엔터 허용). 자동 엔터는 `EnterTarget.field`(그 노드)에서 기존 순서(IME 동작 → 보내기 버튼)로 하고 — 그사이 다른 칸이 포커스를 가져도 넣은 칸에서 누른다(2026-11-19: 포커스된 칸을 먼저 보던 때 agent world(Chrome PWA)에서 다른 EditText가 포커스를 쥐고 있어 "not in the focused field"로 건너뛰었다) —, 못 보내면 그 칸에 FOCUS+CLICK으로 키보드를 올린다. 로그 `fields on screen`, `inserted into the field on screen`. 사용자 폰 확인(2026-11-17): 키보드 없이 입력·자동 전송 모두 됨.
- 듣는 중·변환 중에는 버블 창에 FLAG_KEEP_SCREEN_ON을 건다(`keepScreenOn`; 길게 말하면 화면 꺼짐 시간이 지나 화면이 잠겼다).
- 변환 진행률(`TranscribeProgress.kt`, 2026-11-13): 멈춘 뒤 남은 오디오 × 모델의 실측 속도(조각마다 `record`, 기본값은 Run all 값)로 추정하고 조각이 끝날 때마다 실제 비율로 당긴다. 혼자서는 94%를 넘지 않고 글이 나와야 닫힌다. 버블은 PROCESSING 테두리, 잠금화면은 150dp 링으로 그린다(`DictationStatus.progress`, 헤드리스 경로만).
- **말하는 동안 변환**(`StreamingWhisper.kt`, 설정 "Transcribe while you talk", 기본 켬, CPU·NPU 공통, 헤드리스 경로만):
  녹음 중 0.5초 쉼에서(조각 5초 이상일 때; 쉼 = 말소리 크기보다 26dB 작은 구간. 조각이 11초가 되도록 그런 쉼이 없으면 Silero가 말 아님으로 본 0.3초에서 자른다 — `pickCut`, 일반·내 목소리만 공통, 2026-11-24: 달리는 차 안에서는 소음 때문에 음량으로 한 번도 안 잘려 100초가 한 조각·대기 18.8초였다. 조각은 Silero가 말을 0.1초 이상 들어야 디코드하고 마지막 조각은 Silero가 말 끝으로 본 곳에서도 자르는데, 둘 다 Silero가 소리 난 구간의 30% 이상을 말로 들은 녹음에서만(`vadTrusted` — 아주 작은 목소리는 Silero가 못 들어 23초 녹음이 통째로 버려졌다, build-175). 로그 `levels … cuts: N by loudness, M by vad`) 잘라 바로 디코드하고, 앞 텍스트 끝 200자를 프롬프트 끝에 붙인다(`buildPrompt`의 previous, NPU는 프롬프트 미지원이라 없음).
- **내 목소리 학습·인식(Voice lock)**(`VoiceLockManager.kt`, `SpeakerGate.kt`, `CampPlusEmbedder.kt`, `KaldiFbank.kt`, `VoxLockEngine.kt`, `VoxLockQnn.kt`, `voxlock_qnn_jni.c`, `.github/workflows/npu-voxlock.yml`):
  설정(`SettingsActivity.kt`)에서 기기에 맞는 모델 3종(`campplus.onnx`, `voxlock_enroll.onnx`, 그리고 Snapdragon QNN 지원 기기는 `voxlock_chunk_qnn_<soc>.bin` / 미지원 기기는 `voxlock_chunk_int8.onnx`)을 받고 내 목소리를 등록하면 내장 마이크 슬롯(`speaker_emb.bin`/`voxlock_voice.bin`)과 블루투스·외부 마이크 전용 슬롯(`speaker_emb_ext.bin`/`voxlock_voice_ext.bin`)에 분리 저장된다. 녹음 시 `AudioRecorder`가 라우팅된 입력 장치(`BLUETOOTH_SCO`/`BLE_HEADSET`/`USB`/`WIRED_HEADSET`)를 판별해 프로필 슬롯을 자동 전환(외부 미등록 시 내장 폴백)하며, 외부 슬롯 등록·보강 시에는 실제 외부 마이크 라우팅이 확인되지 않으면 녹음을 취소해 내장 마이크 오등록을 막는다.
  등록은 짧은·중간·긴 문구 3개를 하나씩 읽는다(`VoiceEnrollment.PHRASES`, 2026-11-19 — 예전엔 긴 문장 하나를 6.5초에 강제로 끊어 다 읽을 수 없었고, 등록이 괜찮은지 알 방법이 없었다). 녹음마다 무음 1.5초면 저절로 끝(상한 20초), 말소리 0.8초 미만이면 그 문구만 다시. CAM++ 임베딩은 문구별 임베딩의 평균이고, 한 녹음이 나머지 평균과 0.35(게이트 기준) 미만으로 닮으면 그 문구만 다시 받는다(`VoiceEnrollment.leastConsistent`, 로그 `enrollment consistency`). 게이트는 아무 말이나 판정하므로 호출어처럼 같은 문구를 반복하지 않는다. VoxLock 등록 텐서는 입력이 3초 고정이라 평균을 내지 않고, 평균 임베딩에 가장 가까운 3초 말소리 구간으로 만든다. 다시 등록하는 동안에는 기존 프로필이 그대로 쓰인다.
  1) **상시 초경량 화자 게이팅**(`speakerGate`, 기본 켬): 3D-Speaker CAM++(192차원, `KaldiFbank`)로 `0.8s`/`0.25s` 홉 채점해 TV·타인 발화가 Auto-stop을 초기화하지 못하게 막고, 독립 타인 세그먼트와 혼합 세그먼트의 앞뒤 비타겟 꼬리만 `0` 마스킹한다(진행 중 세그먼트 내부는 동시 발화 `overlap0` 보호를 위해 마스킹하지 않음).
     게이트의 Auto-stop은 내 목소리 창이 대기 시간만큼 없고 **말소리도 0.7초 쉬었을 때만** 끝낸다(`STOP_PAUSE_SAMPLES`, 2026-11-25): 본인 목소리가 기준 아래로 채점되는 일이 흔해(build-178 폰 로그: 창 26개 중 4개, 29개 중 5개만 통과, 최고 0.38~0.53) 숨 한 번에 문장 중간에서 끊겼다. 원인은 등록 프로필이었던 것으로 보인다: 다시 등록하자 33개 중 32개 통과(0.34~0.71, 받아쓰기 1회). 인식 안 된 구간은 여전히 0으로 지워진다(로그 `kept …s of …s of speech`). 설정 화면의 실시간 목소리 테스트 미터(CAM++ 유사도 0.00~1.00·클리핑 표시)와 현재 환경 3초 샘플 보강으로 프로필을 점검·적응할 수 있다.
     녹음 전체에서 등록 목소리 창이 하나도 없으면(유사도 0.35 미만, 단독 0.25 미만) 전사하지 않는다 — 대신 버블 "Not you"(`showNotYourVoice`, 시트는 Retry 오류), 말소리 구간을 Unfinished에 저장(게이트 없이 재시도), 로그 `SpeakerGate`에 최고 유사도(`AudioRecorder.gateRejection`). 예전엔 처리 표시 없이 조용히 버려져 "가끔 인식 실패"로 보였다(2026-11-17, 사용자 보고). 원본으로 그냥 전사하는 안은 TV 소리를 막는 게이트 목적과 어긋나 사용자가 고르지 않았다.
  2) **수동 음성 분리(VoxLock v2)**(`voiceIsolation`, 기본 끔): 시끄러운 환경에서 버블 메뉴(`ModelPicker.kt`, `BubbleView.kt` 세이지 그린 배지)나 설정에서 켜면 `AudioRecorder.kt` 녹음 청크가 실시간 `VoxLockEngine.Stream`을 거쳐 타겟 음성만 분리한다. SM8850/SM8750 기기에서는 QAIRT 2.40 HTP 네이티브 백엔드(`VoxLockQnn.kt`, `libvoxlock_qnn`, `K=25` 고정 청크 FP16 컨텍스트 바이너리, `NpuLoadGuard` 보호)를 우선 사용하고, 미지원·실패 시 INT8 ONNX CPU 모델로 폴백한다.
     화자 게이트(`speakerGate`)가 켜져 있으면 분리 출력 자체가 아니라 **원음 기준 단일 CAM++ 화자 게이트(`gate(mic-gate)`)**를 함께 돌려, 분리 출력의 음색 변형으로 본인 점수가 떨어지는 부작용(2026-11-28 차 안 로그: 원음 `0.54` → 분리 `0.15`로 조기 종료) 없이 ① VoxLock을 통과해 새어 나온 타인 단독 구간만 2차 마스킹하고(`trimTails = false` — 확인된 본인 세그먼트의 앞뒤는 VoxLock 분리 결과를 유지해 원음 CAM++ 저점수로 90%가 잘리던 2026-12-03 사고 방지; `AudioRecorder.gated`가 `maskedFull`을 `pcm`에 반영해 `StreamingWhisper.finish`의 남은 조각도 마스킹된 오디오를 읽음) ② 분리 출력이 무음(`unheard` 또는 시작 직후 미감지)일 때만 자동 중지를 대체한다(`onVadFrame(..., allowAutoStop)`). 또한 녹음 중 `unheard >= 0.5초`이면서 원음 `micGate`가 내 목소리를 확인(`hasTargetVoice`)하면 종료까지 기다리지 않고 **즉시 원음+화자 게이트 스트리밍으로 전환**(`streamGeneration` 증가 → `StreamingWhisper` 원음 0번 샘플부터 재스캔)해 5초+ 사후 재변환 대기를 없앤다. 화자 게이트가 켜져 있어 자동 전환이 가능한 동안에는 불안한 "No voice" 경고를 띄우지 않는다(게이트 꺼짐 시에만 표시). 로그 `isolation switched to microphone + speaker gate`, `gate(mic-gate)`, `SpeakerGate` 세그먼트별 유사도.
     분리 모델은 속삭임을 8~10초쯤부터 지운다(2026-11-24 사용자 확인: 꺼진 녹음 셋 모두 속삭임 — 마이크는 그대로인데 분리 후만 -29→-68dB; 평소 목소리는 17초·24초·1분 넘게 끝까지 통과). 버그가 아니라 등록된 목소리(평소 목소리)와 다르다고 본 것 — 31.6초 중 첫 8초만 글이 된 녹음이 있었다(2026-11-24). 달리는 차에서도 같다(2026-11-25 사용자 확인): 도로 소음이 크면 평소 목소리를 처음부터 지우고(36.6초 → 7자, 마이크 -35~-41dB / 분리 후 -52~-60dB), 폰을 입에 딱 대면 통과한다 — 소음 대비 목소리 크기의 한계라 설정값으로 못 고친다. 그래서 분리된 소리에 말이 2.5초째 없고 그동안 마이크에 소리가 1.2초 이상 있었으면 듣는 중 알약에 "No voice"를 띄운다(한 번 뜨면 1초 유지; `IsolationWatch`, `BubbleView.listeningNote`; 남의 소리만 들릴 때도 뜬다 — 누구 소리인지는 못 가림). 분리된 소리의 말은 0.25초 이상 이어져야 "들림"으로 친다(`HEARD_RUN_S` — 새어 나온 32ms 조각 하나로 다시 세던 탓에 94·97%가 지워진 녹음에서 경고가 안 떴다).
     분리가 목소리를 잃은 녹음은 **화자 게이트를 거친 마이크 원음으로 변환한다**(2026-11-25 사용자 결정, 전날의 "알리기만"을 바꿈 — 차 소음에서 글을 통째로 잃었다): 분리 중에도 원음을 따로 담고 Silero를 하나 더 돌리며, 화자 게이트가 켜져 있으면 원음 쪽에 게이트를 따로 돌린다(자동 중지에는 안 씀). 게이트가 꺼져 있으면 전환하지 않는다 — 날 원음은 TV·동승자 말을 넣고, 쉼 한 번이 안 들렸어도 녹음 전체가 바뀌기 때문. 판정은 `IsolationWatch.lostVoice`(unheard 0.5초 이상, 또는 분리 출력 연속 말소리가 `CLEAR_SPEECH_RUN_S`(0.5초) 미만인 채 마이크 소리 1초 이상 중 분리 후 말이 30% 미만 — 2026-12-11 폰 로그에서 배경 3.6초 중 내 말 0.83초(22%)를 잘 분리하고도 30% 규칙으로 원음 폴백되던 오판 완화; 부작용이 매우 작아 반영). 반면 `build-217`의 `mid-speech drop` 연속 세그먼트 유지를 다시 조이는 안은 차 안 원거리 본인 저점수와 유튜브·TV 혼입이 CAM++ `0.20~0.32` 대역에서 겹쳐 차 안 긴 발화 끝부분 끊김이 재발할 위험이 있으므로 2026-12-11 보류하고 며칠 더 써 본 뒤 판단하기로 결정(폰 자체 유튜브 소리는 오디오 포커스 소리 줄이기로 해결). "마이크 소리"는 방 소음 대비 음량(`QuietSpeechDetector`) 또는 원음 Silero — 도로 소음 속 목소리는 음량 기준을 못 넘을 수 있어서. 그러면 `AudioRecorder.stop`이 게이트를 거친 원음을 돌려주고(`isolationFellBack`) 말하는 동안 변환한 조각은 버리고 통째로 다시 변환한다. 게이트가 원음도 다 거부하면 "Not you". 로그 `isolation: voice unheard …, mic sound …, isolated speech … (longest run …); mic/isolated dB per 5s: …`, `isolation lost the voice: transcribing the microphone …`. 속삭일 때는 여전히 조용히 말하기를 쓴다.
  3) **우회·보조**: Quiet mode가 켜지면(`Settings.forDictation()`) 게이팅과 VoxLock이 모두 자동 우회된다. Android Q(API 29)+에서는 `AudioRecord`에 `MIC_DIRECTION_TOWARDS_USER` 지향성 힌트도 best-effort 적용한다.
  조용히 말하기에서는 쉼을 `QuietSpeechDetector`의 프레임 판정으로 찾고(0.7초 `QUIET_PAUSE_S`, 조각이 8초를 넘기면 0.5초·11초를 넘기면 0.3초 — build-166에서 읽는 속삭임 28초에 0.7초 쉼이 한 번도 없었다; 꼬리는 안 자름; 로그 `quiet pauses`에 쉼 길이 분포, 2026-11-22): 전체 음량 기준으로는 방 저음 소음이 속삭임보다 커서 한 번도 안 잘리고 끝난 뒤 통째로 디코드했다(폰 로그: 39.8초 1조각·대기 6.8초 vs 일반 10조각·1.1초). 이미 앞 조각이 있는 조용히 말하기의 마지막 꼬리 조각에서 실제 소리 길이가 짧고(`<= 1.0초`) 단독 `"감사합니다."`/`"고맙습니다."` 환각만 낸 경우 버린다(`StreamingWhisper.dropsQuietTailHallucination`, 2026-11-28 — 자동 중지 대기 2.2초가 붙은 1.74초·2.77초 잡음 꼬리(실제 소리 0.1~0.3초)에서 Turbo NPU가 6자 `"감사합니다."`를 덧붙임).
  멈추면 꼬리만 디코드(자동 중지 무음은 잘라 마지막 소리 뒤 0.4초까지, `tailEnd`). 소리 0.3초 미만 조각은 건너뜀. 조각 하나라도 실패하면 전체를 통째로 다시 디코드.
  근거: `chunk-bench.yml` — 15초 코드스위칭 CER 22.6→23.8%(동급), 30초+ 및 쉼 많은 실음성은 통째 디코드가 문장을 통째로 빠뜨림
  (45→14%), 멈춘 뒤 대기 ~20초→~3초. Retry/Compare는 여전히 통째로. 녹음 원본은 `AudioRecorder.rawCopy`.
- 입력창이 실제보다 짧은 글을 알려 주는 경우(Chrome: 로그를 붙여 넣은 입력창이 9,388자라고 하는데 커서는 37,197, 2026-11-25 폰 로그): 커서가 알려 준 글 길이를 넘으면 그 글을 SET_TEXT로 되쓰지 않는다(`reportsLessThanItHolds` — 끝에 붙이기·줄바꿈 되돌리기 모두; 되쓰면 사용자의 글이 잘린다). 이때는 붙여넣기 경로라 클립보드가 덮인다. 자동 엔터는 받아쓴 글을 그 글에서 못 찾아 건너뛰고 "Not sent"였다(build-179 로그 `pasted text at -1`) → 이런 입력창은 글 대신 커서 위치로 판정한다(`AutoEnter.judgeByCursor`: 더는 짧게 알려 주지 않으면 전송됨, 커서가 늘었으면 줄바꿈 — 되돌리지 않고 그대로 보냄).
- 삽입: `OpenWisprAccessibilityService.kt` — 포커스된 입력창, 없으면 마지막으로 기억한 입력창(`lastEditable`)에 SET_TEXT 후 재포커스.
  커서 자리에 끼워 넣을 때 앞 글이 공백·줄바꿈·여는 괄호로 끝나지 않으면 한 칸 띄운다(`textproc/InsertSplice.kt`, 2026-11-11 — 이어서 받아쓰면 "있어.조용한데"처럼 붙었다).
  `findFocus`가 editable이 아닌 노드를 주면 트리를 훑어 `isFocused && isEditable` 노드를 찾는다(`focusedEditableIn`): ChatGPT(Compose)는
  다른 앱에서 돌아오면 `findFocus`가 입력창 대신 일반 `View`를 줘서 키보드가 떠 있어도 매번 클립보드로 빠졌다(build-108, 2026-11-11). 노드 캐시 비우기(build-107)는 효과가 없었다.
  포커스된 editable 노드가 아예 없는데 키보드 입력은 받고 있는 편집기(삼성 노트: 포커스가 본문을 감싼 ScrollView에 있고 EditText 노드는 focused=false — uiautomator로 확인, 2026-11-11)는 Android 13+의 접근성 입력 연결(`commitToInputConnection`, 서비스 설정의 `flagInputMethodEditor`)로 키보드처럼 commitText한다. 기존 SET_TEXT 경로가 먼저이고, 이 경로는 포커스된 editable을 못 찾았을 때만. 사용자 확인(build-129): 삼성 노트에 들어감, 로그 `inserted through the input connection`.

- 접근성 "켜짐인데 연결 안 됨"(`SetupUtils.accessibilityStuck`, 2026-11-23): 프로세스가 새로 뜬 뒤 시스템이 서비스를 다시 묶지 않으면 설정은 켜짐인데 `instance`가 없어, 링 없이 시트 경로로 돌고 글은 클립보드로만 간다(사용자 폰, 껐다 켜서 복구; 프로세스가 죽은 이유는 로그에 없음). 묶는 건 시스템 몫이라 알리기만 한다: 홈 맨 위 배너(`AccessibilityStuckBanner`, 누르면 접근성 설정; 홈에 돌아오고 1.5초 뒤 판정 — 막 뜬 프로세스는 아직 묶이는 중)와, 그 상태에서 클립보드로 빠졌을 때 버블 알약 "No access"(`showAccessibilityStuck`). 접근성을 아예 안 켠 사용자의 클립보드 폴백에는 여전히 아무것도 안 띄운다.

## 다른 앱에서 받아쓰기 (2026-12-07)
- 안드로이드 표준 음성 인식(`SpeechRecognizer`)으로 부르는 다른 앱에 속삭의 온디바이스 Whisper 받아쓰기를 내준다(`SoksakRecognitionService.kt`).
  버블과 같은 녹음기·모델·단어장을 쓰고(`forDictation`), 받아쓴 글은 **부른 앱에만** 돌려준다 — 입력창에 넣지 않고, PC로 보내지 않고, 기록·로그에 남기지 않는다(로그는 길이만).
  한 번에 하나만 듣는다: 버블 받아쓰기 중이면 `ERROR_RECOGNIZER_BUSY`. 말이 끝나면 결과를 줘야 하므로 사용자의 자동 중지 설정과 무관하게 자동 중지를 켠다.
- **기본 꺼짐**: 서비스를 매니페스트에서 `android:enabled="false"`로 싣고, 설정 → Recording & inserting 의 "Dictation for other apps" 스위치가 구성요소를 켜고 끈다(`OtherAppsDictation.kt`, `DONT_KILL_APP`).
  꺼져 있으면 다른 앱에게는 서비스가 없는 것으로 보인다. Settings 필드가 아니라 구성요소 상태가 저장값이다 — 한 번도 고르지 않은 상태는 꺼짐(`OtherAppsDictationTest`).
- 마이크는 부른 앱에 귀속된 컨텍스트로 연다(`AudioRecorder.start`의 `micContext`, API 31+): 시스템이 사용을 부른 앱의 것으로 기록하고 그 앱의 `RECORD_AUDIO`를 확인한다.
  귀속 컨텍스트는 `onStartListening` 안에서 만들어야 한다(밖에서 만들면 API 35 에뮬레이터에서 `INSUFFICIENT_PERMISSIONS`).
- 화면 밖 마이크 자격: 부른 앱과 속삭 양쪽에 있어야 하고, 없으면 마이크는 열리되 0 만 온다 → 700ms 뒤 `ERROR_AUDIO`.
  속삭 쪽 자격은 (a) 시스템의 기본 음성 인식 서비스로 지정되거나(`recognition_service.xml`의 `selectableAsDefault`; 삼성 설정에는 고르는 화면이 없다)
  (b) 접근성 서비스가 켜져 있거나(시스템이 묶으면서 프로세스에 자격을 얹는다 — `dumpsys activity`에서 `CAPS`, `curCapability`에 M)
  (c) 버블이 마이크 종류의 포그라운드 서비스로 떠 있으면(`micReady`) 생긴다. 그래서 스위치 설명은 "소리가 안 들어오면 버블이나 자동 입력을 켜 보라"고만 한다.
  API 35 에뮬레이터(지정 없음, 부른 앱이 어시스턴트)에서 본 것: 접근성·버블 모두 꺼짐 → 곧바로 무음(두 번) / 접근성만 켬 → 무음 처리 안 됨(두 번) / 버블만 켬(앱 화면에서 시작) → 7초 내내 열림.
  Galaxy SM-S948N(Android 17)에서 본 것: 지정 없음·부른 앱이 어시스턴트 아님 → 곧바로 무음 / 지정됨·부른 앱이 어시스턴트 아님 → 5초 뒤 무음 / 지정됨·부른 앱이 어시스턴트 → 정상 /
  지정 없음·접근성 켜짐·부른 앱이 어시스턴트 → 2.6초 듣기 정상(한 번) /
  지정 없음·접근성과 버블 둘 다 켜짐·부른 앱이 어시스턴트(build-209) → 5.1~8.8초 듣기 정상(네 번), 받아쓰지 않고 7초 열어 둔 점검도 끝까지 소리가 들어옴(두 번).
  **보지 못한 것**: 실제 폰에서 버블만 켠 경우와 접근성만으로 긴 듣기, 화면이 꺼졌거나 잠긴 상태, 재부팅 뒤처럼 버블이 마이크 종류 없이 되살아난 경우.
  스위치는 에뮬레이터에서 켜고 끄는 것을 확인했다: 켜면 서비스가 보이고 끄면 사라지며, 앱 프로세스와 접근성 연결은 그대로다.
- Whisper 스레드 수는 프로세스가 지금 쓸 수 있는 코어 수로 제한한다(`WhisperCpuConfig.kt`의 `threadCount`, `/proc/self/status`의 `Cpus_allowed_list`) — 버블 받아쓰기에도 적용된다.
  시스템이 묶어 준 서비스는 좁은 cpuset(SM-S948N 에서 8코어 중 4개)에 들어가는데, 스레드가 코어보다 많으면 2.4초 음성에 53초가 걸렸다(제한 후 1.4~1.8초).
- 시험 빌드: `./gradlew :app:assembleDebug -Psoksak.idSuffix=.lab` — 앱 ID 뒤에 `.lab`을 붙여 폰의 속삭 옆에 따로 깔린다(설정·모델·권한이 별개).

## PC로 보내기 (2026-11-11)
- 받아쓴 글을 사용자 PC의 클립보드로 보낸다. 폰 쪽 `PcLink.kt`, PC 쪽 `daemon/`(Rust, 의존 크레이트 없음, `daemon/src/qr.rs` 순수 Rust UTF-8 QR 포함, `daemon/README.md`).
  설정 `pcSend`(`off`/`both`/`pc`)·`pcHost`·`pcCode`·`pcType`·`pcEnter`·멀티 PC 프로필(`Settings.pcProfiles`, 버블 메뉴에서 원탭 전환), 기본 꺼짐. 주소와 코드가 모두 있어야 동작하며 `soksak-daemon pair --qr`과 `soksak://pair` 딥링크로 간편 연동할 수 있다. 버블 메뉴에도 행이 있다(설정된 경우만).
- 프로토콜: TCP 한 번에 `SOKSAK/1 <코드> <바이트 수>[ type][ enter]\n<글>` → `OK`/`OK clipboard`/`OK typed`/`ERR <이유>`. 길이 0은 연결 시험. 양쪽 테스트(`PcLinkTest`, `daemon/tests/roundtrip.rs`)가 같은 형식을 검사한다 — 한쪽을 바꾸면 다른 쪽도.
- 클립보드·바로 입력·PC 자동 엔터 여부는 앱이 요청하지만(`pcType`/`pcEnter`), 실제로 타이핑·엔터를 실행할지는 PC가 정한다: 데몬 설정 `allow_type`(기본 false), `allow_enter`(기본 false, opt-in), `enter_cmd`, `enter_allow_classes`(활성 창 클래스 화이트리스트).
  허용 안 하면 클립보드에만 넣고 `OK clipboard`(버블 "PC clip"), 타이핑만 허용 시 `OK typed`로 답한다. 허용을 폰 요청만으로 켤 수 있게 바꾸지 않는다 — 터미널에 타이핑되면 말한 글이 명령으로 실행된다(2026-11-11 결정).
  타이핑 명령은 `type_cmd`. 사용자 PC(Hyprland + kime)에서는 `wtype`이 입력기 때문에 `1234567890-=qwer…`로 깨져(가상 키맵 무시), `daemon/soksak-paste`(클립보드 + Hyprland `send_key_state`로 Ctrl(+Shift)+V, Omarchy `terminal` 태그 및 일반 터미널 클래스 자동 판별; systemd `PATH` 호환을 위해 `$HOME/.local/bin/soksak-paste` 절대 경로 사용)를 쓴다. 코드 기본값은 범용인 `wtype -` 유지.
- 보안·운영 하드닝: 암호화는 Tailscale에 맡긴다(Tailscale 대역 `100.64.0.0/10`·`fd7a:115c:a1e0::/48`과 로컬만 허용, `allow_lan`으로 해제). 데몬은 동시 연결 상한(16)·오입력 백오프·고정시간 코드 비교(`black_box`)·`copy_cmd`/`type_cmd` 직렬화·자식 프로세스 5초 타임아웃·로컬 경로 비노출 오류(`copy`/`type`/`enter`)·`0700`/`0600` 권한·`code`/`config` mtime 자동 리로드·`soksak-daemon doctor` 진단·`send --type/--enter/--code` 옵션을 지원한다. OkHttp가 아니라 raw 소켓인 이유는 Android가 100.x로 가는 평문 HTTP를 막기 때문이며, 앱 쪽은 타임아웃 시 `Socket.close()`로 중복 입력을 막고 기상 직후 1회 재시도한다.
- 전송 지점은 `PcLink.deliver` 하나(`HeadlessDictation`, `RewriteActivity.acceptVoice`가 호출; 홈 히스토리 원탭 재전송은 `PcLink.send`). 단어장 교정이 끝난 최종 글을 보낸다. `both`는 폰 입력과 동시에, `pc`는 PC 실패 시에만 폰에 입력(글을 잃지 않게). `pc`에서는 버블의 "입력창에서만 보이기"를 무시한다(`gateFor`).
  결과는 버블 알약(`showPcResult`: "To PC"/"PC clip"/"No PC")으로 알린다 — 백그라운드 토스트는 안 뜬다.
- 연동 코드는 비밀정보: 백업 파일에 넣지 않고, 사용자가 폰에 직접 입력하거나 QR로 연동한다. 데몬 로그에는 글 내용을 남기지 않는다.
  Android 자동 백업(Google Drive)·기기 간 이전도 끈다(`allowBackup="false"` + `res/xml/data_extraction_rules.xml`이 모든 도메인 제외, 2026-11-13) — 원작부터 켜져 있어 연동 코드·받아쓴 글·녹음 WAV가 대상이었다. targetSdk 31+에서는 allowBackup만으로 기기 이전이 안 막힌다. 폰 이전은 설정 → 일반(General) 수동 백업으로.
- 사용자 PC에는 `~/.local/bin/soksak-daemon` + 하드닝된 systemd 사용자 서비스(`daemon/soksak-daemon.service`)로 설치돼 있다. `daemon/**`만 바뀐 커밋은 앱 CI를 돌리지 않고 `.github/workflows/daemon.yml`(`cargo fmt --check`, `shellcheck`, `cargo test`, `cargo clippy`, `linux-x86_64` 릴리스 바이너리 아티팩트)만 돈다. cargo는 `~/.cargo/bin`(PATH에 없음).

## 앱 내 업데이트
- `AppUpdater.kt`: Releases API를 익명으로 호출(시간당 60회/IP). 저장소가 공개라 GitHub 토큰 설정은 2026-11-11 지웠다(저장된 값은 다음 저장 때 폰에서 삭제). 모델 다운로드도 같은 경로 → APK를 캐시에 받고
  FileProvider(`update_paths.xml`) URI로 **시스템 패키지 설치 관리자**를 연다(ACTION_VIEW, 브라우저 다운로드와 같은 경로).
- 설정 Updates 페이지는 설정 탭을 열 때 자동으로 Check하고 "Build N is available"을 우선 표시한다.
- 새 빌드가 있으면 홈 맨 위(로고 아래)와 설정 목록 맨 위에 배너(`UpdateBanner`)가 뜬다(2026-11-22). 찾은 빌드는 `UpdateCheck.available` 한 곳에 두고 창·배너·설정이 같이 본다. 홈은 만들어질 때가 아니라 화면에 돌아올 때마다(ON_RESUME, 10분에 한 번) 확인한다 — 버블이 프로세스를 살려 둬서 홈은 거의 다시 만들어지지 않는다. 창의 "Later"는 창이 저절로 다시 뜨는 것만 막고 배너는 남는다. 홈 배너를 누르면 업데이트 창, 설정 배너를 누르면 Updates 페이지.
- 앱이 직접 PackageInstaller 세션을 만드는 방식은 쓰지 않는다. 사용자 폰(Galaxy)에서 그 방식은 "self update"로 분류돼,
  설치된 앱의 installer of record가 이 앱 자신이면 `INSTALL_FAILED_ABORTED: Self update is blocked by unknown source package`로
  거부됐다(웹 설치 후 첫 업데이트는 성공, 두 번째부터 실패). USER_ACTION_REQUIRED를 명시해도 같았다.
- Play 프로텍트 "검사 없이 설치?"와 지문 확인은 시스템 설치 관리자 경로의 OS 보안 단계라 그 경로로는 못 없앤다.
  `setRequestUpdateOwnership`/USER_ACTION_NOT_REQUIRED 세션은 위의 self update 차단 때문에 이 폰에서 해법이 아니다.
- Shizuku 무확인 업데이트는 권한 과다로 2026-12-03 제거했다.
- **동적 코드 패치**(`PatchAppComponentFactory.kt`, `CodePatchRuntime.kt`, `PatchSignature.kt`, `PatchClassLoader.kt`, `PatchRestartActivity.kt`, 2026-12-03):
  APK 고정 영역(매니페스트·리소스·에셋·네이티브·의존성·JNI·`com.voicerewriter.patch.*`·루트 `build.gradle.kts`/`gradle.properties`)의 SHA-256 지문(`PatchBase.FINGERPRINT`)과
  APK 서명 인증서 공개키를 Gradle `generatePatchBase`로 컴파일 타임에 박고, `packageCodePatch`가 `com.voicerewriter.*` 앱 Kotlin DEX만 묶은
  `soksak-patch-<run>.dex.gz`와 `SOKSAK_KEYSTORE`로 서명한 `soksak-patch-<run>.json`을 Release에 함께 올린다.
  Android 10(API 29)+(`InMemoryDexClassLoader` 지원)에서 순수 Kotlin 로직만 바뀐 빌드는 지문이 일치해 앱이 패치만 받아 서명·gzip 해제 크기 검증 후 `:restart` 프로세스(`PatchRestartActivity.kt`) 재시작으로 즉시 반영(설치 확인·Play 프로텍트·지문 없음),
  API 28 이하이거나 지문이 다르면 자동으로 전체 APK 설치 경로로 분기한다. 시작 4초 내 미처리 크래시, 치명적 `LinkageError`, 또는 부트 2회 실패 시 자동 롤백해 원본 APK로 복구하며, 설정 → 업데이트에서 수동 복구도 가능.

## 설정 화면 구조 (2026-11-22)
- 설정 탭은 목록(`page == null`)으로 열리고, 행을 누르면 그 섹션만 있는 페이지(`SettingsPage`)로 간다 — 한 화면에 열 섹션이 이어져 찾기 어려웠다(사용자 요청).
  묶음: 받아쓰기(Models & language, Recording & inserting, Voice lock, Compare models) / 버블·PC(Bubble, Send to PC) / 맞춤 설정(단어장·수정에서 배운 것·연락처 — 자체 화면이라 목록에서 바로 엶) / 앱(Privacy, Updates, Troubleshooting = 예전 Reliability+Feedback, General).
- 페이지를 별도 액티비티·컴포저블 상태로 쪼개지 않는다: `snapshot()`이 `SettingsScreen`의 상태로 Settings 전체를 다시 만든다. 섹션은 `if (page == …) Section { }`로 가리기만 한다. 새 설정은 맞는 페이지의 Card에 넣고, 새 페이지는 `SettingsPage` + 목록의 `IndexRow` + `I18n.KO`.
- 뒤로: 헤더(제목 줄 전체)와 시스템 뒤로(`BackHandler`). 탭을 나갔다 오면 목록부터.
- 목록↔페이지는 `AnimatedContent`로 250ms 좌우 슬라이드. 전환 중에는 두 화면이 동시에 composition에 있으므로 본문에서는 `page`가 아니라 그 화면의 `shown`으로 가린다.
- 보라 머리글(`HeroHeader`)은 본문과 같이 스크롤된다. 머리글이 올라가면 본문이 투명한 상태 표시줄 밑으로 지나가 시계와 겹치므로, `StatusBarScrim`이 스크롤한 만큼 바탕색을 상태 표시줄 높이에 덧씌운다(2026-12-10).
- 설정 목록에서 여는 자체 액티비티(단어장·수정에서 배운 것·연락처·모델 비교·라이선스)는 `SubScreen(title) { … }`(`SubScreen.kt`)로 감싼다 — 설정 페이지와 같은 머리글·뒤로·바탕. 새 하위 화면도 이 틀을 쓰고, 화면 제목은 그 화면을 여는 행 이름과 같게 한다.

## 화면 글자·색 (2026-12-10)
- 글자 스타일은 `ui/Type.kt`의 `soksakTypography(korean)`: 모든 스타일에 어절 줄바꿈(`LineBreak.WordBreak.Phrase` — 한국어가 "해 주 / 세요"로 끊기지 않게), 한국어 화면에서는 label 스타일(Material이 버튼에 쓰는 것)의 자간 0·글꼴 Mulish(고정폭+넓은 자간이 한글을 "나 중 에"로 벌렸다). 직접 `MonoEyebrow`나 `PlexMono`를 쓰는 라벨은 `.trackedFor(text)`를 거친다: 한글이 든 글이면 자간 0에 글꼴도 Mulish로 바꾼다(모노 폰트에는 한글이 없어 공백만 그 폰트로 그려지는데, 글자 폭 공백이라 "사용  중"처럼 갈라져 보였다). 영어 글은 모노 그대로.
- 초록·빨강 같은 의미색은 `statusColors()`(`ui/Theme.kt`의 `StatusColors`, 밝은·어두운 테마 값)로 읽는다. `Color(0xFF3E8E5A)` 같은 밝은 테마 값을 화면 코드에 박지 않는다 — 어두운 테마에서 밝은 상자·어두운 글자로 나온다. 이 규칙과 `MonoEyebrow`의 `trackedFor`, 그리고 "`setContent`로 화면을 그리는 액티비티는 `enableEdgeToEdge`를 부른다"(XML 테마가 시스템 바 아이콘을 흰색으로 둬서 밝은 판 위에서 사라진다; 아래에서 올라오는 시트인 `RewriteActivity`만 예외)는 `UiGuardTest`가 main 소스 전체를 훑어 검사한다.
- 화면에 보이는 글이 `tr()` 호출이 아니라 데이터에서 오면 번역이 빠진다. 모델 설명(`WhisperModel.sizeLabel`)은 `localizedModelNote`가 " · " 조각마다 `tr()`을 거치고, `ModelNoteI18nTest`가 조각마다 한국어가 있는지 본다. 받아쓰기 언어 이름은 `DictationLanguage.displayLabel`.
- 버블 메뉴(`ModelPicker`) 같은 오버레이 창은 그림자가 창 밖으로 못 나간다: 카드 둘레에 그림자 여유(`SHADOW_*_DP`)를 두고 `clipToPadding = false`. 버블 쪽 여유는 버블 원에 닿기 직전까지만 둔다(창이 버블을 덮으면 그 자리의 터치를 메뉴가 가져간다). 폭이 dp 고정인 칸의 글자는 폰 글꼴 크기를 키워도 들어가게 줄인다(`fittedTextPx`).

## 언어
- 전체 화면·버블 알약·포그라운드 알림·업데이트 팝업까지 한국어/영어 지원(`I18n.kt`): 호출부는 영어 그대로 두고 `tr("English")`/`trf("…%s…", x)`로 감싼다. 한국어는
  `I18n.KO` 맵에서 영어 문장을 키로 찾고, 없으면 영어. 템플릿은 `%s`만(위치 인자 `%1$s`는 Kotlin 템플릿과 충돌).
  언어: 휴대폰 따름/한국어/English(설정 → 일반 → 언어, `Settings.uiLanguage`). `SoksakApplication` 기동 시(백그라운드·부팅·위젯·잠금화면 진입 포함) `I18n.mode`를 자동 동기화한다.
  UI 문자열을 추가하면 `I18n.KO`에도 넣는다(`I18nTest`가 자리표시자 수와 소스 전체 `tr()`/`trf()` 키 누락을 전수 검사).

## 작업 규칙
- 커밋 작성자: `KyongSik-Yoon <sam1287@gmail.com>` — 저장소 로컬 git config에 설정돼 있어 그냥 `git commit`하면 된다(2026-11-10부터, 공개 저장소라 회사 메일을 쓰지 않는다). 세션이 요구하는 attribution 줄을 메시지 끝에 붙인다.
- push 전에 제거·이름변경한 심볼을 `grep -rn`으로 전부 확인 (CI 한 번이 ~5분).
- 새 기능에는 가능한 범위의 JVM 단위 테스트를 `android/app/src/test`에 추가.
- 화면을 고치면 에뮬레이터에서 직접 눌러 보고 캡처로 확인한다(코드만 읽고 끝내지 않는다 — 2026-12-10 점검에서 나온 결함은 전부 화면을 봐야 보이는 것이었다: 어절 중간 줄바꿈, 벌어진 버튼 글자, 잘린 그림자, 어긋난 줄). AVD `ow35`(x86_64 + arm64 번역, `ANDROID_AVD_HOME=~/.config/.android/avd`), 시험 빌드 `./gradlew :app:assembleDebug -Psoksak.idSuffix=.lab`. 한국어·영어, 밝은·어두운 테마(`cmd uimode night yes`), 큰 글꼴(`settings put system font_scale 1.3`), 좁은·넓은 폭(`wm size 840x2400` = 320dp, 끝나면 `wm size reset`)을 본다. 누르고 캡처하는 일은 `scripts/emu_ui.py`(`texts`로 화면의 글과 좌표, `tap`·`long`·`shot`을 `--`로 이어 씀; `adb -e`라 폰에는 닿지 않는다)로 한다. 앱을 다시 깔거나 강제 종료하면 접근성 서비스가 꺼지므로 `settings put secure enabled_accessibility_services <패키지>/com.voicerewriter.OpenWisprAccessibilityService`로 다시 켠다. 끝나면 시험 앱을 지우고 바꾼 시스템 설정(언어·테마·글꼴)을 되돌린다. 에뮬레이터에서는 Whisper가 매우 느리고 마이크가 무음이라 변환 결과 알약은 못 본다.
- Settings에 필드를 추가하면 `Settings.kt`(필드·Key·read·write)와 `SettingsActivity.snapshot()`을 함께 고친다
  (snapshot이 UI 상태로 Settings 전체를 다시 만들기 때문에 빠지면 기본값으로 덮인다).
- APK에 들어가는 라이브러리·폰트·네이티브 바이너리를 추가하거나 빼면 `android/app/src/main/assets/third_party_notices.txt`(설정 → General → Open source licenses, `ThirdPartyNoticesTest`)를 함께 고친다. 라이선스가 MIT/Apache/OFL가 아니면 배포 조건을 먼저 확인한다 — Moonshine 한국어 모델은 Community License(사본·Notice·"Powered by Moonshine AI" 표시 의무)라 Release에서 내렸다(2026-11-10).
- 비밀정보(토큰, 키)는 Claude가 웹 입력란에 직접 넣지 않는다 — 사용자가 입력.
- 저장소와 Release는 공개다. 새 Release·모델을 올리기 전에 재배포 가능한 라이선스인지 확인하고(위 고지 규칙), 비밀정보는 GitHub Secret으로만 둔다. 다른 공개 저장소·외부 공개 리소스를 새로 만드는 일은 여전히 사용자 확인을 받는다.

## 백로그
- Compare models 결과로 기본 모델 확정 — Turbo (NPU)를 같은 녹음으로 재서 Medium (NPU)·Small ACFT와 비교(속삭임 10문장 포함).
- (보류) Nemotron 3.5 스트리밍: sherpa-onnx가 다시 들어왔으니 지원 여부만 확인하면 시도 가능.
