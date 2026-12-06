use std::fs;
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Command, ExitCode};
use std::time::Duration;

use soksak_daemon::qr;
use soksak_daemon::{
    config_dir, display_code, load_or_create_code, reset_code, send_with_enter, serve_live, Config,
};

const USAGE: &str = "\
soksak-daemon                                                  receive dictations from the Soksak app
soksak-daemon run                                              same as above
soksak-daemon pair [--new] [--qr]                              show address, pairing code, and optional QR
soksak-daemon send [--type] [--enter] [--code <CODE>] <host:port> <text>
                                                               send text to a daemon
soksak-daemon doctor                                           diagnose Tailscale, config, cmds, and service";

/// This machine's Tailscale address, if `tailscale` is installed and up.
fn tailscale_ip() -> Option<String> {
    let out = Command::new("tailscale").args(["ip", "-4"]).output().ok()?;
    let ip = String::from_utf8(out.stdout)
        .ok()?
        .lines()
        .next()?
        .trim()
        .to_string();
    (out.status.success() && !ip.is_empty()).then_some(ip)
}

fn run_server(dir: &Path) -> ExitCode {
    let config = match Config::load(dir) {
        Ok(c) => c,
        Err(e) => {
            eprintln!("{}: {e}", dir.join("config").display());
            return ExitCode::FAILURE;
        }
    };
    let code = match load_or_create_code(dir) {
        Ok(c) => c,
        Err(e) => {
            eprintln!("{}: {e}", dir.join("code").display());
            return ExitCode::FAILURE;
        }
    };
    let listener = match TcpListener::bind(("::", config.port))
        // Dual-stack where the system allows it; IPv4 only where IPv6 is off.
        .or_else(|_| TcpListener::bind(("0.0.0.0", config.port)))
    {
        Ok(l) => l,
        Err(e) => {
            eprintln!("port {}: {e}", config.port);
            return ExitCode::FAILURE;
        }
    };
    eprintln!(
        "listening on port {} ({}); run `soksak-daemon pair` for the pairing code",
        config.port,
        if config.allow_lan {
            "any network"
        } else {
            "Tailscale only"
        },
    );
    serve_live(listener, dir.to_path_buf(), code, config);
    ExitCode::SUCCESS
}

fn run_pair(dir: &Path, flags: &[&str]) -> ExitCode {
    let mut make_new = false;
    let mut show_qr = false;
    for &arg in flags {
        match arg {
            "--new" => make_new = true,
            "--qr" => show_qr = true,
            _ => {
                eprintln!("{USAGE}");
                return ExitCode::FAILURE;
            }
        }
    }

    let config = match Config::load(dir) {
        Ok(c) => c,
        Err(e) => {
            eprintln!("{}: {e}", dir.join("config").display());
            return ExitCode::FAILURE;
        }
    };
    let code = if make_new {
        reset_code(dir)
    } else {
        load_or_create_code(dir)
    };
    let code = match code {
        Ok(c) => c,
        Err(e) => {
            eprintln!("{}: {e}", dir.join("code").display());
            return ExitCode::FAILURE;
        }
    };

    let detected_ip = tailscale_ip();
    let host_display = detected_ip
        .clone()
        .unwrap_or_else(|| "<this computer's Tailscale IP>".into());
    println!("In Soksak: Settings -> Send to PC");
    println!("  PC address    {host_display}:{}", config.port);
    println!("  Pairing code  {}", display_code(&code));

    if let Some(ip) = detected_ip {
        let uri = qr::pair_uri(&ip, config.port, &code);
        println!("  Pairing URI   {uri}");
        if show_qr {
            match qr::encode(uri.as_bytes()) {
                Ok(code_qr) => {
                    println!();
                    print!("{}", code_qr.render_utf8());
                }
                Err(e) => {
                    eprintln!("QR 코드 생성 실패: {e}");
                    return ExitCode::FAILURE;
                }
            }
        }
    } else if show_qr {
        eprintln!("경고: Tailscale IP를 감지하지 못해 QR 코드를 출력할 수 없습니다.");
        return ExitCode::FAILURE;
    }

    ExitCode::SUCCESS
}

