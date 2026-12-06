//! The daemon end to end over a real socket, with a stand-in for the clipboard command.

use std::fs;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::thread;
use std::time::Duration;

use soksak_daemon::{
    reset_code, send, send_with_enter, serve, serve_live, Config, MAX_CONNECTIONS,
};

const CODE: &str = "TESTCODE23";

fn scratch(name: &str) -> PathBuf {
    let dir =
        std::env::temp_dir().join(format!("soksak-daemon-test-{}-{name}", std::process::id()));
    let _ = fs::remove_dir_all(&dir);
    fs::create_dir_all(&dir).unwrap();
    dir
}

/// A daemon on a free local port whose "clipboard" is `dir/copied` and "keyboard" `dir/typed`.
fn start(dir: &Path, allow_type: bool) -> String {
    let config = Config {
        allow_type,
        copy_cmd: format!("cat > {}", dir.join("copied").display()),
        type_cmd: format!("cat > {}", dir.join("typed").display()),
        enter_cmd: format!("echo ENTER > {}", dir.join("entered").display()),
        ..Config::default()
    };
    start_with_config(config)
}

fn start_with_config(config: Config) -> String {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap().to_string();
    thread::spawn(move || serve(listener, CODE.into(), config));
    addr
}

#[test]
fn text_reaches_the_clipboard_command() {
    let dir = scratch("copy");
    let addr = start(&dir, true);
    let reply = send(
        &addr,
        "testc-ode23",
        "GitLab에 MR 올리고,\nworktree 정리해줘.",
        false,
    );
    assert_eq!(reply, Ok("OK".into()));
    assert_eq!(
        fs::read_to_string(dir.join("copied")).unwrap(),
        "GitLab에 MR 올리고,\nworktree 정리해줘."
    );
    // Allowed here, but the phone didn't ask.
    assert!(!dir.join("typed").exists());
}

#[test]
fn typing_happens_when_asked_and_allowed() {
    let dir = scratch("type");
    let addr = start(&dir, true);
    assert_eq!(send(&addr, CODE, "hello", true), Ok("OK".into()));
    assert_eq!(fs::read_to_string(dir.join("copied")).unwrap(), "hello");
    assert_eq!(fs::read_to_string(dir.join("typed")).unwrap(), "hello");
}

#[test]
fn typing_is_refused_unless_this_computer_allows_it() {
    let dir = scratch("notype");
    let addr = start(&dir, false);
    assert_eq!(send(&addr, CODE, "hello", true), Ok("OK clipboard".into()));
    assert_eq!(fs::read_to_string(dir.join("copied")).unwrap(), "hello");
    assert!(!dir.join("typed").exists());
    // The connection test says the same, so the phone can tell before a dictation.
    assert_eq!(send(&addr, CODE, "", true), Ok("OK clipboard".into()));
    assert_eq!(send(&addr, CODE, "", false), Ok("OK".into()));
}

#[test]
fn enter_happens_when_asked_and_allowed() {
    let dir = scratch("enter-ok");
    let config = Config {
        allow_type: true,
        allow_enter: true,
        copy_cmd: format!("cat > {}", dir.join("copied").display()),
        type_cmd: format!("cat > {}", dir.join("typed").display()),
        enter_cmd: format!("echo ENTER > {}", dir.join("entered").display()),
        enter_allow_classes: Vec::new(),
        ..Config::default()
    };
    let addr = start_with_config(config);

    // 연결 테스트(0바이트)는 OK 반환, 실행은 안 함
    assert_eq!(
        send_with_enter(&addr, CODE, "", true, true),
        Ok("OK".into())
    );
    assert!(!dir.join("entered").exists());

    // 실제 요청은 copy + type + enter 모두 실행 후 OK 반환
    assert_eq!(
        send_with_enter(&addr, CODE, "run it", true, true),
        Ok("OK".into())
    );
    assert_eq!(fs::read_to_string(dir.join("copied")).unwrap(), "run it");
    assert_eq!(fs::read_to_string(dir.join("typed")).unwrap(), "run it");
    assert_eq!(fs::read_to_string(dir.join("entered")).unwrap(), "ENTER\n");
}

#[test]
fn enter_is_refused_when_allow_enter_is_false() {
    let dir = scratch("enter-off");
    let addr = start(&dir, true);

    assert_eq!(
        send_with_enter(&addr, CODE, "", true, true),
        Ok("OK typed".into())
    );
    assert_eq!(
        send_with_enter(&addr, CODE, "paste only", true, true),
        Ok("OK typed".into())
    );
    assert_eq!(
        fs::read_to_string(dir.join("copied")).unwrap(),
        "paste only"
    );
    assert_eq!(fs::read_to_string(dir.join("typed")).unwrap(), "paste only");
    assert!(!dir.join("entered").exists());
}

