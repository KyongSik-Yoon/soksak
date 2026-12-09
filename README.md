<div align="center">

<img src="docs/assets/icon.svg" width="68" height="68" alt="Soksak icon" />

# Soksak (속삭)

**Private, on-device Whisper & Cohere 2 voice dictation for Android — floating bubble, Qualcomm NPU acceleration, speaker isolation, and direct PC sync.**

**English** · [한국어](README.ko.md)

[![Latest APK](https://img.shields.io/github/v/release/KyongSik-Yoon/soksak?label=Download%20APK&color=6E56A8&style=flat-square)](https://github.com/KyongSik-Yoon/soksak/releases/latest)
[![Android](https://img.shields.io/badge/Android-7.0%2B%20(arm64)-4B3A6B?style=flat-square)](https://github.com/KyongSik-Yoon/soksak/releases/latest)
[![Offline](https://img.shields.io/badge/On--Device-100%25%20Offline-2E7D5B?style=flat-square)](#on-device-speech-models)
[![Languages](https://img.shields.io/badge/Whisper-100%20Languages-574289?style=flat-square)](#features)
[![Website](https://img.shields.io/badge/Demo-soksak.ksyoon.com-3B2F4A?style=flat-square)](https://soksak.ksyoon.com/)
[![License: MIT](https://img.shields.io/github/license/KyongSik-Yoon/soksak?color=2E7D5B&style=flat-square)](LICENSE)

<br />

<a href="https://soksak.ksyoon.com/">
  <img src="docs/assets/demo.gif" alt="Soksak demo: floating bubble streaming Whisper transcription, hands-free Auto Enter, Voice Lock NPU isolation, and Tailscale PC sync" width="880" />
</a>

<sub>Interactive showcase at <a href="https://soksak.ksyoon.com/">soksak.ksyoon.com</a> · Audio never leaves your device.</sub>

</div>

---

Speak into **any Android app** — or straight into your **PC** — using a floating bubble that never steals focus. Everything runs locally on your phone via **whisper.cpp** (CPU), **Cohere Transcribe 2 Nano** (`sherpa-onnx` CPU), or **Qualcomm Hexagon NPU** (`sherpa-onnx` QNN). No cloud STT, no accounts, no telemetry.

> **Fork notice:** Soksak is an independent fork of [RohitAg13/openWispr](https://github.com/RohitAg13/openWispr) (MIT), extensively reworked into an Android-only, 100% on-device dictation app and maintained separately from upstream. Many thanks to the original author. Upstream's macOS app, LLM rewrite/polish, and cloud STT providers are not included in this fork.

## Features

- **Floating Bubble in Any App** — Tap the bubble to dictate into whatever input field you're using via Android's Accessibility Service, without stealing focus or dismissing your keyboard. Toggle the bubble anytime from Android's **Quick Settings tile**, swipe down (or drag to `X`) to cancel mid-recording/transcription, or undo the last insertion from the bubble menu. After 8 seconds of inactivity it tucks neatly into a slim edge tab (and peeks back out when the keyboard opens). With *Only on text fields* turned off, it can even insert into an on-screen text box without opening the keyboard.
- **Transcribe While You Talk** — Automatically slices speech during brief 0.5 s pauses and decodes chunks mid-utterance (both CPU & NPU), cutting post-speech wait time from ~20 s down to ~3 s. If an NPU runtime error occurs, Soksak automatically falls back to an installed CPU model.
- **100 Languages + Custom Vocabulary** — Supports all 100 Whisper dictation languages, with **full English and Korean app UI** (every screen, bubble pills, and notifications). Add domain vocabulary (including symbols like `Next.js`, `C++`, `CI/CD`), phonetic/alias replacements (preserving Korean particles/suffixes and Jamo near-matches), auto-learning from edits, and a style-example prompt — battle-tested for code-switched developer prompts.
- **Auto Enter (Hands-Free Send)** — Optionally trigger Enter or tap the app's Send button 1–5 seconds after insertion, with a **per-app exclusion list** for messengers or notes where you never want automatic sending. A green countdown ring with `⏎` appears on the bubble; tap to cancel anytime.
- **Quiet Mode (Whisper Dictation)** — *Soksak* means "whisper" in Korean. A dedicated 500–2500 Hz band-pass speech detector lets you whisper in quiet offices without Silero VAD cutting you off.
- **Voice Lock (Speaker Gate & NPU Isolation)** — Enroll your voice once with 3 short phrases, verify match scores with the **real-time Voice Lock test meter**, and reinforce your profile with a 3 s current-room sample:
  - **CAM++ Speaker Gate** *(always-on by default)*: filters out TV and nearby voices during pauses so background chatter never resets auto-stop or leaks into your transcript.
  - **Only My Voice (`VoxLock v2`)** *(toggle from the bubble menu)*: real-time target speaker extraction accelerated on Snapdragon QNN NPU (with INT8 ONNX CPU fallback) for noisy environments and overlapping voices.
- **Long-Press / Flick-Up Quick Menu** — Long-press or flick up on the bubble to switch models, jump straight to **Models…**, toggle Quiet Mode, Only My Voice, Auto Enter, PC destination/profile, fix the last word, or undo the last insertion. The small badge under the bubble always shows the active model (`SA`, `CN`, `T`, `MN`, `TN`).
- **Send to PC over Tailscale (Even Locked)** — Pair via **terminal QR code (`soksak-daemon pair --qr`)** or `soksak://pair` deep link with the zero-dependency Rust [`soksak-daemon`](daemon/README.md) to send finished text straight to your computer's clipboard or active window over your private Tailscale network — triggerable from the lock-screen widget or edge handle without unlocking your phone. Supports **multiple PC profiles** (one-tap switching from the bubble menu), opt-in **PC Auto Enter**, and `soksak-daemon doctor` diagnostics.
- **Searchable History, Audio Playback & Model Comparison** — Keep up to 500 on-device dictations with instant search, app filters, one-tap resend to PC, and built-in WAV playback for saved recordings. Re-run saved recordings across all downloaded models side by side (`Settings → Compare models`) to measure accuracy and speed on your own voice.

## Download & Setup

1. **Install the APK** — Download the latest signed `arm64-v8a` APK from [**GitHub Releases**](https://github.com/KyongSik-Yoon/soksak/releases/latest) (Android 7.0 / API 24 or newer).
   - **Auto-updates & instant code patches**: Soksak checks GitHub Releases in-app and works out of the box with [**Obtainium**](https://github.com/ImranR98/Obtainium). On Android 10+, pure Kotlin logic updates apply via a signed **dynamic code patch** on restart without reinstalling the full APK (with automatic crash rollback).
2. **Grant permissions** — Enable the Accessibility Service (for inserting text into any app) and Microphone permission during onboarding.
3. **Download a model** — Pick a speech model in **Settings → Models & language**. `Small ACFT (FUTO)` is the recommended default; Qualcomm NPU models appear automatically on supported Snapdragon chips.

## On-Device Speech Models

| Model | Badge | Engine | Size | Notes |
| --- | :---: | --- | :---: | --- |
| **Small ACFT (FUTO)** | `SA` | `whisper.cpp` (CPU) | ~264 MB | Default; fine-tuned for short audio contexts |
| **Cohere 2 Nano** | `CN` | `sherpa-onnx` (CPU) | ~274 MB | Fast CPU (~4× Small ACFT); strong Korean, noise robustness & zero silence hallucinations (14 languages) |
| **Large v3 Turbo ACFT q4_0** | `T` | `whisper.cpp` (CPU) | ~450 MB | Highest Whisper CPU accuracy, slower |
| **Medium (NPU)** | `MN` | `sherpa-onnx` + QNN | ~1.5 GB | Snapdragon 8 Elite Gen 5 (`SM8850`) |
| **Large v3 Turbo (NPU)** | `TN` | `sherpa-onnx` + QNN | ~1.6 GB | Snapdragon 8 Elite Gen 5 (`SM8850`) & Snapdragon 8 Elite (`SM8750`) |

Models are downloaded on demand from this repository's GitHub Releases when selected inside the app. Third-party model & runtime licenses are listed in **Settings → General → Open-source licenses**.

## Send to PC (`daemon/`)

Dictate on your phone and paste directly on your desktop — no relay server, no cloud, audio stays on your phone:

```bash
cd daemon
cargo build --release
soksak-daemon pair --qr   # prints PC address, pairing code, soksak://pair URI, and a terminal QR
soksak-daemon doctor      # checks Tailscale, config, port, display, commands, and service
```

Scan the QR code, open the `soksak://pair` link, or enter the printed PC address and pairing code in **Settings → Send to PC** (you can save multiple PC profiles and switch from the bubble menu). By default, `soksak-daemon` only accepts connections from your Tailscale interface and copies text to your clipboard (`wl-copy`, `xclip`, `pbcopy`, etc.), with optional direct paste/typing (`allow_type = true`) and PC Auto Enter (`allow_enter = true`) when explicitly enabled on the PC. See [`daemon/README.md`](daemon/README.md) for systemd, Wayland/Hyprland/X11/macOS presets, and configuration details.

## Build from Source

```bash
cd android
./gradlew :app:assembleRelease :app:testReleaseUnitTest
```

- Requires the **Android SDK** and **JDK 25** (compiled targeting Java 17).
- The `sherpa-onnx` QNN JNI (`libsherpa-onnx-jni.so`, `libvoxlock_qnn.so`) is built by CI's `sherpa-qnn` job; local Gradle builds run `whisper.cpp` CPU models without `sherpa-onnx` / NPU support.
- Pushing to `main` builds a signed release APK in CI and publishes it under `build-<run>` (retaining the latest 5 builds).

## License

MIT — see [LICENSE](LICENSE). Original copyright notices from OpenWispr contributors are preserved.  
Third-party notices (including `whisper.cpp`, `sherpa-onnx`, Silero VAD, and the Qualcomm QNN runtime) are bundled in [`android/app/src/main/assets/third_party_notices.txt`](android/app/src/main/assets/third_party_notices.txt).