fn run_send(dir: &Path, args: &[&str]) -> ExitCode {
    let mut type_text = false;
    let mut enter = false;
    let mut custom_code: Option<String> = None;
    let mut positional: Vec<&str> = Vec::new();
    let mut i = 0;
    let mut end_of_opts = false;

    while i < args.len() {
        let arg = args[i];
        if !end_of_opts {
            match arg {
                "--" => {
                    end_of_opts = true;
                    i += 1;
                    continue;
                }
                "--type" => {
                    type_text = true;
                    i += 1;
                    continue;
                }
                "--enter" => {
                    enter = true;
                    i += 1;
                    continue;
                }
                "--code" => {
                    let Some(&val) = args.get(i + 1) else {
                        eprintln!("--code 옵션에 값이 필요합니다.\n{USAGE}");
                        return ExitCode::FAILURE;
                    };
                    custom_code = Some(val.to_string());
                    i += 2;
                    continue;
                }
                _ if arg.starts_with("--code=") => {
                    custom_code = Some(arg["--code=".len()..].to_string());
                    i += 1;
                    continue;
                }
                _ if arg.starts_with('-') => {
                    eprintln!("알 수 없는 옵션: {arg}\n{USAGE}");
                    return ExitCode::FAILURE;
                }
                _ => {}
            }
        }
        positional.push(arg);
        i += 1;
    }

    if positional.len() != 2 {
        eprintln!("{USAGE}");
        return ExitCode::FAILURE;
    }

    let code = match custom_code {
        Some(c) => c,
        None => match load_or_create_code(dir) {
            Ok(c) => c,
            Err(e) => {
                eprintln!("{}: {e}", dir.join("code").display());
                return ExitCode::FAILURE;
            }
        },
    };

    match send_with_enter(positional[0], &code, positional[1], type_text, enter) {
        Ok(reply) => {
            println!("{reply}");
            ExitCode::SUCCESS
        }
        Err(e) => {
            eprintln!("{e}");
            ExitCode::FAILURE
        }
    }
}

/// 셸 명령 문자열에서 실행 파일 토큰을 추출한다(앞쪽 `VAR=val` 할당 스킵, `$HOME`/`~` 확장).
fn extract_executable(cmd: &str) -> Option<String> {
    let home = std::env::var("HOME").unwrap_or_default();
    for raw in cmd.split_whitespace() {
        // 환경변수 할당(예: FOO=bar) 건너뛰기
        if let Some((lhs, _)) = raw.split_once('=') {
            if !lhs.is_empty() && lhs.chars().all(|c| c.is_ascii_alphanumeric() || c == '_') {
                continue;
            }
        }
        let cleaned = raw.trim_matches(|c| c == '"' || c == '\'');
        let expanded = if let Some(rest) = cleaned.strip_prefix("~/") {
            format!("{home}/{rest}")
        } else if cleaned.contains("$HOME") {
            cleaned.replace("$HOME", &home)
        } else if cleaned.contains("${HOME}") {
            cleaned.replace("${HOME}", &home)
        } else {
            cleaned.to_string()
        };
        if !expanded.is_empty() {
            return Some(expanded);
        }
    }
    None
}

fn is_executable_file(path: &Path) -> bool {
    let Ok(meta) = fs::metadata(path) else {
        return false;
    };
    if !meta.is_file() {
        return false;
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        (meta.permissions().mode() & 0o111) != 0
    }
    #[cfg(not(unix))]
    {
        true
    }
}

fn find_executable(cmd: &str) -> Option<PathBuf> {
    let exe = extract_executable(cmd)?;
    let path = PathBuf::from(&exe);
    if exe.contains('/') {
        return is_executable_file(&path).then_some(path);
    }
    let path_var = std::env::var_os("PATH")?;
    for dir in std::env::split_paths(&path_var) {
        let candidate = dir.join(&exe);
        if is_executable_file(&candidate) {
            return Some(candidate);
        }
    }
    None
}

