<div align="center">

<img src="docs/assets/icon.svg" width="68" height="68" alt="속삭 아이콘" />

# 속삭 (Soksak)

**기기 안에서 전부 돌아가는 Android Whisper 음성 받아쓰기 — 플로팅 버블, Qualcomm NPU 가속, 내 목소리 분리, PC 바로 보내기.**

[English](README.md) · **한국어**

[![최신 APK](https://img.shields.io/github/v/release/KyongSik-Yoon/soksak?label=APK%20%EB%8B%A4%EC%9A%B4%EB%A1%9C%EB%93%9C&color=6E56A8&style=flat-square)](https://github.com/KyongSik-Yoon/soksak/releases/latest)
[![Android](https://img.shields.io/badge/Android-7.0%2B%20(arm64)-4B3A6B?style=flat-square)](https://github.com/KyongSik-Yoon/soksak/releases/latest)
[![오프라인](https://img.shields.io/badge/%EC%98%A8%EB%94%94%EB%B0%94%EC%9D%B4%EC%8A%A4-100%25%20%EC%98%A4%ED%94%84%EB%9D%BC%EC%9D%B8-2E7D5B?style=flat-square)](#음성-모델)
[![언어](https://img.shields.io/badge/Whisper-100%EA%B0%9C%20%EC%96%B8%EC%96%B4-574289?style=flat-square)](#무엇을-하나)
[![웹사이트](https://img.shields.io/badge/%EC%86%8C%EA%B0%9C-soksak.ksyoon.com-3B2F4A?style=flat-square)](https://soksak.ksyoon.com/)
[![라이선스: MIT](https://img.shields.io/github/license/KyongSik-Yoon/soksak?color=2E7D5B&style=flat-square)](LICENSE)

<br />

<a href="https://soksak.ksyoon.com/">
  <img src="docs/assets/demo.gif" alt="속삭 시연: 플로팅 버블 스트리밍 받아쓰기, 자동 엔터, 내 목소리만 NPU 분리, Tailscale PC 전송" width="880" />
</a>

<sub>인터랙티브 소개 페이지: <a href="https://soksak.ksyoon.com/">soksak.ksyoon.com</a> · 음성은 폰 밖으로 절대 나가지 않습니다.</sub>

</div>

---

휴대폰에서 말하면 지금 쓰고 있는 앱의 입력창이나 내 컴퓨터에 글로 넣어 주는 **Android 온디바이스 받아쓰기 앱**입니다.
음성 인식은 전부 기기 안에서(Whisper, CPU 또는 Qualcomm Snapdragon NPU) 돌고, 소리를 서버로 보내지 않습니다.

> **포크 안내:** 이 프로젝트는 [RohitAg13/openWispr](https://github.com/RohitAg13/openWispr)(MIT)를 포크해서 갈라져 나온 프로젝트입니다.
> 원작의 Android 앱을 바탕으로 온디바이스·한국어/개발 환경·NPU 가속·PC 연동 중심으로 크게 고쳤고, 원작과는 별개로 관리합니다.
> 원작자에게 감사드립니다. 원작의 macOS 앱, LLM 다듬기, 클라우드 STT 연동은 이 포크에 없습니다.

## 무엇을 하나

- **떠 있는 버블**: 아무 앱에서나 버블을 누르고 말하면 포커스를 뺏지 않고 그 입력창에 글을 넣습니다(접근성 서비스). 8초 동안 쓰지 않으면 화면 가장자리 탭으로 숨고 키보드가 올라오면 다시 나옵니다. 버블을 항상 표시해 두면 키보드를 띄우지 않고도 화면의 입력창에 바로 넣을 수 있습니다.
- **100개 언어 + 한국어·영어 개발 용어**: Whisper가 지원하는 100개 언어(앱 UI는 한국어/영어)를 다룹니다. 한국어 문장에 영어 개발 용어가 섞인 발화에 맞춰 단어장·별칭 교정(조사·어미 보존)과 말투 예시 프롬프트를 제공합니다.
- **말하는 동안 변환**: 말이 0.5초 쉴 때마다 조각을 미리 변환해서(CPU·NPU 공통), 말을 멈춘 뒤 기다리는 시간을 약 20초에서 3초 수준으로 줄입니다.
- **자동 엔터**(선택): 글을 넣고 1~5초 뒤 Enter 또는 전송 버튼까지 눌러 손대지 않고 보냅니다. 기다리는 동안 버블에 `⏎`와 줄어드는 링이 보이고, 버블을 누르면 취소됩니다.
- **조용히 말하기**: 속삭이듯 말해도 녹음을 자르지 않고 받아씁니다(전용 500~2500Hz 대역 음성 감지).
- **내 목소리 학습·분리**: 설정에서 짧은 문구 3개로 내 목소리를 등록하면:
  - **CAM++ 상시 화자 게이트**(기본 켬): 쉬는 틈의 TV·타인 말소리를 걸러 자동 중지가 풀리지 않게 지킵니다.
  - **내 목소리만(`VoxLock v2`)**(버블 메뉴에서 토글): 시끄러운 곳에서 Snapdragon QNN NPU(미지원 기기는 INT8 CPU)로 겹친 말소리 중 내 말만 실시간 분리합니다.
- **버블 퀵 메뉴**: 버블을 길게 누르거나 위로 휙 밀면 모델·조용히 말하기·내 목소리만·자동 엔터·PC 전송 메뉴가 뜹니다. 버블 아래 작은 배지(`SA`, `T`, `MN`, `TN`)가 현재 모델을 보여 줍니다.
- **PC로 보내기**(선택): 받아쓴 글을 Tailscale로 내 컴퓨터 클립보드나 쓰던 입력창에 바로 보냅니다. 잠금화면 위젯이나 잠금화면 가장자리 핸들로 폰을 풀지 않고도 보낼 수 있습니다. 컴퓨터 쪽은 [`daemon/`](daemon/README.md).
- **모델 비교**: 저장된 녹음을 내려받은 모든 모델로 한꺼번에 다시 돌려 정확도와 속도를 비교할 수 있습니다(설정 → Compare models).

## 다운로드 및 시작하기

1. **APK 설치**: [**GitHub Releases (최신)**](https://github.com/KyongSik-Yoon/soksak/releases/latest)에서 `arm64-v8a` APK를 내려받아 설치합니다(Android 7.0 / API 24 이상).
   - 앱 안의 업데이트 알림이나 [**Obtainium**](https://github.com/ImranR98/Obtainium)으로 새 빌드를 자동으로 받을 수 있습니다.
2. **권한 허용**: 안내에 따라 접근성 서비스와 마이크 권한을 켭니다.
3. **모델 내려받기**: **설정 → 모델 · 언어**에서 음성 모델을 내려받습니다. 기본값은 `Small ACFT (FUTO)`이며, 지원하는 Snapdragon 기기에서는 NPU 모델이 자동으로 표시됩니다.

## 음성 모델

| 모델 | 배지 | 엔진 | 크기 | 비고 |
| --- | :---: | --- | :---: | --- |
| **Small ACFT (FUTO)** | `SA` | `whisper.cpp` (CPU) | ~264 MB | 기본값, 짧은 클립에 맞춘 미세조정 |
| **Large v3 Turbo ACFT q4_0** | `T` | `whisper.cpp` (CPU) | ~450 MB | CPU 중 가장 정확, 느림 |
| **Medium (NPU)** | `MN` | `sherpa-onnx` + QNN | ~1.5 GB | Snapdragon 8 Elite Gen 5 (`SM8850`) 전용 |
| **Large v3 Turbo (NPU)** | `TN` | `sherpa-onnx` + QNN | ~1.6 GB | Snapdragon 8 Elite Gen 5 (`SM8850`) · Snapdragon 8 Elite (`SM8750`) |

모델은 앱에서 고를 때 이 저장소의 GitHub Releases에서 내려받습니다. 라이선스는 앱의 **설정 → General → 오픈소스 라이선스**에 있습니다.

## PC로 보내기 (`daemon/`)

폰에서 말하고 컴퓨터에서 바로 붙여넣습니다(중간 서버 없음, 음성은 폰 밖으로 나가지 않음):

```bash
cd daemon
cargo build --release
soksak-daemon pair
```

출력된 PC 주소와 연동 코드를 앱의 **설정 → PC로 보내기**에 입력하면 됩니다. systemd 서비스, Wayland/Hyprland 바로 입력 설정은 [`daemon/README.md`](daemon/README.md)를 참고하세요.

## 빌드

```bash
cd android
./gradlew :app:assembleRelease :app:testReleaseUnitTest
```

- Android SDK와 JDK 25가 필요합니다(컴파일 대상은 Java 17).
- NPU용 `sherpa-onnx` JNI와 QNN 런타임은 CI의 `sherpa-qnn` 잡이 만들어 넣습니다. 로컬 빌드에서는 NPU 모델이 동작하지 않습니다.
- `main`에 push하면 CI가 APK를 만들어 Release `build-<번호>`에 올리고, 앱이 새 빌드를 알려 줍니다.

## 라이선스

MIT — [LICENSE](LICENSE). 원작(OpenWispr contributors)의 저작권 표시를 그대로 유지합니다.  
앱에 들어 있는 제3자 구성요소의 고지는 [`android/app/src/main/assets/third_party_notices.txt`](android/app/src/main/assets/third_party_notices.txt)에 있습니다.
