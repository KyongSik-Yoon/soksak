# Soksak (속삭) 개선 · 추가 기능 마스터 로드맵

> 작성일: 2026-12-06
> 원칙: `CLAUDE.md` 확정 제외 항목(GPU, 클라우드 STT, LLM 리라이트, Shizuku, 조용히 말하기 자동중지 수정 등)은 배제하고, 코드 감사에서 도출된 모든 개선·추가 요소를 Phase별로 구현·테스트·체크한다.

## 진행 요약
- [x] **Phase 1**: 핵심 안정성 · 버그 · 데이터 무결성 패치 (10/10) — `:app:assembleRelease` & `:app:testReleaseUnitTest` 통과
- [x] **Phase 2**: PC 데몬(`daemon/`) · `PcLink.kt` 하드닝 & 신규 기능 (7/7) — Rust 29테스트·clippy·fmt·실기 QR + Android 빌드·단위 테스트 통과
- [x] **Phase 3**: 오디오 플랫폼 · 인식 · 단어장 · Voice Lock 업그레이드 (6/6) — `:app:assembleRelease` & 전체 단위 테스트 통과
- [x] **Phase 4**: 일상 UX 신규 기능 세트 (6/6) — `:app:assembleRelease` & 전체 단위 테스트 통과
- [x] **Phase 5**: 다국어(I18n) 완결 & 테스트 계약 강화 (3/3) — 514개 한글 키·604개 `tr`/`trf` 리터럴 호출 누락 0건 전수 계약 테스트 통과
- [x] **Phase 6**: CI · 빌드 · 하네스 · 문서 정합성 마감 (5/5) — `check-harness-refs.sh` (`harness refs OK`) 및 6개 문서 정합성 완료

> **전체 완료 (37/37)** — 2026-12-06 최종 통합 검증 통과 (`:app:assembleRelease`, `:app:testReleaseUnitTest`, `cargo test` 29/29, `cargo clippy -D warnings`, `cargo fmt --check`, `check-harness-refs.sh`, `sh -n daemon/soksak-paste`).

---

## Phase 1. 핵심 안정성 · 버그 · 데이터 무결성 패치 (Android 코어 & UI)
- [x] **1.1** `AudioRecorder.stop()`/`cancel()` 종료 순서 수정(`r.stop()` 선행, 워커 합류·플러시·게이트 종료 백그라운드화, `VoxLockEngine.ChunkModel.close()` 동기화) 및 `start()` 실패 시 리소스 누수·상태 고착 수정
- [x] **1.2** `LocalWhisperStt` 락 해제 후 전사 레이스 수정 + `WhisperContext.release()` Executor `shutdown()` 누수 수정 + `jni.c` `whisper_full` 실패 시 에러 코드 반환/예외 전파 및 NULL 체크·데드 심볼 정리
- [x] **1.3** `SpeakerGateSession` `RejectedExecutionException` 레이스 수정 + O(N²) 스코어링 최적화 + `AudioRecorder` 중복 `chunks` 제거 및 녹음 길이 안전 상한 추가
- [x] **1.4** `StreamingWhisper` 원음 전환(`streamGeneration`) 원자성·구 세대 폐기 정리 + 조용히 말하기 프레임 0할당 + `LocalSherpaStt` 중복 VAD 제거 + `WavIo` 스트리밍 쓰기
- [x] **1.5** 상주 모델 메모리 관리(`onTrimMemory` + 엔진 전환 시 비활성 엔진 해제 + 유휴 언로드) + `BubbleService.warmModels()`가 `forDictation().sttModel` 워밍하도록 수정 + `OrtSession.SessionOptions` 닫기 + `voxlock_qnn_jni.c` 4.88MB 상주 버퍼 절약 및 `rpcmem` 누수 방지 + `ADSP_LIBRARY_PATH` 동기화
- [x] **1.6** `SettingsSync` `autoEnterSeconds` 동기화 누락 수정 + `BubbleService` 코루틴 스코프 누수 및 메뉴 리오픈 `save()` 직렬화
- [x] **1.7** `VocabActivity` 중복 키 크래시 수정 + `LearnedVocabActivity.kt` raw NUL 바이트(`0x00`) 제거 + `HomeActivity` 연도 경계 "어제" 계산 버그 수정
- [x] **1.8** `DictationHistory` / `PendingAudio` / `VocabRepository` 원자적 쓰기(`tmp -> renameTo`)·손상 줄 복구·고아 WAV 정리 + `keepHistory=false` 잔여 WAV 정리 + `SettingsActivity` "모든 데이터 지우기" 확인 다이얼로그 및 완전 삭제 정리
- [x] **1.9** `OpenWisprAccessibilityService` `AccessibilityNodeInfo` `recycle()` 누수 및 `onDestroy()` 핸들러·노드 정리
- [x] **1.10** 동적 코드 패치 API 29+ 가드(`AppUpdater`·`CodePatchRuntime`) + `PatchSignature` `android.util.Base64` 호환 + 부트 헬스체크 보완(치명적 `LinkageError` 롤백/UI 진입 검증) + gzip 해제 크기 검증 + `PatchRestartActivity` API 34+ 전환 + `AppUpdater` APK 다운로드 `browser_download_url` 우선 + `BubbleControlReceiver` 액션 화이트리스트

