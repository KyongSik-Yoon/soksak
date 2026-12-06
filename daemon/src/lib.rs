//! Soksak PC link: the phone sends a finished dictation, this puts it on the clipboard.
//!
//! Wire format, one request per connection (the Android side is `PcLink.kt`):
//!
//! ```text
//! SOKSAK/1 <pairing code> <byte length>[ type][ enter]\n
//! <that many bytes of UTF-8 text>
//! ```
//!
//! answered with `OK\n`, `OK clipboard\n`, `OK typed\n` or `ERR <reason>\n`. The text always
//! goes on the clipboard. With `type` the phone also asks for it to be typed into the focused
//! window, which happens only if this computer's config has `allow_type = true`; otherwise the
//! answer is `OK clipboard`, so the phone can say the text is waiting to be pasted. With `enter`
//! alongside `type`, the daemon presses Enter after typing only when `allow_enter = true` and the
//! active window class matches `enter_allow_classes` (if set); otherwise it only types and answers
//! `OK typed`. A length of 0 is a connection test: the code is checked, nothing is copied, and the
//! answer is the one a real request would get.
//!
//! There is no encryption here. The daemon only answers peers on the Tailscale network (which
//! is WireGuard) unless `allow_lan` is set, and the pairing code keeps other devices on that
//! network from writing to the clipboard.

pub mod qr;

use std::collections::HashMap;
use std::fs;
use std::io::{self, Read, Write};
use std::net::{IpAddr, Ipv4Addr, Shutdown, SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::thread;
use std::time::{Duration, Instant, SystemTime};

pub const DEFAULT_PORT: u16 = 48620;
pub const PROTOCOL: &str = "SOKSAK/1";
/// A long dictation is a few KB; this only stops a peer from making us buffer without limit.
pub const MAX_TEXT_BYTES: usize = 256 * 1024;
/// 동시 처리 가능한 최대 TCP 연결 수. 초과 시 즉시 `ERR busy\n`으로 거절한다.
pub const MAX_CONNECTIONS: usize = 16;

pub const OK: &str = "OK";
/// The phone asked for typing and this computer doesn't allow it: copied, waiting to be pasted.
pub const OK_CLIPBOARD: &str = "OK clipboard";
/// The phone asked for Enter after typing, but this computer did not allow Enter: typed only.
pub const OK_TYPED: &str = "OK typed";

const MAX_HEADER_BYTES: usize = 128;
const IO_TIMEOUT: Duration = Duration::from_secs(5);
const CMD_TIMEOUT: Duration = Duration::from_secs(5);
const HYPRCTL_TIMEOUT: Duration = Duration::from_secs(2);
const CMD_POLL_INTERVAL: Duration = Duration::from_millis(20);
const ENTER_DELAY: Duration = Duration::from_millis(50);
const RELOAD_INTERVAL: Duration = Duration::from_secs(1);
const BUSY_WRITE_TIMEOUT: Duration = Duration::from_millis(200);
const DRAIN_TIMEOUT: Duration = Duration::from_secs(1);
const MAX_HYPRCTL_STDOUT_BYTES: u64 = 64 * 1024;

/// No 0/O or 1/I/L: the code is read off a terminal and typed on a phone.
const CODE_ALPHABET: &[u8] = b"ABCDEFGHJKMNPQRSTUVWXYZ23456789";
const CODE_LEN: usize = 10;

static TMP_SEQ: AtomicU64 = AtomicU64::new(0);

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Config {
    pub port: u16,
    /// Let the phone ask for the text to be typed into the focused window. Off by default:
    /// typing into a terminal runs what was said, so that is this computer's call, not the
    /// phone's.
    pub allow_type: bool,
    /// Run through `sh -c` with the text on stdin.
    pub copy_cmd: String,
    pub type_cmd: String,
    /// Answer peers outside Tailscale too. Off: the text would cross the LAN unencrypted.
    pub allow_lan: bool,
    /// 타이핑 직후 Enter 키 전송 허용 여부(기본 비활성, opt-in).
    pub allow_enter: bool,
    /// Enter 전송에 사용할 셸 명령(기본 `wtype -k Return`).
    pub enter_cmd: String,
    /// Enter 허용 창 클래스 목록(비어 있으면 전체 허용, 지정 시 Hyprland 활성 창 클래스 일치 시만 허용).
    pub enter_allow_classes: Vec<String>,
}

impl Default for Config {
    fn default() -> Self {
        Config {
            port: DEFAULT_PORT,
            allow_type: false,
            copy_cmd: "wl-copy".into(),
            type_cmd: "wtype -".into(),
            allow_lan: false,
            allow_enter: false,
            enter_cmd: "wtype -k Return".into(),
            enter_allow_classes: Vec::new(),
        }
    }
}

impl Config {
    /// `key = value` lines; `#` starts a comment. Unknown keys are errors so a typo is noticed.
    pub fn parse(text: &str) -> Result<Config, String> {
        let mut c = Config::default();
        for (n, line) in text.lines().enumerate() {
            let line = line.trim();
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            let (key, value) = line
                .split_once('=')
                .ok_or_else(|| format!("line {}: expected key = value", n + 1))?;
            let (key, value) = (key.trim(), value.trim());
            match key {
                "port" => {
                    c.port = value
                        .parse()
                        .map_err(|_| format!("line {}: bad port", n + 1))?;
                }
                "allow_type" => {
                    c.allow_type = flag(value)
                        .ok_or_else(|| format!("line {}: allow_type is true or false", n + 1))?;
                }
                "copy_cmd" => c.copy_cmd = value.into(),
                "type_cmd" => c.type_cmd = value.into(),
                "allow_lan" => {
                    c.allow_lan = flag(value)
                        .ok_or_else(|| format!("line {}: allow_lan is true or false", n + 1))?;
                }
                "allow_enter" => {
                    c.allow_enter = flag(value)
                        .ok_or_else(|| format!("line {}: allow_enter is true or false", n + 1))?;
                }
                "enter_cmd" => c.enter_cmd = value.into(),
                "enter_allow_classes" => {
                    c.enter_allow_classes = value
                        .split(',')
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                        .map(String::from)
                        .collect();
                }
                _ => return Err(format!("line {}: unknown key {key}", n + 1)),
            }
        }
        c.validate()?;
        Ok(c)
    }

    /// 설정 값의 필수 불변 조건(유효 포트, 비어 있지 않은 실행 명령)을 검증한다.
    pub fn validate(&self) -> Result<(), String> {
        if self.port == 0 {
            return Err("port must be between 1 and 65535".into());
        }
        if self.copy_cmd.trim().is_empty() {
            return Err("copy_cmd must not be empty".into());
        }
        if self.type_cmd.trim().is_empty() {
            return Err("type_cmd must not be empty".into());
        }
        if self.enter_cmd.trim().is_empty() {
            return Err("enter_cmd must not be empty".into());
        }
        Ok(())
    }

    pub fn load(dir: &Path) -> Result<Config, String> {
        match fs::read_to_string(dir.join("config")) {
            Ok(text) => Config::parse(&text),
            Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(Config::default()),
            Err(e) => Err(format!("config: {e}")),
        }
    }
}

fn flag(value: &str) -> Option<bool> {
    match value {
        "true" => Some(true),
        "false" => Some(false),
        _ => None,
    }
}

/// `$SOKSAK_DAEMON_DIR`, else `$XDG_CONFIG_HOME/soksak-daemon`, else `~/.config/soksak-daemon`.
pub fn config_dir() -> PathBuf {
    if let Some(d) = std::env::var_os("SOKSAK_DAEMON_DIR") {
        return PathBuf::from(d);
    }
    let base = std::env::var_os("XDG_CONFIG_HOME")
        .map(PathBuf::from)
        .unwrap_or_else(|| {
            PathBuf::from(std::env::var_os("HOME").unwrap_or_default()).join(".config")
        });
    base.join("soksak-daemon")
}

/// Upper-case letters and digits only, so `abcd-efgh 23` and `ABCDEFGH23` are the same code.
pub fn normalize_code(code: &str) -> String {
    code.chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .map(|c| c.to_ascii_uppercase())
        .collect()
}

/// `ABCDE-FGHJK`, as shown to the user.
pub fn display_code(code: &str) -> String {
    let (a, b) = code.split_at(code.len() / 2);
    format!("{a}-{b}")
}

fn new_code() -> io::Result<String> {
    let mut out = String::new();
    let mut urandom = fs::File::open("/dev/urandom")?;
    let mut byte = [0u8; 1];
    // Rejection sampling: a plain modulo would favour the first letters of the alphabet.
    let limit = 256 - 256 % CODE_ALPHABET.len();
    while out.len() < CODE_LEN {
        urandom.read_exact(&mut byte)?;
        if (byte[0] as usize) < limit {
            out.push(CODE_ALPHABET[byte[0] as usize % CODE_ALPHABET.len()] as char);
        }
    }
    Ok(out)
}

/// 설정 디렉터리를 생성하고 Unix에서는 소유자 전용(`0700`) 권한을 적용한다.
fn ensure_config_dir(dir: &Path) -> io::Result<()> {
    fs::create_dir_all(dir)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(dir, fs::Permissions::from_mode(0o700))?;
    }
    Ok(())
}

