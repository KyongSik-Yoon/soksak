# soksak-daemon

속삭 앱에서 받아쓴 글을 이 컴퓨터의 클립보드나 포커스된 입력창으로 받는 작은 데몬입니다. 폰에서 말하고, 컴퓨터에서 바로 붙여넣거나 입력합니다.

- 폰이 컴퓨터로 **직접** 보냅니다. 중간 서버나 계정이 없습니다.
- 가는 것은 변환이 끝난 **글**뿐입니다. 소리는 폰을 떠나지 않습니다.
- 기본으로 **Tailscale** 주소(`100.64.0.0/10`, `fd7a:115c:a1e0::/48`)와 로컬 연결만 받습니다(Tailscale이 암호화). 여기에 연동 코드가 맞아야 클립보드에 씁니다.
- 의존 크레이트가 없습니다(Rust 표준 라이브러리만, 터미널 QR 출력까지 순수 Rust 구현).

## 설치 (Linux, Wayland)

`wl-clipboard`와 Tailscale이 있어야 하고, 폰에도 Tailscale이 켜져 있어야 합니다.

### 소스에서 빌드

```bash
cd daemon
cargo build --release
install -Dm755 target/release/soksak-daemon ~/.local/bin/soksak-daemon
install -Dm755 soksak-paste ~/.local/bin/soksak-paste   # Hyprland에서 "바로 입력"을 쓸 때
install -Dm644 soksak-daemon.service ~/.config/systemd/user/soksak-daemon.service
systemctl --user daemon-reload
systemctl --user enable --now soksak-daemon
```

### CI 릴리스 바이너리 아티팩트

`daemon/**` 변경 시 `.github/workflows/daemon.yml`이 `cargo fmt --check`, `shellcheck daemon/soksak-paste`, `cargo test`, `cargo clippy`를 검증한 뒤 `soksak-daemon-linux-x86_64` 아티팩트(`soksak-daemon`, `soksak-paste`, `SHA256SUMS`)를 빌드합니다. GitHub Actions 실행 페이지에서 아티팩트를 내려받아 체크섬 확인 후 `~/.local/bin/`에 설치할 수 있습니다.

방화벽을 쓰면 Tailscale 인터페이스에서 포트를 엽니다(`tailscale0` 전체를 이미 허용해 뒀다면 필요 없음). ufw 예:

```bash
sudo ufw allow in on tailscale0 to any port 48620 proto tcp
```

## 연동 (QR · 수동)

```bash
soksak-daemon pair        # PC 주소, 연동 코드, soksak://pair URI 출력
soksak-daemon pair --qr   # 위 정보 + 터미널 UTF-8 QR 코드 출력
```

- **QR / 딥링크 연동**: `soksak-daemon pair --qr`로 뜬 QR 코드를 폰 카메라로 찍거나 출력된 `soksak://pair?host=...&code=...` 링크를 열면 속삭 앱의 **설정 → PC로 보내기**에 주소와 코드가 바로 채워집니다(클립보드로 복사한 뒤 앱의 "연동 링크 붙여넣기"로도 가능).
- **수동 입력**: 출력된 **PC 주소**와 **연동 코드**를 속삭의 **설정 → PC로 보내기**에 입력하고 "시험"을 누릅니다. 여러 대의 PC를 쓰는 경우 앱에서 **저장된 PC** 프로필로 저장해 두고 버블 메뉴에서 원탭 전환할 수 있습니다.

그다음 "받아쓴 글 보낼 곳"을 고릅니다(버블을 길게 누르거나 위로 밀어 나오는 메뉴에서도 바꿉니다).

- **이 폰만**: 보내지 않음(기본)
- **폰과 PC**: 폰 입력창에 넣고 컴퓨터 클립보드에도 복사
- **PC만**: 컴퓨터로만. 컴퓨터에 닿지 않으면 폰에 입력

코드를 새로 발급하려면 `soksak-daemon pair --new`(또는 `soksak-daemon pair --new --qr`)를 실행합니다. 실행 중인 데몬은 `code`와 `config` 파일의 수정 시각(mtime)을 주기적으로 감시해 **서비스 재시작 없이 자동 리로드**합니다(단, `port` 변경은 소켓 재바인딩이 필요하므로 `systemctl --user restart soksak-daemon` 실행).

## 설정

`~/.config/soksak-daemon/config` (없어도 기본값으로 동작):