fn run_doctor(dir: &Path) -> ExitCode {
    let mut failed = false;

    // 1. Tailscale IP 감지
    match tailscale_ip() {
        Some(ip) => println!("[OK]   Tailscale IP: {ip}"),
        None => println!("[WARN] Tailscale IP: not detected (tailscale down or not installed)"),
    }

    // 2. 설정 파일 파싱 및 유효성
    let cfg_path = dir.join("config");
    let config = match Config::load(dir) {
        Ok(c) => {
            if cfg_path.exists() {
                println!("[OK]   Config: {} (valid)", cfg_path.display());
            } else {
                println!(
                    "[OK]   Config: {} (not present, using defaults)",
                    cfg_path.display()
                );
            }
            c
        }
        Err(e) => {
            println!("[FAIL] Config: {} ({e})", cfg_path.display());
            failed = true;
            Config::default()
        }
    };

    // 3. 정책 상태 (allow_type / allow_enter / allow_lan)
    let classes_info = if config.enter_allow_classes.is_empty() {
        "any".to_string()
    } else {
        config.enter_allow_classes.join(", ")
    };
    println!(
        "[INFO] Policy: allow_type={}, allow_enter={}, allow_lan={}, enter_allow_classes=[{classes_info}]",
        config.allow_type, config.allow_enter, config.allow_lan
    );

    // 4. 포트 상태
    let v4_addr: SocketAddr = ([127, 0, 0, 1], config.port).into();
    let v6_addr: SocketAddr = ([0, 0, 0, 0, 0, 0, 0, 1], config.port).into();
    let connect_timeout = Duration::from_millis(200);
    if TcpStream::connect_timeout(&v4_addr, connect_timeout).is_ok()
        || TcpStream::connect_timeout(&v6_addr, connect_timeout).is_ok()
    {
        println!("[OK]   Port {}: listening", config.port);
    } else if TcpListener::bind(("127.0.0.1", config.port)).is_ok() {
        println!("[WARN] Port {}: not listening (port is free)", config.port);
    } else {
        println!(
            "[WARN] Port {}: unavailable or bound on another address",
            config.port
        );
    }

    // 5. 디스플레이 환경변수
    let wayland = std::env::var("WAYLAND_DISPLAY")
        .ok()
        .filter(|s| !s.is_empty());
    let x11 = std::env::var("DISPLAY").ok().filter(|s| !s.is_empty());
    match (wayland, x11) {
        (Some(w), Some(x)) => println!("[OK]   Display: WAYLAND_DISPLAY={w}, DISPLAY={x}"),
        (Some(w), None) => println!("[OK]   Display: WAYLAND_DISPLAY={w}"),
        (None, Some(x)) => println!("[OK]   Display: DISPLAY={x}"),
        (None, None) => {
            println!("[WARN] Display: neither WAYLAND_DISPLAY nor DISPLAY is set");
        }
    }

    // 6. copy_cmd / type_cmd / enter_cmd 실행 파일 존재 여부
    let cmd_checks = [
        ("copy_cmd", &config.copy_cmd, true),
        ("type_cmd", &config.type_cmd, config.allow_type),
        ("enter_cmd", &config.enter_cmd, config.allow_enter),
    ];
    for (name, cmd, required) in cmd_checks {
        match find_executable(cmd) {
            Some(found) => println!("[OK]   {name}: `{cmd}` -> {}", found.display()),
            None if required => {
                println!("[FAIL] {name}: `{cmd}` executable not found");
                failed = true;
            }
            None => {
                println!("[WARN] {name}: `{cmd}` executable not found (currently disabled)");
            }
        }
    }

    // 7. code 파일 권한(0600) 및 디렉터리 권한(0700)
    let code_path = dir.join("code");
    match fs::metadata(&code_path) {
        Ok(meta) => {
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let mode = meta.permissions().mode() & 0o777;
                if mode == 0o600 {
                    println!("[OK]   Code file: {} (mode 0600)", code_path.display());
                } else {
                    println!(
                        "[FAIL] Code file: {} has mode {:04o}, expected 0600",
                        code_path.display(),
                        mode
                    );
                    failed = true;
                }
            }
            #[cfg(not(unix))]
            {
                let _ = meta;
                println!("[OK]   Code file: {} (present)", code_path.display());
            }
        }
        Err(_) => {
            println!(
                "[WARN] Code file: {} not created yet (run `soksak-daemon pair`)",
                code_path.display()
            );
        }
    }

    // 8. systemd 사용자 서비스 상태
    match Command::new("systemctl")
        .args(["--user", "is-active", "soksak-daemon"])
        .output()
    {
        Ok(out) => {
            let status = String::from_utf8_lossy(&out.stdout).trim().to_string();
            let state = if status.is_empty() {
                String::from_utf8_lossy(&out.stderr).trim().to_string()
            } else {
                status
            };
            if out.status.success() && state == "active" {
                println!("[OK]   Service: soksak-daemon is active");
            } else {
                println!("[WARN] Service: soksak-daemon is {state}");
            }
        }
        Err(_) => println!("[INFO] Service: systemctl not available"),
    }

    if failed {
        ExitCode::FAILURE
    } else {
        ExitCode::SUCCESS
    }
}

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let args: Vec<&str> = args.iter().map(String::as_str).collect();
    let dir = config_dir();

    match args.as_slice() {
        [] | ["run"] => run_server(&dir),
        ["pair", rest @ ..] => run_pair(&dir, rest),
        ["send", rest @ ..] => run_send(&dir, rest),
        ["doctor"] => run_doctor(&dir),
        _ => {
            eprintln!("{USAGE}");
            ExitCode::FAILURE
        }
    }
}