/// 임시 파일(`0600`)에 기록 후 `fs::rename()`으로 `dir/code`를 원자적으로 교체한다.
fn write_code_atomic(dir: &Path, code: &str) -> io::Result<()> {
    ensure_config_dir(dir)?;
    let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    let tmp_path = dir.join(format!(".code.tmp.{}.{seq}", std::process::id()));
    let mut opts = fs::OpenOptions::new();
    opts.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    let write_res = (|| -> io::Result<()> {
        let mut file = opts.open(&tmp_path)?;
        file.write_all(format!("{code}\n").as_bytes())?;
        file.sync_all()?;
        Ok(())
    })();
    if let Err(e) = write_res {
        let _ = fs::remove_file(&tmp_path);
        return Err(e);
    }
    if let Err(e) = fs::rename(&tmp_path, dir.join("code")) {
        let _ = fs::remove_file(&tmp_path);
        return Err(e);
    }
    Ok(())
}

/// The pairing code in `dir/code`, made on first use and readable only by this user.
pub fn load_or_create_code(dir: &Path) -> io::Result<String> {
    let path = dir.join("code");
    if let Ok(existing) = fs::read_to_string(&path) {
        let code = normalize_code(&existing);
        if !code.is_empty() {
            return Ok(code);
        }
    }
    let code = new_code()?;
    write_code_atomic(dir, &code)?;
    Ok(code)
}

/// Replace the pairing code (`soksak-daemon pair --new`): every paired phone must re-enter it.
pub fn reset_code(dir: &Path) -> io::Result<String> {
    let code = new_code()?;
    write_code_atomic(dir, &code)?;
    Ok(code)
}

/// 모든 바이트를 끝까지 비교하고 `black_box`로 최적화 단락을 막는 고정 시간 비교.
pub fn same_code(a: &str, b: &str) -> bool {
    let (a, b) = (a.as_bytes(), b.as_bytes());
    let mut diff = std::hint::black_box(a.len() ^ b.len());
    for i in 0..a.len().max(b.len()) {
        let ab = *a.get(i).unwrap_or(&0);
        let bb = *b.get(i).unwrap_or(&0);
        diff |= std::hint::black_box(usize::from(ab ^ bb));
    }
    std::hint::black_box(diff) == 0
}

/// This machine and the Tailscale ranges (100.64.0.0/10, fd7a:115c:a1e0::/48).
pub fn peer_allowed(ip: IpAddr, allow_lan: bool) -> bool {
    if allow_lan || ip.is_loopback() {
        return true;
    }
    match ip {
        IpAddr::V4(v4) => tailscale_v4(v4),
        IpAddr::V6(v6) => match v6.to_ipv4_mapped() {
            Some(v4) => v4.is_loopback() || tailscale_v4(v4),
            None => {
                let s = v6.segments();
                s[0] == 0xfd7a && s[1] == 0x115c && s[2] == 0xa1e0
            }
        },
    }
}

fn tailscale_v4(ip: Ipv4Addr) -> bool {
    let o = ip.octets();
    o[0] == 100 && (o[1] & 0xc0) == 64
}

#[derive(Debug, PartialEq, Eq)]
pub struct Header {
    pub code: String,
    pub len: usize,
    /// The phone asked for the text to be typed, not only copied.
    pub type_text: bool,
    /// The phone asked for Enter to be pressed after typing.
    pub enter: bool,
}