---

## Phase 2. PC 데몬(`daemon/`) · `PcLink.kt` 하드닝 & 신규 기능
- [x] **2.1** `daemon/src/lib.rs` 보안·동시성 하드닝: 동시 연결 상한(세마포어), `copy_cmd`/`type_cmd` `Mutex` 직렬화, 오입력 전역/피어 백오프, `same_code` 고정시간 비교(`black_box`), 로컬 명령 경로 유출 차단(고정 토큰 `copy`/`type`), 자식 프로세스 타임아웃, 요청 총 데드라인, `Config` 검증, `0700` 디렉터리·원자적 코드 재발급
- [x] **2.2** `PcLink.kt` 신뢰성 개선: 타임아웃 시 `Socket.close()`로 중복 입력 차단, 기상 직후 1회 재시도/타임아웃 조정, 에러 메시지 세분화(`copy`/`type`/`too long`), 주소 파싱(`http://...` 거부)
- [x] **2.3** `daemon/soksak-paste` 일반 Hyprland 터미널 클래스 폴백·`set -eu` + `daemon/soksak-daemon.service` systemd 하드닝
- [x] **2.4** PC 쪽 Auto Enter (데몬 `allow_enter = false` opt-in + `enter_cmd` + 프로토콜 `enter` 플래그 + 창 화이트리스트 + 앱 설정/버블 연동 완료)
- [x] **2.5** QR 코드 페어링 (순수 Rust UTF-8 반블록 QR `soksak-daemon pair --qr` + Android 딥링크 `soksak://pair` 수신·원샷 파싱 완료)
- [x] **2.6** 멀티 PC 프로필(`Settings.pcProfiles`, 이름/주소/코드/type) 및 버블 퀵 메뉴 원탭 전환
- [x] **2.7** `soksak-daemon doctor` (Tailscale·포트·디스플레이·명령어·서비스 일괄 진단) + `send --type/--code` 옵션 + `code`/`config` mtime 자동 리로드

---

## Phase 3. 오디오 플랫폼 · 인식 · 단어장 · Voice Lock 업그레이드
- [x] **3.1** `AudioRecordingCallback.isClientSilenced` 실시간 감지(API 29+) — 타 앱 마이크 점유와 FGS 차단 구분 및 버블 알림
- [x] **3.2** 녹음 중 오디오 포커스(`AudioFocusRequest`, 설정 토글: 미디어 일시정지/덕킹) + 블루투스/외부 마이크 우선 라우팅 옵션 & `routedDevice`·클리핑 비율 진단 로그
- [x] **3.3** 텍스트 후처리 정밀도 개선: `VocabCorrector` 특수문자·기호(`Next.js`, `C++`, `CI/CD`, `whisper.cpp`) 및 한영 혼합 매칭 수정 + 한글 자모 분해(NFD) 근사 매칭 + `LocalWhisperStt` `previousText` 환각 전달 + `HallucinationFilter` 문장 단위 에코 검사 + `RepetitionLoop` 다단어 절단 루프 탐지
- [x] **3.4** 단어장 자동학습 고도화: `VocabRepository.learnFromEdit()` Myers/LCS 단어 diff + 한국어 조사 접미사 자동 분리 + `AppContext` 기반 320자 프롬프트 우선순위 정렬 + 헤드리스 즉시 교정 진입점(버블 메뉴 "마지막 단어 고치기") + 인라인 편집 학습 피드백 토스트
- [x] **3.5** NPU 런타임 오류/`NpuLoadGuard` 시 설치된 CPU 모델 자동 1회 폴백 + `LocalSherpaStt.echoRetry()`에 `biasPrompt` 전달 및 가용 CPU 모델 일반화
- [x] **3.6** Voice Lock 실시간 유사도 테스트 미터(CAM++ 0.00~1.00 점수·클리핑 여부 실시간 표시) 및 추가 샘플 보강