#[test]
fn enter_is_refused_when_window_class_not_in_allow_list() {
    let dir = scratch("enter-class");
    let config = Config {
        allow_type: true,
        allow_enter: true,
        copy_cmd: format!("cat > {}", dir.join("copied").display()),
        type_cmd: format!("cat > {}", dir.join("typed").display()),
        enter_cmd: format!("echo ENTER > {}", dir.join("entered").display()),
        enter_allow_classes: vec!["NonExistentSoksakTestWindowClass9999".into()],
        ..Config::default()
    };
    let addr = start_with_config(config);

    assert_eq!(
        send_with_enter(&addr, CODE, "safe text", true, true),
        Ok("OK typed".into())
    );
    assert_eq!(fs::read_to_string(dir.join("typed")).unwrap(), "safe text");
    assert!(!dir.join("entered").exists());
}

#[test]
fn wrong_code_copies_nothing_and_rate_limits_retries() {
    let dir = scratch("code");
    let addr = start(&dir, false);
    assert_eq!(
        send(&addr, "WRONGCODE2", "secret", false),
        Err("ERR code".into())
    );
    assert!(!dir.join("copied").exists());

    // 즉시 재시도하면 1초 백오프 동안 ERR rate_limit 반환
    assert_eq!(
        send(&addr, "WRONGCODE2", "secret", false),
        Err("ERR rate_limit".into())
    );
    // 1초 쿨다운 후 올바른 코드로 요청하면 성공하고 제한이 초기화된다
    thread::sleep(Duration::from_millis(1050));
    assert_eq!(send(&addr, CODE, "ok after wait", false), Ok("OK".into()));
    assert_eq!(
        fs::read_to_string(dir.join("copied")).unwrap(),
        "ok after wait"
    );
}

#[test]
fn connection_test_copies_nothing() {
    let dir = scratch("ping");
    let addr = start(&dir, false);
    send(&addr, CODE, "", false).unwrap();
    assert!(!dir.join("copied").exists());
}

#[test]
fn other_protocols_get_an_error_line() {
    let dir = scratch("http");
    let addr = start(&dir, false);
    let mut s = TcpStream::connect(&addr).unwrap();
    s.write_all(b"GET / HTTP/1.1\r\n\r\n").unwrap();
    let mut reply = String::new();
    let _ = s.read_to_string(&mut reply);
    assert_eq!(reply, "ERR protocol\n");
}

#[test]
fn failing_commands_return_fixed_tokens_without_leaking_local_paths() {
    let dir = scratch("fail");

    // copy_cmd 실패 -> ERR copy (경로 유출 금지)
    let addr_copy = start_with_config(Config {
        copy_cmd: "/nonexistent/secret/local/path/copy-bin --flag; exit 3".into(),
        ..Config::default()
    });
    let err = send(&addr_copy, CODE, "x", false).unwrap_err();
    assert_eq!(err, "ERR copy");

    // type_cmd 실패 -> ERR type
    let addr_type = start_with_config(Config {
        allow_type: true,
        copy_cmd: "cat > /dev/null".into(),
        type_cmd: "/nonexistent/secret/local/path/type-bin; exit 4".into(),
        ..Config::default()
    });
    let err = send(&addr_type, CODE, "x", true).unwrap_err();
    assert_eq!(err, "ERR type");

    // enter_cmd 실패 -> ERR enter
    let addr_enter = start_with_config(Config {
        allow_type: true,
        allow_enter: true,
        copy_cmd: "cat > /dev/null".into(),
        type_cmd: "cat > /dev/null".into(),
        enter_cmd: "/nonexistent/secret/local/path/enter-bin; exit 5".into(),
        ..Config::default()
    });
    let err = send_with_enter(&addr_enter, CODE, "x", true, true).unwrap_err();
    assert_eq!(err, "ERR enter");

    drop(dir);
}

#[test]
fn connection_limit_rejects_excess_with_busy() {
    let dir = scratch("busy");
    let addr = start(&dir, false);

    // MAX_CONNECTIONS(16)개 연결을 열어 슬롯을 모두 점유한다
    let mut held = Vec::with_capacity(MAX_CONNECTIONS);
    for _ in 0..MAX_CONNECTIONS {
        held.push(TcpStream::connect(&addr).unwrap());
    }
    // accept 루프가 16개 슬롯을 모두 점유할 짧은 여유
    thread::sleep(Duration::from_millis(80));

    let mut extra = TcpStream::connect(&addr).unwrap();
    extra
        .set_read_timeout(Some(Duration::from_secs(2)))
        .unwrap();
    let mut reply = String::new();
    let _ = extra.read_to_string(&mut reply);
    assert_eq!(reply, "ERR busy\n");

    drop(held);
    thread::sleep(Duration::from_millis(80));
    assert_eq!(send(&addr, CODE, "recovered", false), Ok("OK".into()));
}