/// Parses `SOKSAK/1 <code> <len>[ type][ enter]` (without the newline).
pub fn parse_header(line: &str) -> Result<Header, &'static str> {
    let mut parts = line.trim_end_matches('\r').split(' ');
    if parts.next() != Some(PROTOCOL) {
        return Err("protocol");
    }
    let code = parts.next().ok_or("header")?;
    let len: usize = parts
        .next()
        .ok_or("header")?
        .parse()
        .map_err(|_| "header")?;
    let (type_text, enter) = match (parts.next(), parts.next()) {
        (None, None) => (false, false),
        (Some("type"), None) => (true, false),
        (Some("type"), Some("enter")) => (true, true),
        (Some("enter"), None) => (false, true),
        _ => return Err("header"),
    };
    if parts.next().is_some() {
        return Err("header");
    }
    if len > MAX_TEXT_BYTES {
        return Err("too long");
    }
    Ok(Header {
        code: normalize_code(code),
        len,
        type_text,
        enter,
    })
}

pub fn request(code: &str, text: &str, type_text: bool) -> Vec<u8> {
    request_with_enter(code, text, type_text, false)
}

pub fn request_with_enter(code: &str, text: &str, type_text: bool, enter: bool) -> Vec<u8> {
    let ask = match (type_text, enter) {
        (true, true) => " type enter",
        (true, false) => " type",
        (false, true) => " enter",
        (false, false) => "",
    };
    let mut out = format!("{PROTOCOL} {} {}{ask}\n", normalize_code(code), text.len()).into_bytes();
    out.extend_from_slice(text.as_bytes());
    out
}

/// 자식 명령 실행 오류 유형(타임아웃과 일반 실행 실패 분리).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum FeedError {
    Timeout(String),
    Failed(String),
}

impl FeedError {
    pub fn detail(&self) -> &str {
        match self {
            FeedError::Timeout(s) | FeedError::Failed(s) => s,
        }
    }
}

/// 타임아웃·오류 시 자식 셸과 그 손자 프로세스 그룹 전체를 강제 종료한다.
/// 정상 종료한 `wl-copy` 등의 백그라운드 클립보드 홀더에는 호출하지 않는다.
fn kill_child_group(child: &mut std::process::Child) {
    #[cfg(unix)]
    {
        extern "C" {
            fn kill(pid: i32, sig: i32) -> i32;
        }
        const SIGKILL: i32 = 9;
        let pid = child.id();
        if pid > 0 && pid <= i32::MAX as u32 {
            // process_group(0)으로 분리된 프로세스 그룹 전체(-pgid)에 SIGKILL 전송
            unsafe {
                kill(-(pid as i32), SIGKILL);
            }
        }
    }
    let _ = child.kill();
    let _ = child.wait();
}

/// Runs `cmd` through the shell with `text` on stdin, enforcing `timeout` via `try_wait` polling.
/// Output is discarded rather than piped: `wl-copy` leaves a child holding the selection, and a
/// pipe it inherited would never close.
pub fn feed_with_timeout(cmd: &str, text: &str, timeout: Duration) -> Result<(), FeedError> {
    let mut command = Command::new("sh");
    command
        .arg("-c")
        .arg(cmd)
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    #[cfg(unix)]
    {
        use std::os::unix::process::CommandExt;
        command.process_group(0);
    }

    let mut child = command
        .spawn()
        .map_err(|e| FeedError::Failed(format!("{cmd}: {e}")))?;

    let stdin = child.stdin.take().expect("piped stdin");
    let writer = if text.is_empty() {
        drop(stdin);
        None
    } else {
        let bytes = text.as_bytes().to_vec();
        match thread::Builder::new()
            .name("soksak-stdin".into())
            .spawn(move || -> io::Result<()> {
                let mut stdin = stdin;
                stdin.write_all(&bytes)
            }) {
            Ok(handle) => Some(handle),
            Err(e) => {
                kill_child_group(&mut child);
                return Err(FeedError::Failed(format!("{cmd}: stdin thread: {e}")));
            }
        }
    };

    let deadline = Instant::now() + timeout;
    let status = loop {
        match child.try_wait() {
            Ok(Some(status)) => break status,
            Ok(None) => {
                let now = Instant::now();
                if now >= deadline {
                    kill_child_group(&mut child);
                    if let Some(handle) = writer {
                        let _ = handle.join();
                    }
                    return Err(FeedError::Timeout(format!(
                        "{cmd}: timed out after {}ms",
                        timeout.as_millis()
                    )));
                }
                let sleep_for = CMD_POLL_INTERVAL.min(deadline.saturating_duration_since(now));
                thread::sleep(sleep_for);
            }
            Err(e) => {
                kill_child_group(&mut child);
                if let Some(handle) = writer {
                    let _ = handle.join();
                }
                return Err(FeedError::Failed(format!("{cmd}: {e}")));
            }
        }
    };

    if let Some(handle) = writer {
        match handle.join() {
            Ok(Ok(())) => {}
            // 명령이 stdin을 끝까지 읽지 않고 정상 종료(status.success())한 경우 BrokenPipe는 정상이다.
            Ok(Err(e)) if e.kind() == io::ErrorKind::BrokenPipe && status.success() => {}
            Ok(Err(e)) => return Err(FeedError::Failed(format!("{cmd}: {e}"))),
            Err(_) => return Err(FeedError::Failed(format!("{cmd}: stdin writer panicked"))),
        }
    }

    if status.success() {
        Ok(())
    } else {
        Err(FeedError::Failed(format!("{cmd}: {status}")))
    }
}

/// Runs `cmd` through the shell with `text` on stdin using the default command timeout.
pub fn feed(cmd: &str, text: &str) -> Result<(), String> {
    feed_with_timeout(cmd, text, CMD_TIMEOUT).map_err(|e| e.detail().to_string())
}

/// `hyprctl activewindow -j` JSON 출력에서 `"class"` 문자열 값을 추출한다.
pub fn parse_hyprctl_class(json: &str) -> Option<String> {
    let bytes = json.as_bytes();
    let needle = b"\"class\"";
    let mut i = 0;
    while i + needle.len() <= bytes.len() {
        if &bytes[i..i + needle.len()] == needle {
            let mut j = i + needle.len();
            while j < bytes.len() && bytes[j].is_ascii_whitespace() {
                j += 1;
            }
            if j < bytes.len() && bytes[j] == b':' {
                j += 1;
                while j < bytes.len() && bytes[j].is_ascii_whitespace() {
                    j += 1;
                }
                if j < bytes.len() && bytes[j] == b'"' {
                    j += 1;
                    let mut out = String::new();
                    let rest = &json[j..];
                    let mut chars = rest.chars();
                    while let Some(ch) = chars.next() {
                        match ch {
                            '"' => return (!out.is_empty()).then_some(out),
                            '\\' => {
                                if let Some(esc) = chars.next() {
                                    out.push(esc);
                                }
                            }
                            _ => out.push(ch),
                        }
                    }
                    return None;
                }
            }
        }
        i += 1;
    }
    None
}