```ini
port = 48620
# 폰이 "바로 입력"을 요청하면 포커스된 창에 타이핑까지 할지. 아래 "바로 입력" 참고
allow_type = false
# 글을 표준 입력으로 받는 클립보드 명령
copy_cmd = wl-copy
# 바로 입력 명령(글은 표준 입력). Hyprland면 $HOME/.local/bin/soksak-paste 권장
type_cmd = wtype -
# 폰이 "PC 자동 엔터"를 요청할 때 타이핑 직후 Enter를 누를지(기본 끔, opt-in)
allow_enter = false
# Enter 키 전송 명령
enter_cmd = wtype -k Return
# allow_enter = true일 때 Enter를 허용할 창 클래스 목록(쉼표 구분, 비우면 전체 허용)
# Hyprland 활성 창 클래스를 대소문자 무시해 비교합니다.
# enter_allow_classes = Alacritty, kitty, com.mitchellh.ghostty, chromium
# true면 Tailscale 밖의 LAN 연결도 받습니다(그 경우 글이 암호화 없이 전송됨).
allow_lan = false
```

`config`와 `code`는 저장 즉시 실행 중인 데몬이 자동 반영합니다(`port` 변경만 서비스 재시작 필요).

### 바로 입력 (`allow_type`) & PC 자동 엔터 (`allow_enter`)

글은 언제나 클립보드에 들어갑니다. 앱에서 **PC에서 → 바로 입력**을 고르면(설정 또는 버블 메뉴) 포커스된 창에 타이핑까지 요청하는데, 이 컴퓨터가 `allow_type = true`로 허용했을 때만 실제로 입력합니다. 허용하지 않았으면 클립보드에만 넣고(`OK clipboard`), 폰의 버블에 "PC clip"이 뜹니다.

앱에서 **PC 자동 엔터**를 켜면 요청 헤더에 `enter` 플래그가 함께 전달되며, 이 컴퓨터가 `allow_type = true` **및** `allow_enter = true`를 모두 허용하고(설정한 경우) 활성 창 클래스가 `enter_allow_classes`에 속할 때만 `enter_cmd`를 실행합니다. 거부되면 타이핑만 수행하고 `OK typed`로 응답합니다.

**Hyprland라면 절대 경로로 `type_cmd = $HOME/.local/bin/soksak-paste`를 쓰세요.**
- systemd 사용자 서비스의 기본 `PATH`에는 `~/.local/bin`이 없는 경우가 많으므로 `$HOME/.local/bin/soksak-paste`처럼 절대 경로로 지정해야 안정적으로 실행됩니다.
- 한글 입력기(kime, fcitx5 등)가 떠 있으면 `wtype`이 만든 가상 키 배열이 무시되고 글자마다 같은 자리의 US 키로 찍혀, 말한 글 대신 `1234567890-=qwer…`가 나옵니다.
- `soksak-paste`는 이미 클립보드에 들어간 글을 붙여넣기 단축키로 넣습니다(터미널이면 `Ctrl+Shift+V`, 그 밖은 `Ctrl+V`). 터미널 판별은 Omarchy의 `terminal` 태그뿐 아니라 일반 Hyprland 터미널 클래스(`Alacritty`, `kitty`, `ghostty`, `foot`, `footclient`, `wezterm`, `konsole`, `gnome-terminal`, `tilix`, `xterm`, `st`, `urxvt` 등)도 자동으로 인식합니다.

`allow_type`과 `allow_enter`의 허용 여부를 컴퓨터 쪽 설정에만 둔 이유: 포커스된 창이 터미널이면 받은 글이 명령으로 실행될 수 있어서, 연동 코드를 아는 기기가 요청만으로 켤 수 없게 했습니다.

## 플랫폼별 설정 프리셋

`~/.config/soksak-daemon/config`에서 OS·디스플레이 환경에 맞게 `copy_cmd` / `type_cmd` / `enter_cmd`를 지정하세요.

### Hyprland (Wayland + 한글 입력기 권장)

```ini
copy_cmd = wl-copy
allow_type = true
type_cmd = $HOME/.local/bin/soksak-paste
# PC 자동 엔터를 쓸 때만 true로 변경
allow_enter = false
enter_cmd = hyprctl dispatch "hl.dsp.send_key_state({ mods = \"\", key = \"Return\", state = \"down\" })" && sleep 0.05 && hyprctl dispatch "hl.dsp.send_key_state({ mods = \"\", key = \"Return\", state = \"up\" })"
```

### GNOME / KDE (Wayland)