#[test]
fn concurrent_clipboard_and_typing_actions_are_serialized() {
    let dir = scratch("serial");
    let log = dir.join("events.log");
    let config = Config {
        allow_type: true,
        copy_cmd: format!(
            "txt=$(cat); printf 'COPY:%s\\n' \"$txt\" >> {}; sleep 0.08",
            log.display()
        ),
        type_cmd: format!(
            "txt=$(cat); printf 'TYPE:%s\\n' \"$txt\" >> {}",
            log.display()
        ),
        ..Config::default()
    };
    let addr = start_with_config(config);

    let addr1 = addr.clone();
    let addr2 = addr.clone();
    let t1 = thread::spawn(move || send(&addr1, CODE, "FIRST", true));
    let t2 = thread::spawn(move || send(&addr2, CODE, "SECOND", true));
    assert_eq!(t1.join().unwrap(), Ok("OK".into()));
    assert_eq!(t2.join().unwrap(), Ok("OK".into()));

    let lines: Vec<String> = fs::read_to_string(&log)
        .unwrap()
        .lines()
        .map(String::from)
        .collect();
    assert_eq!(lines.len(), 4, "events: {lines:?}");
    // 직렬화되어 COPY:X 바로 뒤에 반드시 TYPE:X가 나와야 한다(인터리빙 금지)
    assert_eq!(
        lines[0].strip_prefix("COPY:"),
        lines[1].strip_prefix("TYPE:")
    );
    assert_eq!(
        lines[2].strip_prefix("COPY:"),
        lines[3].strip_prefix("TYPE:")
    );
}

#[test]
fn serve_live_reloads_code_and_config_without_restart() {
    let dir = scratch("live");
    fs::write(dir.join("code"), format!("{CODE}\n")).unwrap();
    fs::write(
        dir.join("config"),
        format!(
            "allow_type = false\ncopy_cmd = cat > {}\ntype_cmd = cat > {}\n",
            dir.join("copied").display(),
            dir.join("typed").display()
        ),
    )
    .unwrap();

    let cfg = Config::load(&dir).unwrap();
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap().to_string();
    let watch_dir = dir.clone();
    thread::spawn(move || serve_live(listener, watch_dir, CODE.into(), cfg));

    // 초기 상태: allow_type = false -> OK clipboard
    assert_eq!(send(&addr, CODE, "v1", true), Ok("OK clipboard".into()));
    assert!(!dir.join("typed").exists());

    // 코드 재발급 + 설정 변경(allow_type = true)
    let new_code = reset_code(&dir).unwrap();
    assert_ne!(new_code, CODE);
    fs::write(
        dir.join("config"),
        format!(
            "allow_type = true\ncopy_cmd = cat > {}\ntype_cmd = cat > {}\n",
            dir.join("copied").display(),
            dir.join("typed").display()
        ),
    )
    .unwrap();

    // 최소 1초 mtime 체크 간격 대기 후 리로드 반영 확인
    thread::sleep(Duration::from_millis(1200));

    assert_eq!(send(&addr, &new_code, "v2", true), Ok("OK".into()));
    assert_eq!(fs::read_to_string(dir.join("typed")).unwrap(), "v2");
}

#[test]
fn cli_send_options_and_doctor_work_end_to_end() {
    use std::process::Command;

    let bin = env!("CARGO_BIN_EXE_soksak-daemon");
    let dir = scratch("cli");
    let config = Config {
        allow_type: true,
        allow_enter: true,
        copy_cmd: format!("cat > {}", dir.join("copied").display()),
        type_cmd: format!("cat > {}", dir.join("typed").display()),
        enter_cmd: format!("echo ENTER > {}", dir.join("entered").display()),
        ..Config::default()
    };
    let addr = start_with_config(config);

    // send --type --enter --code <CODE> <host:port> <text>
    let out = Command::new(bin)
        .env("SOKSAK_DAEMON_DIR", &dir)
        .args([
            "send",
            "--type",
            "--enter",
            "--code",
            CODE,
            &addr,
            "cli hello",
        ])
        .output()
        .unwrap();
    assert!(
        out.status.success(),
        "stderr: {}",
        String::from_utf8_lossy(&out.stderr)
    );
    assert_eq!(String::from_utf8_lossy(&out.stdout).trim(), "OK");
    assert_eq!(fs::read_to_string(dir.join("typed")).unwrap(), "cli hello");
    assert_eq!(fs::read_to_string(dir.join("entered")).unwrap(), "ENTER\n");

    // doctor: 잘못된 설정 파일이면 비정상 종료 + [FAIL] 출력, code 파일을 새로 생성하지 않음
    let bad_dir = scratch("doctor-bad");
    fs::write(bad_dir.join("config"), "port = 0\n").unwrap();
    let doc = Command::new(bin)
        .env("SOKSAK_DAEMON_DIR", &bad_dir)
        .arg("doctor")
        .output()
        .unwrap();
    assert!(!doc.status.success());
    let stdout = String::from_utf8_lossy(&doc.stdout);
    assert!(stdout.contains("[FAIL] Config:"), "{stdout}");
    assert!(stdout.contains("Policy:"), "{stdout}");
    assert!(!bad_dir.join("code").exists());
}