fn active_window_class() -> Option<String> {
    let mut command = Command::new("hyprctl");
    command
        .args(["activewindow", "-j"])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null());
    #[cfg(unix)]
    {
        use std::os::unix::process::CommandExt;
        command.process_group(0);
    }

    let mut child = command.spawn().ok()?;
    let mut stdout_pipe = child.stdout.take()?;
    let deadline = Instant::now() + HYPRCTL_TIMEOUT;
    let status = loop {
        match child.try_wait() {
            Ok(Some(status)) => break status,
            Ok(None) => {
                let now = Instant::now();
                if now >= deadline {
                    kill_child_group(&mut child);
                    return None;
                }
                let sleep_for = CMD_POLL_INTERVAL.min(deadline.saturating_duration_since(now));
                thread::sleep(sleep_for);
            }
            Err(_) => {
                kill_child_group(&mut child);
                return None;
            }
        }
    };
    if !status.success() {
        return None;
    }
    let mut buf = Vec::new();
    let _ = (&mut stdout_pipe)
        .take(MAX_HYPRCTL_STDOUT_BYTES)
        .read_to_end(&mut buf);
    let stdout = String::from_utf8(buf).ok()?;
    parse_hyprctl_class(&stdout)
}

fn enter_class_allowed(allow_classes: &[String], current_class: Option<&str>) -> bool {
    if allow_classes.is_empty() {
        return true;
    }
    current_class.is_some_and(|cur| {
        allow_classes
            .iter()
            .any(|allowed| allowed.eq_ignore_ascii_case(cur))
    })
}

/// 피어별·전역 연속 인증 실패 지수 백오프(1s → 2s → 4s → 8s → 최대 16s).
#[derive(Debug, Default)]
struct RateLimiter {
    peers: HashMap<IpAddr, (u32, Instant)>,
    global: Option<(u32, Instant)>,
}

impl RateLimiter {
    fn backoff(failures: u32) -> Duration {
        if failures == 0 {
            Duration::ZERO
        } else {
            Duration::from_secs(1u64 << (failures - 1).min(4))
        }
    }

    fn is_limited(&self, ip: IpAddr, now: Instant) -> bool {
        if let Some(&(n, last)) = self.peers.get(&ip) {
            if now.saturating_duration_since(last) < Self::backoff(n) {
                return true;
            }
        }
        if let Some((n, last)) = self.global {
            if now.saturating_duration_since(last) < Self::backoff(n) {
                return true;
            }
        }
        false
    }

    fn record_failure(&mut self, ip: IpAddr, now: Instant) {
        if self.peers.len() >= 1024 {
            self.peers.retain(|_, &mut (_, last)| {
                now.saturating_duration_since(last) < Duration::from_secs(300)
            });
        }
        let entry = self.peers.entry(ip).or_insert((0, now));
        entry.0 = entry.0.saturating_add(1);
        entry.1 = now;

        let g_failures = self.global.map_or(0, |(n, _)| n).saturating_add(1);
        self.global = Some((g_failures, now));
    }

    fn record_success(&mut self, ip: IpAddr) {
        self.peers.remove(&ip);
        self.global = None;
    }
}

struct RequestError {
    /// 클라이언트로 전달되는 고정 에러 토큰(로컬 경로·명령 인자 절대 포함 불가).
    client_token: &'static str,
    /// 데몬 stderr 로그 전용 상세 원인.
    log_detail: String,
}

impl RequestError {
    fn token(token: &'static str) -> Self {
        RequestError {
            client_token: token,
            log_detail: token.to_string(),
        }
    }

    fn from_feed(action_token: &'static str, err: FeedError) -> Self {
        match err {
            FeedError::Timeout(detail) => RequestError {
                client_token: "timeout",
                log_detail: format!("{action_token}: {detail}"),
            },
            FeedError::Failed(detail) => RequestError {
                client_token: action_token,
                log_detail: detail,
            },
        }
    }
}

fn remaining_timeout(deadline: Instant) -> Result<Duration, &'static str> {
    let now = Instant::now();
    if now >= deadline {
        return Err("timeout");
    }
    Ok(deadline.saturating_duration_since(now))
}

/// 헤더 1줄과 같은 패킷에 함께 읽힌 본문 앞부분을 버퍼링으로 한 번에 분리한다.
fn read_header(
    stream: &mut TcpStream,
    deadline: Instant,
) -> Result<(String, Vec<u8>), &'static str> {
    let mut buf = Vec::with_capacity(MAX_HEADER_BYTES + 1);
    let mut chunk = [0u8; MAX_HEADER_BYTES + 16];
    loop {
        let rem = remaining_timeout(deadline)?;
        let _ = stream.set_read_timeout(Some(rem));
        match stream.read(&mut chunk) {
            Ok(0) => return Err("header"),
            Ok(n) => {
                let slice = &chunk[..n];
                if let Some(pos) = slice.iter().position(|&b| b == b'\n') {
                    if buf.len() + pos > MAX_HEADER_BYTES {
                        return Err("header");
                    }
                    buf.extend_from_slice(&slice[..pos]);
                    let leftover = slice[pos + 1..].to_vec();
                    let line = String::from_utf8(buf).map_err(|_| "header")?;
                    return Ok((line, leftover));
                }
                if buf.len() + n > MAX_HEADER_BYTES {
                    return Err("header");
                }
                buf.extend_from_slice(slice);
            }
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(e)
                if matches!(
                    e.kind(),
                    io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut
                ) =>
            {
                return Err("timeout");
            }
            Err(_) => return Err("header"),
        }
    }
}