GNOME·KDE Wayland는 `wtype`의 virtual-keyboard 프로토콜을 지원하지 않으므로 `wl-copy`와 함께 `ydotool` 또는 `dotool`을 사용합니다(`ydotoold` 권한 또는 `uinput` 그룹 필요).

```ini
copy_cmd = wl-copy
allow_type = true
# ydotool 예: Ctrl+V 붙여넣기 (키코드 29=LeftCtrl, 47=V)
type_cmd = cat >/dev/null && sleep 0.1 && ydotool key 29:1 47:1 47:0 29:0
# 또는 dotool 예:
# type_cmd = cat >/dev/null && sleep 0.1 && printf 'key ctrl+v\n' | dotool
allow_enter = false
enter_cmd = ydotool key 28:1 28:0
```

### X11 (Linux)

`xclip`과 `xdotool` 설치 필요:

```ini
copy_cmd = xclip -selection clipboard
allow_type = true
type_cmd = cat >/dev/null && sleep 0.1 && xdotool key --clearmodifiers ctrl+v
allow_enter = false
enter_cmd = xdotool key --clearmodifiers Return
```

### macOS

`pbcopy`와 AppleScript(`osascript`, 시스템 설정 → 개인정보 보호 및 보안 → 손쉬운 사용 권한 필요):

```ini
copy_cmd = pbcopy
allow_type = true
type_cmd = cat >/dev/null && sleep 0.1 && osascript -e 'tell application "System Events" to keystroke "v" using command down'
allow_enter = false
enter_cmd = osascript -e 'tell application "System Events" to key code 36'
```

### Windows

현재 `soksak-daemon`은 Unix 셸(`sh -c`)과 `/dev/urandom`을 사용하므로 Windows에서는 **WSL2** 환경에서 실행하고 `clip.exe`로 Windows 클립보드에 전달하는 구성을 권장합니다(Windows 네이티브 바이너리·`allow_type` 직접 입력은 미지원):

```ini
# WSL2 내부 ~/.config/soksak-daemon/config (UTF-8 한글은 UTF-16LE 변환 권장)
copy_cmd = iconv -f UTF-8 -t UTF-16LE | clip.exe
allow_type = false
```

## 보안 및 하드닝

- **인증·권한**: 설정 디렉터리(`~/.config/soksak-daemon`)는 `0700`, 연동 코드 파일(`code`)은 `0600` 권한으로 원자적 교체(`tmp -> rename`)하며, 코드 검증은 고정 시간 비교(`std::hint::black_box`)를 사용합니다.
- **레이트 리밋·동시성**: 동시 TCP 연결은 최대 `16`개(`ERR busy`), 잘못된 연동 코드 시도는 피어별·전역 지수 백오프로 차단(`ERR rate limited`)합니다. 클립보드/타이핑/엔터 실행은 `Mutex`로 직렬화하고, 자식 프로세스는 5초 타임아웃으로 강제 종료합니다.
- **정보 비노출**: 오류 응답은 로컬 명령 경로를 노출하지 않고 고정 토큰(`ERR copy`, `ERR type`, `ERR enter`)만 반환합니다. 로그(`journalctl --user -u soksak-daemon`)에는 보낸 기기 주소와 글자 수만 남고 글 내용은 남지 않습니다.
- **systemd 하드닝**: 제공되는 `soksak-daemon.service`는 `NoNewPrivileges=yes`, `PrivateTmp=yes`, `RestrictSUIDSGID=yes`, `LockPersonality=yes`, `MemoryMax=64M`, `TasksMax=32`, 재시작 버스트 제한을 기본 적용합니다.

## 진단 및 시험

환경 상태를 한 번에 점검하려면 `doctor`를 실행합니다(Tailscale IP, `config` 구문·정책, 포트 리스닝, `WAYLAND_DISPLAY`/`DISPLAY`, `copy_cmd`/`type_cmd`/`enter_cmd` 실행 파일 존재 여부, `code` 파일 `0600` 권한, `systemd --user` 서비스 상태 일괄 확인):

```bash
soksak-daemon doctor
```

단위·통합 테스트 및 수동 전송 시험:

```bash
cargo test
soksak-daemon send 127.0.0.1:48620 "시험"
soksak-daemon send --type --enter 127.0.0.1:48620 "시험"
soksak-daemon send --code ABCDE-FGHJK 100.64.0.10:48620 "다른 PC로 시험"
```

프로토콜 명세는 `daemon/src/lib.rs` 맨 위, 앱 쪽 구현은 `android/app/src/main/java/com/voicerewriter/PcLink.kt`입니다.