---

## Phase 4. 일상 UX 신규 기능 세트 (Android 앱)
- [x] **4.1** 퀵 설정 타일(`TileService`): 상단 퀵 패널 원탭 버블 켜기/끄기
- [x] **4.2** 앱별 Auto Enter 제외 목록(`autoEnterExcludePackages`, 설정 UI + `OpenWisprAccessibilityService`/`AutoEnter` 연동)
- [x] **4.3** 헤드리스 녹음/변환 취소 제스처(아래 스와이프/X 드래그) 및 직전 입력 되돌리기(Undo, `LastDictation` 기반)
- [x] **4.4** 히스토리 `LazyColumn` 전환(보관 한도 500) + 상단 검색·앱 필터 + 원탭 "PC로 다시 보내기"
- [x] **4.5** `PendingAudio`/Unfinished/Compare 강화: 내장 WAV 오디오 재생 + 실패 사유(`reason`)·녹음 모드(`quietMode`/`voiceIsolation`) 메타데이터 기록 + Unfinished 모델 지정 재시도 + `CompareActivity` 원래 모드 재현 및 개발자 버튼 정리
- [x] **4.6** 버블 메뉴 `"Models…"` 모델 페이지 직행 딥링크 + `VocabActivity` 단어 인라인 수정·검색 + `Backup.kt` 누락 필드(`keepHistory`, `keepDays`, 버블 설정, 빈 단어장 복원, 복원 후 버블 갱신) 보강 + `RewriteActivity` `StreamingWhisper`·`TranscribeProgress` 통합

---

## Phase 5. 다국어(I18n) 완결 & 테스트 계약 강화
- [x] **5.1** 백그라운드/부팅/위젯/잠금화면 진입 시 `I18n.mode` 자동 동기화(`SoksakApplication` / `BubbleService.onCreate`)
- [x] **5.2** 미번역 7개 화면(`Onboarding`, `Rewrite`, `AccessibilityConsent`, `Vocab`, `LearnedVocab`, `ContactsImport`, `Compare`, `FixDictation`) + 버블 알약·포그라운드 알림·`LockHandle`·`DeviceFit`·`AppUpdater`·`HomeActivity.formatSaved`·`AndroidManifest` 라벨·`VoiceEnrollment` 영문 문구 + 조용히 말하기 구 안내 문구 수정
- [x] **5.3** 테스트 공백 메우기: `I18nTest` 소스 전체 `tr()`/`trf()` 키 전수 누락 검사, `DictationHistoryTest`, `VocabRepositoryTest`, `SettingsSyncTest`/`BackupTest` 필드 누락 자동 검증, `CodePatchTest` API 29 가드, `HomeActivity` 연도 경계 날짜 테스트

---

## Phase 6. CI · 빌드 · 하네스 · 문서 정합성 마감
- [x] **6.1** `.github/workflows/ci.yml` `concurrency` 그룹 + `convert-model.yml` `paths-ignore` + `check-harness-refs.sh` 자동 실행 + `scripts/ci-wait.sh` `sherpa-qnn` 실패/패치 출력 개선
- [x] **6.2** `android/app/build.gradle.kts` `generatePatchBase` 해시에 루트 `build.gradle.kts`·`gradle.properties` 포함 + 패치 출력 디렉터리 정리 + `settings.gradle.kts` 미사용 `flatDir` 정리
- [x] **6.3** `.github/workflows/daemon.yml` `cargo fmt --check`, `shellcheck daemon/soksak-paste`, 정적 릴리스 바이너리 아티팩트 빌드 추가 + `daemon/README.md` 플랫폼별 프리셋 및 경로 안내 정합성
- [x] **6.4** `scripts/check-harness-refs.sh` 확장자(`.rs`/`.toml`/`.xml`/`.patch`/`.html`/`.py`/`.service`/`.txt`) 및 `daemon/` 심볼 검사 확장
- [x] **6.5** `CLAUDE.md`, `.claude/CHANGELOG.md`, `README.md`, `README.ko.md`, `docs/index.html` 전체 최신 상태 반영 및 최종 통합 검증