/// 거절된 요청의 잔여 본문을 총 바이트·총 시간 상한 내에서 비운다(슬로우로리스 방지).
fn drain_bounded(stream: &mut TcpStream, max_bytes: usize, max_duration: Duration) {
    let deadline = Instant::now() + max_duration;
    let mut buf = [0u8; 4096];
    let mut drained = 0usize;
    while drained < max_bytes {
        let now = Instant::now();
        if now >= deadline {
            break;
        }
        let rem = deadline.saturating_duration_since(now);
        let _ = stream.set_read_timeout(Some(rem));
        let want = (max_bytes - drained).min(buf.len());
        match stream.read(&mut buf[..want]) {
            Ok(0) => break,
            Ok(n) => drained += n,
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(_) => break,
        }
    }
}

fn read_exact_deadline(
    stream: &mut TcpStream,
    buf: &mut [u8],
    deadline: Instant,
) -> Result<(), &'static str> {
    let mut offset = 0;
    while offset < buf.len() {
        let rem = remaining_timeout(deadline)?;
        let _ = stream.set_read_timeout(Some(rem));
        match stream.read(&mut buf[offset..]) {
            Ok(0) => return Err("body"),
            Ok(n) => offset += n,
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(e)
                if matches!(
                    e.kind(),
                    io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut
                ) =>
            {
                return Err("timeout");
            }
            Err(_) => return Err("body"),
        }
    }
    Ok(())
}

struct LiveConfig {
    code: String,
    config: Config,
}

struct ServerState {
    live: Arc<RwLock<LiveConfig>>,
    active_conns: Arc<AtomicUsize>,
    max_conns: usize,
    action_lock: Arc<Mutex<()>>,
    rate_limiter: Arc<Mutex<RateLimiter>>,
}

struct ConnGuard(Arc<AtomicUsize>);

impl Drop for ConnGuard {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::AcqRel);
    }
}

fn try_acquire_conn(counter: &Arc<AtomicUsize>, max: usize) -> Option<ConnGuard> {
    counter
        .try_update(Ordering::AcqRel, Ordering::Acquire, |cur| {
            (cur < max).then_some(cur + 1)
        })
        .ok()
        .map(|_| ConnGuard(Arc::clone(counter)))
}

/// One request. Returns what to log (never the text itself) and the reply.
fn handle(
    stream: &mut TcpStream,
    peer_ip: IpAddr,
    state: &ServerState,
    deadline: Instant,
) -> Result<(String, &'static str), RequestError> {
    let (line, leftover) = read_header(stream, deadline).map_err(RequestError::token)?;
    let header = parse_header(&line).map_err(RequestError::token)?;

    // 코드 검증 전 레이트 리밋 확인
    {
        let limiter = state.rate_limiter.lock().unwrap_or_else(|e| e.into_inner());
        if limiter.is_limited(peer_ip, Instant::now()) {
            return Err(RequestError::token("rate_limit"));
        }
    }

    let (code, config) = {
        let guard = state.live.read().unwrap_or_else(|e| e.into_inner());
        (guard.code.clone(), guard.config.clone())
    };

    if !same_code(&header.code, &code) {
        let mut limiter = state.rate_limiter.lock().unwrap_or_else(|e| e.into_inner());
        limiter.record_failure(peer_ip, Instant::now());
        return Err(RequestError::token("code"));
    }
    {
        let mut limiter = state.rate_limiter.lock().unwrap_or_else(|e| e.into_inner());
        limiter.record_success(peer_ip);
    }

    let typing = header.type_text && config.allow_type;
    let want_enter = header.enter && typing;
    // 연결 테스트(0바이트)에서는 hyprctl 프로세스를 스폰하지 않고 데몬 설정 정책만 응답한다.
    if header.len == 0 {
        let test_reply = if header.type_text && !typing {
            OK_CLIPBOARD
        } else if want_enter && !config.allow_enter {
            OK_TYPED
        } else {
            OK
        };
        return Ok(("connection test".into(), test_reply));
    }

    let enter_allowed = if want_enter {
        config.allow_enter && {
            if config.enter_allow_classes.is_empty() {
                true
            } else {
                let cls = active_window_class();
                enter_class_allowed(&config.enter_allow_classes, cls.as_deref())
            }
        }
    } else {
        false
    };

    let reply = if header.type_text && !typing {
        OK_CLIPBOARD
    } else if want_enter && !enter_allowed {
        OK_TYPED
    } else {
        OK
    };

    let mut body = vec![0u8; header.len];
    let prefill = leftover.len().min(header.len);
    body[..prefill].copy_from_slice(&leftover[..prefill]);
    if prefill < header.len {
        read_exact_deadline(stream, &mut body[prefill..], deadline).map_err(RequestError::token)?;
    }
    let text = String::from_utf8(body).map_err(|_| RequestError::token("utf-8"))?;

    // 클립보드 복사·타이핑·엔터 실행 구간을 직렬화해 동시 요청 간 충돌을 방지한다.
    {
        let _action_guard = state.action_lock.lock().unwrap_or_else(|e| e.into_inner());
        feed_with_timeout(&config.copy_cmd, &text, CMD_TIMEOUT)
            .map_err(|e| RequestError::from_feed("copy", e))?;
        if typing {
            feed_with_timeout(&config.type_cmd, &text, CMD_TIMEOUT)
                .map_err(|e| RequestError::from_feed("type", e))?;
        }
        if enter_allowed {
            thread::sleep(ENTER_DELAY);
            feed_with_timeout(&config.enter_cmd, "", CMD_TIMEOUT)
                .map_err(|e| RequestError::from_feed("enter", e))?;
        }
    }

    let how = if enter_allowed {
        "typed+enter"
    } else if typing {
        "typed"
    } else {
        "copied"
    };
    Ok((format!("{} characters {how}", text.chars().count()), reply))
}

fn serve_one(mut stream: TcpStream, peer: SocketAddr, state: &ServerState, _guard: ConnGuard) {
    let deadline = Instant::now() + IO_TIMEOUT;
    let _ = stream.set_write_timeout(Some(IO_TIMEOUT));
    let reply = match handle(&mut stream, peer.ip(), state, deadline) {
        Ok((what, reply)) => {
            eprintln!("{}: {what}", peer.ip());
            format!("{reply}\n")
        }
        Err(err) => {
            eprintln!("{}: rejected ({})", peer.ip(), err.log_detail);
            format!("ERR {}\n", err.client_token)
        }
    };
    let _ = stream.write_all(reply.as_bytes());
    // A rejected request still has its text in flight. Closing with that unread resets the
    // connection and the phone loses the reply, so take what is left (bounded by bytes & total time) first.
    let _ = stream.shutdown(Shutdown::Write);
    drain_bounded(&mut stream, MAX_TEXT_BYTES, DRAIN_TIMEOUT);
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct FileStamp {
    modified: Option<SystemTime>,
    len: u64,
    ino: u64,
}

fn file_stamp(path: &Path) -> Option<FileStamp> {
    let meta = fs::metadata(path).ok()?;
    #[cfg(unix)]
    let ino = {
        use std::os::unix::fs::MetadataExt;
        meta.ino()
    };
    #[cfg(not(unix))]
    let ino = 0;
    Some(FileStamp {
        modified: meta.modified().ok(),
        len: meta.len(),
        ino,
    })
}

struct FileWatcher {
    dir: PathBuf,
    code_path: PathBuf,
    config_path: PathBuf,
    code_stamp: Option<FileStamp>,
    config_stamp: Option<FileStamp>,
    last_check: Instant,
    interval: Duration,
}

impl FileWatcher {
    fn new(dir: PathBuf, interval: Duration) -> Self {
        let code_path = dir.join("code");
        let config_path = dir.join("config");
        let code_stamp = file_stamp(&code_path);
        let config_stamp = file_stamp(&config_path);
        FileWatcher {
            dir,
            code_path,
            config_path,
            code_stamp,
            config_stamp,
            last_check: Instant::now(),
            interval,
        }
    }

    fn maybe_reload(&mut self, live: &RwLock<LiveConfig>) {
        let now = Instant::now();
        if now.saturating_duration_since(self.last_check) < self.interval {
            return;
        }
        self.last_check = now;

        let new_code_stamp = file_stamp(&self.code_path);
        if new_code_stamp != self.code_stamp {
            self.code_stamp = new_code_stamp;
            match fs::read_to_string(&self.code_path) {
                Ok(raw) => {
                    let normalized = normalize_code(&raw);
                    if !normalized.is_empty() {
                        let mut guard = live.write().unwrap_or_else(|e| e.into_inner());
                        if guard.code != normalized {
                            guard.code = normalized;
                            eprintln!("reloaded pairing code");
                        }
                    }
                }
                Err(e) => eprintln!("code reload failed: {e}"),
            }
        }

        let new_config_stamp = file_stamp(&self.config_path);
        if new_config_stamp != self.config_stamp {
            self.config_stamp = new_config_stamp;
            match Config::load(&self.dir) {
                Ok(mut new_cfg) => {
                    let mut guard = live.write().unwrap_or_else(|e| e.into_inner());
                    if new_cfg.port != guard.config.port {
                        eprintln!(
                            "config reloaded (port change {} -> {} requires restart)",
                            guard.config.port, new_cfg.port
                        );
                        new_cfg.port = guard.config.port;
                    } else {
                        eprintln!("reloaded config");
                    }
                    guard.config = new_cfg;
                }
                Err(e) => eprintln!("config reload ignored ({e})"),
            }
        }
    }
}

fn serve_inner(listener: TcpListener, state: Arc<ServerState>, mut watcher: Option<FileWatcher>) {
    for stream in listener.incoming() {
        let Ok(mut stream) = stream else { continue };
        let Ok(peer) = stream.peer_addr() else {
            continue;
        };
        // 100.x rather than ::ffff:100.x in the log, now that the socket is dual-stack.
        let peer = SocketAddr::new(peer.ip().to_canonical(), peer.port());

        if let Some(ref mut w) = watcher {
            w.maybe_reload(&state.live);
        }

        let allow_lan = state
            .live
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .config
            .allow_lan;
        if !peer_allowed(peer.ip(), allow_lan) {
            eprintln!("{}: refused, not on Tailscale", peer.ip());
            continue;
        }

        let Some(conn_guard) = try_acquire_conn(&state.active_conns, state.max_conns) else {
            eprintln!("{}: rejected (busy)", peer.ip());
            let _ = stream.set_write_timeout(Some(BUSY_WRITE_TIMEOUT));
            let _ = stream.write_all(b"ERR busy\n");
            let _ = stream.shutdown(Shutdown::Both);
            continue;
        };

        let state = Arc::clone(&state);
        let spawn_res = thread::Builder::new()
            .name("soksak-conn".into())
            .spawn(move || serve_one(stream, peer, &state, conn_guard));
        if let Err(e) = spawn_res {
            eprintln!("{}: rejected (thread spawn failed: {e})", peer.ip());
        }
    }
}

/// Accepts connections until the process ends (고정 코드·설정, 테스트 및 단순 실행용).
pub fn serve(listener: TcpListener, code: String, config: Config) {
    let state = Arc::new(ServerState {
        live: Arc::new(RwLock::new(LiveConfig { code, config })),
        active_conns: Arc::new(AtomicUsize::new(0)),
        max_conns: MAX_CONNECTIONS,
        action_lock: Arc::new(Mutex::new(())),
        rate_limiter: Arc::new(Mutex::new(RateLimiter::default())),
    });
    serve_inner(listener, state, None);
}

/// Accepts connections while watching `dir/code` 및 `dir/config`의 mtime 변화를 연결 수락 시
/// 최소 1초 간격으로 감지해 서비스 재시작 없이 자동 리로드한다(유휴 상태 CPU 웨이크업 0).
pub fn serve_live(listener: TcpListener, dir: PathBuf, code: String, config: Config) {
    let state = Arc::new(ServerState {
        live: Arc::new(RwLock::new(LiveConfig { code, config })),
        active_conns: Arc::new(AtomicUsize::new(0)),
        max_conns: MAX_CONNECTIONS,
        action_lock: Arc::new(Mutex::new(())),
        rate_limiter: Arc::new(Mutex::new(RateLimiter::default())),
    });
    let watcher = FileWatcher::new(dir, RELOAD_INTERVAL);
    serve_inner(listener, state, Some(watcher));
}

/// Client side, for `soksak-daemon send` and the tests. Ok carries the daemon's `OK…` line.
pub fn send(addr: &str, code: &str, text: &str, type_text: bool) -> Result<String, String> {
    send_with_enter(addr, code, text, type_text, false)
}

/// `enter` 옵션까지 지원하는 클라이언트 전송 함수.
pub fn send_with_enter(
    addr: &str,
    code: &str,
    text: &str,
    type_text: bool,
    enter: bool,
) -> Result<String, String> {
    let mut stream = TcpStream::connect(addr).map_err(|e| e.to_string())?;
    let _ = stream.set_read_timeout(Some(IO_TIMEOUT));
    stream
        .write_all(&request_with_enter(code, text, type_text, enter))
        .map_err(|e| e.to_string())?;
    let mut reply = String::new();
    stream
        .read_to_string(&mut reply)
        .map_err(|e| e.to_string())?;
    match reply.trim_end() {
        ok @ (OK | OK_CLIPBOARD | OK_TYPED) => Ok(ok.to_string()),
        other => Err(other.to_string()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn codes_ignore_case_and_separators() {
        assert_eq!(normalize_code("abcde-fgh 23\n"), "ABCDEFGH23");
        assert_eq!(display_code("ABCDEFGH23"), "ABCDE-FGH23");
    }

    #[test]
    fn code_comparison() {
        assert!(same_code("ABCDEFGH23", "ABCDEFGH23"));
        assert!(!same_code("ABCDEFGH23", "ABCDEFGH24"));
        assert!(!same_code("ABCDEFGH23", "ABCDEFGH2"));
        assert!(!same_code("", "A"));
    }

    #[test]
    fn header_round_trip() {
        for type_text in [false, true] {
            for enter in [false, true] {
                let req = request_with_enter("abcde-fgh23", "안녕 hello", type_text, enter);
                let text = String::from_utf8(req).unwrap();
                let (line, body) = text.split_once('\n').unwrap();
                assert_eq!(
                    parse_header(line),
                    Ok(Header {
                        code: "ABCDEFGH23".into(),
                        len: body.len(),
                        type_text,
                        enter,
                    })
                );
                assert_eq!(body, "안녕 hello");
            }
        }
        // What the phone sends, spelled out: PcLinkTest.kt checks the same bytes.
        assert_eq!(
            request("ABCDEFGH23", "hi", false),
            b"SOKSAK/1 ABCDEFGH23 2\nhi"
        );
        assert_eq!(
            request("ABCDEFGH23", "hi", true),
            b"SOKSAK/1 ABCDEFGH23 2 type\nhi"
        );
        assert_eq!(
            request_with_enter("ABCDEFGH23", "hi", true, true),
            b"SOKSAK/1 ABCDEFGH23 2 type enter\nhi"
        );
    }

    #[test]
    fn bad_headers_are_refused() {
        assert_eq!(parse_header("GET / HTTP/1.1"), Err("protocol"));
        assert_eq!(parse_header("SOKSAK/1 CODE"), Err("header"));
        assert_eq!(parse_header("SOKSAK/1 CODE x"), Err("header"));
        assert_eq!(parse_header("SOKSAK/1 CODE 1 extra"), Err("header"));
        assert_eq!(parse_header("SOKSAK/1 CODE 1 type extra"), Err("header"));
        assert_eq!(
            parse_header("SOKSAK/1 CODE 1 type enter extra"),
            Err("header")
        );
        assert_eq!(parse_header("SOKSAK/1 CODE 1 enter type"), Err("header"));
        assert_eq!(
            parse_header(&format!("SOKSAK/1 CODE {}", MAX_TEXT_BYTES + 1)),
            Err("too long")
        );
    }

    #[test]
    fn only_tailscale_and_this_machine_by_default() {
        let ip = |s: &str| s.parse::<IpAddr>().unwrap();
        assert!(peer_allowed(ip("127.0.0.1"), false));
        assert!(peer_allowed(ip("::1"), false));
        assert!(peer_allowed(ip("100.64.0.1"), false));
        assert!(peer_allowed(ip("100.100.1.2"), false));
        assert!(peer_allowed(ip("::ffff:100.100.1.2"), false));
        assert!(peer_allowed(ip("fd7a:115c:a1e0::1"), false));
        assert!(!peer_allowed(ip("100.128.0.1"), false));
        assert!(!peer_allowed(ip("192.168.0.10"), false));
        assert!(!peer_allowed(ip("8.8.8.8"), false));
        assert!(!peer_allowed(ip("fd00::1"), false));
        assert!(peer_allowed(ip("192.168.0.10"), true));
    }

    #[test]
    fn config_file_and_validation() {
        assert_eq!(Config::parse("# nothing\n\n"), Ok(Config::default()));
        assert!(!Config::default().allow_type);
        assert!(!Config::default().allow_enter);
        assert_eq!(Config::default().enter_cmd, "wtype -k Return");
        assert!(Config::default().enter_allow_classes.is_empty());

        let c = Config::parse(
            "port = 5000\n\
             allow_type = true\n\
             copy_cmd = xclip -selection clipboard\n\
             allow_lan = true\n\
             allow_enter = true\n\
             enter_cmd = wtype -k Return\n\
             enter_allow_classes = Alacritty, kitty, com.mitchellh.ghostty\n",
        )
        .unwrap();
        assert_eq!(c.port, 5000);
        assert!(c.allow_type);
        assert_eq!(c.copy_cmd, "xclip -selection clipboard");
        assert!(c.allow_lan);
        assert!(c.allow_enter);
        assert_eq!(c.enter_cmd, "wtype -k Return");
        assert_eq!(
            c.enter_allow_classes,
            vec!["Alacritty", "kitty", "com.mitchellh.ghostty"]
        );

        assert!(Config::parse("prot = 1").is_err());
        assert!(Config::parse("allow_type = yes").is_err());
        assert!(Config::parse("allow_enter = yes").is_err());
        assert!(Config::parse("port = 0").is_err());
        assert!(Config::parse("copy_cmd = ").is_err());
        assert!(Config::parse("type_cmd =   ").is_err());
        assert!(Config::parse("enter_cmd = ").is_err());
    }

    #[test]
    fn generated_codes_use_the_alphabet() {
        let code = new_code().unwrap();
        assert_eq!(code.len(), CODE_LEN);
        assert!(code.bytes().all(|b| CODE_ALPHABET.contains(&b)));
    }

    #[test]
    fn rate_limiter_exponential_backoff_and_reset() {
        let mut rl = RateLimiter::default();
        let ip: IpAddr = "100.64.0.10".parse().unwrap();
        let other_ip: IpAddr = "100.64.0.11".parse().unwrap();
        let t0 = Instant::now();

        assert!(!rl.is_limited(ip, t0));
        // 1회 실패 -> 1초 백오프
        rl.record_failure(ip, t0);
        assert!(rl.is_limited(ip, t0 + Duration::from_millis(500)));
        assert!(!rl.is_limited(ip, t0 + Duration::from_secs(1)));

        // 2회 실패 -> 2초 백오프
        let t1 = t0 + Duration::from_secs(1);
        rl.record_failure(ip, t1);
        assert!(rl.is_limited(ip, t1 + Duration::from_millis(1500)));
        assert!(!rl.is_limited(ip, t1 + Duration::from_secs(2)));

        // 3회 -> 4초, 4회 -> 8초, 5회 -> 16초, 6회 -> 최대 16초 유지
        let t2 = t1 + Duration::from_secs(2);
        rl.record_failure(ip, t2);
        assert!(rl.is_limited(ip, t2 + Duration::from_secs(3)));
        assert!(!rl.is_limited(ip, t2 + Duration::from_secs(4)));

        let t3 = t2 + Duration::from_secs(4);
        rl.record_failure(ip, t3);
        assert!(rl.is_limited(ip, t3 + Duration::from_secs(7)));
        assert!(!rl.is_limited(ip, t3 + Duration::from_secs(8)));

        let t4 = t3 + Duration::from_secs(8);
        rl.record_failure(ip, t4);
        assert!(rl.is_limited(ip, t4 + Duration::from_secs(15)));
        assert!(!rl.is_limited(ip, t4 + Duration::from_secs(16)));

        let t5 = t4 + Duration::from_secs(16);
        rl.record_failure(ip, t5);
        assert!(rl.is_limited(other_ip, t5 + Duration::from_secs(15)));
        assert!(!rl.is_limited(ip, t5 + Duration::from_secs(16)));

        // 성공 시 즉시 초기화
        rl.record_success(ip);
        assert!(!rl.is_limited(ip, t5 + Duration::from_millis(1)));
        assert!(!rl.is_limited(other_ip, t5 + Duration::from_millis(1)));
    }

    #[test]
    fn hyprctl_class_parsing_and_matching() {
        let json = r#"{
            "address": "0x55a1",
            "class": "com.mitchellh.ghostty",
            "title": "zsh"
        }"#;
        assert_eq!(
            parse_hyprctl_class(json),
            Some("com.mitchellh.ghostty".into())
        );
        assert_eq!(parse_hyprctl_class(r#"{"class": ""}"#), None);
        assert_eq!(parse_hyprctl_class("{}"), None);

        assert!(enter_class_allowed(&[], None));
        let allow = vec!["Alacritty".into(), "com.mitchellh.ghostty".into()];
        assert!(enter_class_allowed(&allow, Some("alacritty")));
        assert!(enter_class_allowed(&allow, Some("com.mitchellh.ghostty")));
        assert!(!enter_class_allowed(&allow, Some("firefox")));
        assert!(!enter_class_allowed(&allow, None));
    }

    #[test]
    fn feed_with_timeout_kills_hanging_child() {
        let err =
            feed_with_timeout("exec sleep 30", "hello", Duration::from_millis(150)).unwrap_err();
        assert!(matches!(err, FeedError::Timeout(_)), "{err:?}");
    }

    #[cfg(unix)]
    #[test]
    fn feed_with_timeout_kills_grandchild_and_unblocks_large_stdin() {
        // 64KB 파이프 버퍼를 넘는 128KB stdin + 손자 프로세스(sleep 30)가 있어도
        // 프로세스 그룹 종료로 writer.join() 데드락 없이 제한 시간 내에 반환해야 한다.
        let large = "A".repeat(128 * 1024);
        let started = Instant::now();
        let err =
            feed_with_timeout("sleep 30 & wait", &large, Duration::from_millis(180)).unwrap_err();
        assert!(matches!(err, FeedError::Timeout(_)), "{err:?}");
        assert!(
            started.elapsed() < Duration::from_secs(2),
            "grandchild timeout took too long: {:?}",
            started.elapsed()
        );
    }

    #[cfg(unix)]
    #[test]
    fn feed_with_timeout_allows_broken_pipe_when_command_succeeds() {
        // 128KB 입력을 읽지 않고 정상 종료하는 명령도 BrokenPipe 오판 없이 Ok여야 한다.
        let large = "B".repeat(128 * 1024);
        assert_eq!(
            feed_with_timeout("true", &large, Duration::from_secs(2)),
            Ok(())
        );
    }

    #[test]
    fn read_header_splits_leftover_body_and_enforces_limit() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let t = thread::spawn(move || {
            let mut client = TcpStream::connect(addr).unwrap();
            client.write_all(b"SOKSAK/1 ABCDEFGH23 5\nhello").unwrap();
        });
        let (mut server, _) = listener.accept().unwrap();
        let (line, leftover) =
            read_header(&mut server, Instant::now() + Duration::from_secs(2)).unwrap();
        t.join().unwrap();
        assert_eq!(line, "SOKSAK/1 ABCDEFGH23 5");
        assert_eq!(leftover, b"hello");

        let listener2 = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr2 = listener2.local_addr().unwrap();
        let t2 = thread::spawn(move || {
            let mut client = TcpStream::connect(addr2).unwrap();
            let oversized = format!("{}\n", "X".repeat(MAX_HEADER_BYTES + 1));
            let _ = client.write_all(oversized.as_bytes());
        });
        let (mut server2, _) = listener2.accept().unwrap();
        let res = read_header(&mut server2, Instant::now() + Duration::from_secs(2));
        t2.join().unwrap();
        assert_eq!(res, Err("header"));
    }

    #[cfg(unix)]
    #[test]
    fn config_dir_and_atomic_reset_permissions() {
        use std::os::unix::fs::PermissionsExt;

        let dir = std::env::temp_dir().join(format!("soksak-perm-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);

        let c1 = load_or_create_code(&dir).unwrap();
        let dir_mode = fs::metadata(&dir).unwrap().permissions().mode() & 0o777;
        let code_mode = fs::metadata(dir.join("code")).unwrap().permissions().mode() & 0o777;
        assert_eq!(dir_mode, 0o700);
        assert_eq!(code_mode, 0o600);

        let c2 = reset_code(&dir).unwrap();
        assert_ne!(c1, c2);
        let code_mode2 = fs::metadata(dir.join("code")).unwrap().permissions().mode() & 0o777;
        assert_eq!(code_mode2, 0o600);
        assert_eq!(
            normalize_code(&fs::read_to_string(dir.join("code")).unwrap()),
            c2
        );

        let _ = fs::remove_dir_all(&dir);
    }
}
