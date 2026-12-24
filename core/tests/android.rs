#![cfg(unix)]

use std::fs;
use std::io::{BufRead, BufReader, Write};
use std::net::{Shutdown, TcpListener};
use std::os::unix::fs::PermissionsExt;
use std::path::PathBuf;
use std::process::{Child, ChildStdin, ChildStdout, Command, Stdio};
use std::sync::mpsc::{Receiver, channel};
use std::sync::{Mutex, MutexGuard};
use std::thread;
use std::time::Duration;

use serde_json::{Value, json};

const ADB: &str = r#"#!/bin/sh
echo "$*" >> "$ANDROID_HOME/adb.log"
case "$*" in
  devices)
    [ ! -e "$ANDROID_HOME/broken" ] || { echo 'cannot connect to daemon' >&2; exit 1; }
    printf 'List of devices attached\nPHONE\tdevice\n'
    [ ! -e "$ANDROID_HOME/two" ] || printf 'SECOND\tdevice\n' ;;
  *" forward tcp:0 "*) cat "$ANDROID_HOME/port" ;;
  *" am instrument "*) exec sleep 60 ;;
  *"touch -t "*.gif) echo 'Result: null' ;;
  *"touch -t "*) echo 'Result: Bundle[{android.intent.extra.STREAM=x}]' ;;
  *"rocket: location is set"*)
    [ ! -e "$ANDROID_HOME/no-location" ] || exit 1
    while read -r point; do echo "point $point" >> "$ANDROID_HOME/adb.log"; echo 'rocket: location is set'; done
    [ ! -e "$ANDROID_HOME/cut" ] || exit 143
    echo 'location restored' >> "$ANDROID_HOME/adb.log" ;;
  *"/data/local/tmp/rocket-location"*)
    [ ! -e "$ANDROID_HOME/stuck" ] || exit 1
    echo 'location repaired' >> "$ANDROID_HOME/adb.log" ;;
  *rocket-rotation*'read -r auto'*) echo 'rotation restored' >> "$ANDROID_HOME/adb.log" ;;
  *"user_rotation "[01]) if [ -e "$ANDROID_HOME/no-rotation" ]; then echo SecurityException >&2; exit 255; fi
    [ -e "$ANDROID_HOME/portrait-only" ] && exit 0
    case "$*" in *0) echo 1080x2400 ;; *) echo 2400x1080 ;; esac > "$ANDROID_HOME/size" ;;
  *"dumpsys window displays") echo "  init=1080x2400 420dpi cur=$(cat "$ANDROID_HOME/size" || echo 1080x2400) app=1x1" ;;
  *action.VIEW*"-p dev.rocket.missing"*) echo 'Error: Activity not started, unable to resolve Intent { dat=SECRET }' ;;
  *action.VIEW*"-p dev.rocket.slow"*) echo 'Status: timeout dat=SECRET' ;;
  *action.VIEW*"-p dev.rocket.offline"*) echo 'error: device offline' >&2; exit 1 ;;
  *action.VIEW*"-p dev.rocket.broken"*) echo 'Error: Permission Denial { dat=SECRET }' ;;
  *query-activities*dev.rocket.missing) echo 'No activities found' ;;
  *query-activities*)
    for app; do :; done
    printf '2 activities found:\n  Activity #0:\n    priority=0\n    %s/.Main$Home\n' "$app"
    printf '  Activity #1:\n    priority=0\n    %s/leakcanary.Launcher\n' "$app" ;;
  *"pm clear dev.rocket.locked") echo Failed; exit 1 ;;
  *"pm clear dev.rocket.refused") echo Failed ;;
  *"pm clear"*) echo Success ;;
  *"pm grant dev.rocket.refused"*) echo 'Unknown permission' >&2; exit 1 ;;
  *"am start "*dev.rocket.broken*) echo 'Error: Activity not started' ;;
  *"am start "*) echo 'Status: ok' ;;
  *"run-as dev.rocket.release "*) echo 'run-as: package not debuggable: dev.rocket.release' >&2; exit 1 ;;
  *"run-as "*Missing*) echo 'rocket: no saved state'; exit 1 ;;
  *"run-as "*Full*) echo 'cp: No space left on device' >&2; exit 1 ;;
  *"dumpsys activity"*) [ ! -e "$ANDROID_HOME/awake" ] || { rm "$ANDROID_HOME/awake"
    printf '* Hist  #0: ActivityRecord{1 u0 dev.rocket.demo/.Main t1}\n  state=PAUSED finishing=false\n'; } ;;
  *" date "*) echo 1700000000.123456789 ;;
  *" logcat "*Broken) echo SECRET; exit 1 ;;
  *" logcat "*) printf -- '--------- beginning of main\nfirst\n{"token": "SECRET"}\n' ;;
esac
"#;

const NO_SCREENSHOT: u64 = 99;

static ONE_CORE_AT_A_TIME: Mutex<()> = Mutex::new(());

struct Setup {
    home: PathBuf,
    core: Child,
    input: Option<ChildStdin>,
    output: BufReader<ChildStdout>,
    received: Receiver<String>,
    _turn: Option<MutexGuard<'static, ()>>,
}

impl Setup {
    fn new(name: &str, answers: Vec<Option<Value>>) -> Self {
        let turn = ONE_CORE_AT_A_TIME.lock().unwrap_or_else(|broken| broken.into_inner());
        Self::in_turn(name, answers, Some(turn))
    }

    fn in_turn(name: &str, answers: Vec<Option<Value>>, turn: Option<MutexGuard<'static, ()>>) -> Self {
        let home = PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join(name);
        let _ = fs::remove_dir_all(&home);
        fs::create_dir_all(home.join("platform-tools")).unwrap();
        let adb = home.join("platform-tools/adb");
        fs::write(&adb, ADB).unwrap();
        fs::set_permissions(&adb, fs::Permissions::from_mode(0o755)).unwrap();
        let aapt = home.join("build-tools/36.0.0/aapt2");
        fs::create_dir_all(aapt.parent().unwrap()).unwrap();
        fs::write(&aapt, "#!/bin/sh\n[ \"$1 $2\" = 'dump packagename' ] && echo \"name.of.$(basename \"$3\")\"\n").unwrap();
        fs::set_permissions(&aapt, fs::Permissions::from_mode(0o755)).unwrap();
        fs::write(home.join("app.apk"), "").unwrap();
        fs::create_dir(home.join("trace")).unwrap();
        fs::write(home.join("trace/77-after.jpg"), "from the last run").unwrap();
        fs::write(home.join("trace/kitchen-after.jpg"), "not ours").unwrap();
        fs::write(home.join("trace/1001-test_old.html"), "from the last run").unwrap();
        fs::write(home.join("trace/notes.html"), "not ours").unwrap();
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        fs::write(home.join("port"), listener.local_addr().unwrap().port().to_string()).unwrap();
        let locked = name == "locked";
        let protocol = match name {
            "other-version" => ",\"protocol\":1".to_string(),
            "old-version" => String::new(),
            _ => format!(",\"protocol\":{}", protocol_of_the_agent()),
        };
        let (sender, received) = channel();
        thread::spawn(move || {
            let mut answers = answers.into_iter();
            for stream in listener.incoming().map_while(Result::ok) {
                let mut writer = stream.try_clone().unwrap();
                let mut lines = BufReader::new(stream).lines().map_while(Result::ok);
                let Some(token) = lines.next() else { continue };
                let _ = sender.send(token);
                let _ = writeln!(writer, r#"{{"ready":true,"sdk":37,"locked":{locked}{protocol}}}"#);
                for line in lines {
                    let request: Value = serde_json::from_str(&line).unwrap();
                    if request["command"] == "screenshot" {
                        let id = &request["id"];
                        let _ = match id.as_u64() {
                            Some(NO_SCREENSHOT) => writeln!(writer, r#"{{"id":{id},"ok":false}}"#),
                            _ => write!(writer, "{{\"id\":{id},\"ok\":true,\"bytes\":4}}\nJP\nG"),
                        };
                        continue;
                    }
                    let _ = sender.send(line);
                    let _ = match answers.next().flatten() {
                        Some(answer) => writeln!(writer, "{answer}"),
                        None => writer.shutdown(Shutdown::Write),
                    };
                }
            }
        });
        let mut core = Command::new(env!("CARGO_BIN_EXE_rocket-core"))
            .arg("--trace")
            .arg(home.join("trace"))
            .env("ANDROID_HOME", &home)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .spawn()
            .unwrap();
        Self {
            input: core.stdin.take(),
            output: BufReader::new(core.stdout.take().unwrap()),
            core,
            home,
            received,
            _turn: turn,
        }
    }

    fn send(&mut self, request: Value) -> Value {
        self.send_bytes(format!("{request}\n").as_bytes())
    }

    fn send_bytes(&mut self, line: &[u8]) -> Value {
        self.write(line);
        self.read()
    }

    fn write(&mut self, line: &[u8]) {
        self.input.as_mut().unwrap().write_all(line).unwrap();
    }

    fn read(&mut self) -> Value {
        let mut line = String::new();
        self.output.read_line(&mut line).unwrap();
        serde_json::from_str(&line).unwrap()
    }

    fn prepare(&mut self) -> String {
        let answer = self.send(json!({"id": 1, "command": "prepare", "agent_apk": self.home.join("app.apk")}));
        assert_eq!(answer, json!({"id": 1, "ok": true, "serial": "PHONE", "sdk": 37}));
        self.received.recv().unwrap()
    }

    fn finish(&mut self) -> (String, Vec<Value>) {
        self.input = None;
        assert!(self.core.wait().unwrap().success());
        let trace = fs::read_to_string(self.home.join("trace/steps.jsonl")).unwrap();
        let steps = trace.lines().map(|line| serde_json::from_str(line).unwrap()).collect();
        (fs::read_to_string(self.home.join("adb.log")).unwrap(), steps)
    }
}

fn protocol_of_the_agent() -> String {
    let examples = fs::File::open(concat!(env!("CARGO_MANIFEST_DIR"), "/../protocol/examples.jsonl")).unwrap();
    let output = Command::new("cksum").stdin(examples).output().unwrap();
    String::from_utf8(output.stdout).unwrap().split(' ').next().unwrap().to_string()
}

impl Drop for Setup {
    fn drop(&mut self) {
        self.input = None;
        let _ = self.core.wait();
    }
}

fn tap(id: u32) -> Value {
    json!({"id": id, "command": "tap", "target": {"role": "button", "name": "Log in"}, "timeout_ms": 5000})
}

#[test]
fn tap_goes_to_the_phone_and_back() {
    let refused = json!({"id": 3, "ok": false, "error": "not_found", "similar": ["Log in to the account"]});
    let mut setup = Setup::new("tap", vec![Some(json!({"id": 2, "ok": true, "read_ms": 5.0})), Some(refused.clone())]);
    let token = setup.prepare();

    assert_eq!(setup.send(tap(2)), json!({"id": 2, "ok": true, "read_ms": 5.0}));
    assert_eq!(setup.send(tap(3)), refused);
    for id in [2, 3] {
        let line = setup.received.recv().unwrap();
        assert_eq!(serde_json::from_str::<Value>(&line).unwrap(), tap(id));
    }

    let (adb, steps) = setup.finish();
    assert_eq!(setup.received.recv().unwrap(), r#"{"command":"stop"}"#);
    assert!(adb.contains(&format!("-e token {token} ")));
    let socket = socket_name(&adb);
    assert!(adb.contains(&format!("-e socket {socket} ")) && !adb.contains(&format!("rocket-{token}")));
    assert!(adb.contains("forward --remove tcp:"));
    assert!(adb.trim_end().ends_with("am force-stop dev.rocket.agent"));
    assert_eq!(steps.len(), 3);
    assert_eq!(steps[1]["step"], 2);
    assert_eq!(steps[1]["target"]["name"], "Log in");
    assert!(steps[1]["duration_ms"].as_f64().unwrap() > 0.0);
    assert_eq!(steps[2]["error"], "not_found");
}

#[test]
fn nobody_can_know_the_name_of_the_socket_in_advance() {
    let names: Vec<String> = ["first-name", "second-name"]
        .iter()
        .map(|folder| {
            let mut setup = Setup::new(folder, vec![]);
            setup.prepare();
            socket_name(&setup.finish().0)
        })
        .collect();
    assert!(names.iter().all(|name| name.starts_with("rocket-") && name.len() == 39), "{names:?}");
    assert_ne!(names[0], names[1]);
}

fn socket_name(adb: &str) -> String {
    let (_, rest) = adb.split_once("forward tcp:0 localabstract:").unwrap();
    rest.lines().next().unwrap().to_string()
}

#[test]
fn screenshots_surround_actions_and_follow_failed_checks() {
    let mut answers = [2, 3, 4, 99].map(|id| Some(json!({"id": id, "ok": true}))).to_vec();
    answers[2] = Some(json!({"id": 4, "ok": false, "error": "not_found", "message": ""}));
    let mut setup = Setup::new("screenshots", answers);
    setup.prepare();
    setup.send(tap(2));
    let check = |id: u32| json!({"id": id, "command": "check", "target": {"role": "text", "name": "x"}, "state": "visible"});
    setup.send(check(3));
    assert_eq!(setup.send(json!({"id": 30, "command": "screenshot"}))["ok"], true);
    assert_eq!(setup.send(json!({"id": 31, "command": "screenshot"}))["ok"], true);
    setup.send(check(4));
    assert_eq!(setup.send(tap(99))["ok"], true);
    let (_, steps) = setup.finish();
    assert!(steps[0]["before"].is_null() && steps[0]["after"].is_null());
    assert_eq!((&steps[1]["before"], &steps[1]["after"]), (&json!("2-before.jpg"), &json!("2-after.jpg")));
    assert!(steps[2]["before"].is_null() && steps[2]["after"].is_null());
    assert_eq!((&steps[3]["before"], &steps[3]["after"]), (&Value::Null, &json!("4-after.jpg")));
    assert!(steps[4]["after"].is_null());
    assert_eq!((&steps[5]["before"], &steps[5]["after"]), (&Value::Null, &json!("6-after.jpg")));
    assert!(steps[6]["before"].is_null() && steps[6]["after"].is_null());
    assert_eq!(fs::read(setup.home.join("trace/2-before.jpg")).unwrap(), b"JP\nG");
    assert_eq!(fs::read_dir(setup.home.join("trace")).unwrap().count(), 8);
    assert!(setup.home.join("trace/kitchen-after.jpg").exists());
}

#[test]
fn lost_connection_never_repeats_a_tap() {
    let mut setup = Setup::new("lost", vec![None]);
    setup.prepare();
    assert_eq!(setup.send(tap(2))["error"], "connection_lost");
    assert_eq!(setup.send(tap(3))["error"], "connection_lost");
    setup.finish();
    assert_eq!(serde_json::from_str::<Value>(&setup.received.recv().unwrap()).unwrap(), tap(2));
    assert!(setup.received.recv_timeout(Duration::from_millis(300)).is_err());
}

#[test]
fn answer_to_another_command_is_not_trusted() {
    let mut setup = Setup::new("wrong_id", vec![Some(json!({"id": 9, "ok": true}))]);
    setup.prepare();
    assert_eq!(setup.send(tap(2))["error"], "connection_lost");
}

#[test]
fn typed_text_stays_out_of_the_trace() {
    let masked = json!({"id": 3, "ok": false, "error": "not_applied", "message": "shows \"SECRET 42\"", "screen": ["SECRET 42"]});
    let missing = json!({"id": 4, "ok": false, "error": "not_found", "message": "no button", "screen": ["SECRET 42"], "similar": ["SECRET 42"]});
    let answers = [json!({"id": 2, "ok": true}), masked.clone(), missing.clone()];
    let mut setup = Setup::new("secret", answers.map(Some).to_vec());
    setup.prepare();
    let fill = |id: u32| json!({"id": id, "command": "fill", "target": {"role": "field", "name": "Code"}, "text": "secret-42"});
    setup.send(fill(2));
    assert!(setup.received.recv().unwrap().contains("secret-42"));
    assert_eq!(setup.send(fill(3)), masked);
    assert_eq!(setup.send(tap(4)), missing);
    let (_, steps) = setup.finish();
    let trace = json!(steps).to_string().to_lowercase();
    assert!(!trace.contains("secret-42") && !trace.contains("secret 42"));
    assert_eq!(steps[2]["error"], "not_applied");
    assert_eq!(steps[3]["message"], "no button");
}

#[test]
fn install_tells_the_name_of_the_app() {
    let mut setup = Setup::new("install", vec![]);
    setup.prepare();
    let answer = setup.send(json!({"id": 2, "command": "install", "apk": setup.home.join("app.apk")}));
    assert_eq!(answer, json!({"id": 2, "ok": true, "app": "name.of.app.apk"}));
}

#[test]
fn app_data_is_cleared_only_on_request() {
    let mut setup = Setup::new("clear", vec![]);
    setup.prepare();
    let app = "dev.rocket.demo";
    let cleared = |setup: &Setup| fs::read_to_string(setup.home.join("adb.log")).unwrap().contains("pm clear");
    assert_eq!(setup.send(json!({"id": 2, "command": "start", "app": app}))["ok"], true);
    assert!(!cleared(&setup));
    assert_eq!(setup.send(json!({"id": 3, "command": "clear_data", "app": app}))["ok"], true);
    assert!(cleared(&setup));
    let (adb, _) = setup.finish();
    assert!(adb.contains(
        "am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n 'dev.rocket.demo/.Main$Home'"
    ));
}

#[test]
fn new_app_data_leaves_the_phone_settings_alone() {
    let mut setup = Setup::new("settings-stay", vec![]);
    setup.prepare();
    let restored = |setup: &Setup| {
        fs::read_to_string(setup.home.join("adb.log")).unwrap().matches("rotation restored").count()
    };
    let before = restored(&setup);
    let app = "dev.rocket.demo";
    for request in [
        json!({"id": 2, "command": "rotate", "orientation": "landscape"}),
        json!({"id": 3, "command": "clear_data", "app": app}),
        json!({"id": 4, "command": "load_state", "app": app, "name": "s1"}),
    ] {
        assert_eq!(setup.send(request)["ok"], true);
    }
    assert_eq!(restored(&setup), before);
    assert_eq!(setup.send(json!({"id": 5, "command": "start", "app": app}))["ok"], true);
    assert_eq!(restored(&setup), before + 1);
}

#[test]
fn a_run_never_touches_the_folder_of_another_run() {
    let mut setup = Setup::new("busy-trace", vec![]);
    setup.prepare();
    let folder = setup.home.join("trace");
    assert!(!folder.join("1001-test_old.html").exists());
    assert!(folder.join("notes.html").exists());
    fs::write(folder.join("001-test_new.html"), "of the first run").unwrap();
    let second = Command::new(env!("CARGO_BIN_EXE_rocket-core"))
        .arg("--trace")
        .arg(&folder)
        .stdin(Stdio::null())
        .output()
        .unwrap();
    assert_eq!(second.status.code(), Some(75));
    assert!(folder.join("001-test_new.html").exists());
    let (_, steps) = setup.finish();
    assert_eq!(steps[0]["command"], "prepare");
}

#[test]
fn two_runs_take_different_phones_and_a_third_waits_for_one() {
    let mut first = Setup::new("first-run", vec![]);
    let mut second = Setup::in_turn("second-run", vec![], None);
    let mut third = Setup::in_turn("third-run", vec![], None);
    let request = |run: &Setup| {
        fs::write(run.home.join("two"), "").unwrap();
        json!({"id": 1, "command": "prepare", "agent_apk": run.home.join("app.apk"), "serial": "PHONE,SECOND"})
    };
    let (one, two, three) = (request(&first), request(&second), request(&third));
    assert_eq!(first.send(one)["serial"], "PHONE");
    assert_eq!(second.send(two)["serial"], "SECOND");
    third.write(format!("{three}\n").as_bytes());
    thread::sleep(Duration::from_millis(500));
    assert!(!fs::read_to_string(third.home.join("adb.log")).unwrap_or_default().contains("install"));
    second.finish();
    assert_eq!(third.read()["serial"], "SECOND");
}

#[test]
fn a_state_is_saved_only_after_the_app_wrote_everything_down() {
    let mut setup = Setup::new("save-state", vec![]);
    setup.prepare();
    fs::write(setup.home.join("awake"), "").unwrap();
    let app = "dev.rocket.demo";
    assert_eq!(setup.send(json!({"id": 2, "command": "save_state", "app": app, "name": "s1"}))["ok"], true);
    assert_eq!(setup.send(json!({"id": 3, "command": "load_state", "app": app, "name": "s1"}))["ok"], true);
    let (adb, _) = setup.finish();
    let after_home = adb.split("KEYCODE_HOME").nth(1).unwrap();
    let steps = ["dumpsys activity", "dumpsys activity", "force-stop dev.rocket.demo", "cp -a", "force-stop dev.rocket.demo", "rocket-state/s1/*", "am start"];
    let mut rest = after_home;
    for step in steps {
        rest = rest.split_once(step).unwrap_or_else(|| panic!("{step} is late or missing:\n{adb}")).1;
    }
    assert!(!adb.contains("pm clear"));
}

#[test]
fn a_state_that_cannot_be_used_is_explained() {
    let mut setup = Setup::new("bad-state", vec![]);
    setup.prepare();
    let mut ask = |command: &str, app: &str, name: &str| {
        setup.send(json!({"id": 2, "command": command, "app": app, "name": name}))["error"].clone()
    };
    assert_eq!(ask("save_state", "dev.rocket.release", "s1"), "not_debuggable");
    assert_eq!(ask("load_state", "dev.rocket.release", "s1"), "not_debuggable");
    assert_eq!(ask("load_state", "dev.rocket.demo", "Missing"), "no_state");
    assert_eq!(ask("save_state", "dev.rocket.demo", "Full"), "state_failed");
    assert_eq!(ask("save_state", "dev.rocket.demo", "../x"), "bad_state_name");
    let (adb, _) = setup.finish();
    assert!(!adb.contains("am start -W"));
    assert_eq!(adb.matches("force-stop dev.rocket.demo").count(), 1);
    assert!(!adb.contains("force-stop dev.rocket.release"));
}

#[test]
fn the_page_inspector_gets_elements_and_they_stay_out_of_the_trace() {
    let seen = json!({"id": 2, "ok": true, "elements": [{"text": "SECRET"}]});
    let shot = json!({"id": 3, "ok": true, "image": "SECRET"});
    let tap = json!({"id": 4, "ok": true, "point": [5, 6]});
    let mut setup = Setup::new("inspect", vec![Some(seen.clone()), Some(shot.clone()), Some(tap)]);
    setup.prepare();
    assert_eq!(setup.send(json!({"id": 2, "command": "inspect", "x": 1, "y": 2})), seen);
    assert_eq!(setup.send(json!({"id": 3, "command": "capture", "preview": true})), shot);
    setup.send(json!({"id": 4, "command": "tap", "target": {"role": "button"}}));
    let (_, steps) = setup.finish();
    assert!(!json!(steps).to_string().contains("SECRET"));
    assert_eq!(steps[3]["point"], json!([5, 6]));
}

#[test]
fn a_locked_phone_is_named_and_the_agent_is_stopped() {
    let mut setup = Setup::new("locked", vec![]);
    let answer = setup.send(json!({"id": 1, "command": "prepare", "agent_apk": setup.home.join("app.apk")}));
    assert_eq!(answer["error"], "device_locked");
    assert_eq!(setup.send(tap(2))["error"], "not_prepared");
    let (adb, _) = setup.finish();
    assert!(adb.contains("forward --remove tcp:"));
}

#[test]
fn a_core_and_an_agent_of_different_builds_do_not_work_together() {
    for name in ["other-version", "old-version"] {
        let mut setup = Setup::new(name, vec![]);
        let answer = setup.send(json!({"id": 1, "command": "prepare", "agent_apk": setup.home.join("app.apk")}));
        assert_eq!(answer["error"], "version_mismatch", "{answer}");
        assert_eq!(setup.send(tap(2))["error"], "not_prepared");
        let (adb, _) = setup.finish();
        assert!(adb.contains("forward --remove tcp:"));
    }
}

#[test]
fn a_link_opens_in_the_app_and_stays_out_of_the_trace() {
    let mut setup = Setup::new("link", vec![]);
    setup.prepare();
    let mut open = |app: &str, link: &str| setup.send(json!({"id": 2, "command": "open_link", "app": app, "link": link}));
    assert_eq!(open("dev.rocket.demo", "shop://cart?a='$(reboot)'&code=SECRET")["ok"], true);
    assert_eq!(open("dev.rocket.demo", "cart")["error"], "bad_link");
    for (app, error) in [
        ("dev.rocket.missing", "link_not_opened"),
        ("dev.rocket.broken", "link_not_opened"),
        ("dev.rocket.slow", "start_failed"),
        ("dev.rocket.offline", "adb_failed"),
    ] {
        let answer = open(app, "shop://cart");
        assert_eq!(answer["error"], error, "{app}");
        assert!(!answer.to_string().contains("SECRET"));
    }
    let (adb, steps) = setup.finish();
    assert!(adb.contains(r"-p dev.rocket.demo -d 'shop://cart?a='\''$(reboot)'\''&code=SECRET' 2>&1; true"), "{adb}");
    assert!(!adb.contains("force-stop dev.rocket.demo"));
    assert!(!json!(steps).to_string().contains("SECRET"));
}

#[test]
fn a_turned_screen_comes_back_before_the_next_start_and_at_the_end() {
    let mut setup = Setup::new("rotate", vec![]);
    setup.prepare();
    let rotate = |setup: &mut Setup, side: &str| setup.send(json!({"id": 2, "command": "rotate", "orientation": side}));
    let start = json!({"id": 3, "command": "start", "app": "dev.rocket.demo"});
    assert_eq!(rotate(&mut setup, "landscape")["ok"], true);
    assert_eq!(rotate(&mut setup, "portrait")["ok"], true);
    assert_eq!(setup.send(start.clone())["ok"], true);
    assert_eq!(setup.send(start)["ok"], true);
    fs::write(setup.home.join("portrait-only"), "").unwrap();
    assert_eq!(rotate(&mut setup, "landscape")["error"], "not_rotated");
    assert_eq!(rotate(&mut setup, "sideways")["error"], "bad_request");
    let (adb, _) = setup.finish();
    let wanted = ["user_rotation 1", "user_rotation 0", "rotation restored", "force-stop dev.rocket.demo"];
    let seen: Vec<&str> = adb.lines().filter_map(|line| wanted.into_iter().find(|part| line.ends_with(part))).collect();
    let [wide, tall, back, stop] = wanted;
    assert_eq!(seen, [back, wide, tall, back, stop, stop, wide, back]);
}

#[test]
fn a_phone_that_refuses_to_turn_is_named_and_the_run_goes_on() {
    let mut setup = Setup::new("no-rotation", vec![]);
    setup.prepare();
    fs::write(setup.home.join("no-rotation"), "").unwrap();
    assert_eq!(setup.send(json!({"id": 2, "command": "rotate", "orientation": "landscape"}))["error"], "rotation_failed");
    assert_eq!(setup.send(json!({"id": 3, "command": "start", "app": "dev.rocket.demo"}))["ok"], true);
}

#[test]
fn a_location_that_is_stuck_does_not_keep_the_screen_turned() {
    let mut setup = Setup::new("stuck-and-turned", vec![]);
    setup.prepare();
    assert_eq!(setup.send(json!({"id": 2, "command": "rotate", "orientation": "landscape"}))["ok"], true);
    for mark in ["cut", "stuck"] {
        fs::write(setup.home.join(mark), "").unwrap();
    }
    assert_eq!(setup.send(json!({"id": 3, "command": "set_location", "latitude": 1.0, "longitude": 2.0}))["ok"], true);
    assert_eq!(setup.send(json!({"id": 4, "command": "start", "app": "dev.rocket.demo"}))["error"], "location_failed");
    let adb = fs::read_to_string(setup.home.join("adb.log")).unwrap();
    assert_eq!(adb.matches("rotation restored").count(), 2);
}

#[test]
fn an_open_app_comes_back_without_a_restart() {
    let mut setup = Setup::new("open", vec![]);
    setup.prepare();
    assert_eq!(
        setup.send(json!({"id": 2, "command": "open", "app": "dev.rocket.demo"}))["ok"],
        true
    );
    assert_eq!(
        setup.send(json!({"id": 3, "command": "open", "app": "dev.rocket.missing"}))["error"],
        "app_not_found"
    );
    let (adb, _) = setup.finish();
    assert!(adb.contains("-n 'dev.rocket.demo/.Main$Home'"));
    assert!(!adb.contains("force-stop dev.rocket.demo") && !adb.contains("pm clear"));
}

#[test]
fn scrolling_reaches_the_phone_and_its_answer_comes_back() {
    let commands = [
        json!({"id": 2, "command": "scroll", "direction": "up", "distance": 0.5, "timeout_ms": 5000}),
        json!({"id": 3, "command": "scroll_to_end", "direction": "down", "timeout_ms": 5000}),
        json!({"id": 4, "command": "wait_still", "timeout_ms": 5000}),
    ];
    let answers = commands.each_ref().map(|sent| Some(json!({"id": sent["id"], "ok": true, "moved": false}))).to_vec();
    let mut setup = Setup::new("scroll", answers);
    setup.prepare();
    for sent in commands {
        assert_eq!(setup.send(sent.clone())["moved"], false);
        assert_eq!(serde_json::from_str::<Value>(&setup.received.recv().unwrap()).unwrap(), sent);
    }
}

#[test]
fn permissions_are_given_and_taken_by_name() {
    let mut setup = Setup::new("permission", vec![]);
    setup.prepare();
    let mut ask = |app: &str, permission: &str, allow: bool| {
        setup.send(json!({"id": 2, "command": "permission", "app": app, "permission": permission, "allow": allow}))
    };
    assert_eq!(ask("dev.rocket.demo", "android.permission.CAMERA", true)["ok"], true);
    assert_eq!(ask("dev.rocket.demo", "android.permission.CAMERA", false)["ok"], true);
    assert_eq!(
        ask("dev.rocket.refused", "android.permission.CAMERA", true)["error"],
        "permission_failed"
    );
    assert_eq!(ask("dev.rocket.demo", "a;reboot", true)["error"], "bad_app_name");
    let (adb, _) = setup.finish();
    assert!(adb.contains("pm grant dev.rocket.demo android.permission.CAMERA"));
    assert!(adb.contains("pm revoke dev.rocket.demo android.permission.CAMERA"));
    assert!(!adb.contains("reboot"));
}

#[test]
fn a_location_lasts_until_the_next_start() {
    let mut setup = Setup::new("location", vec![]);
    setup.prepare();
    let go = |setup: &mut Setup, latitude: f64, longitude: f64| {
        setup.send(json!({"id": 2, "command": "set_location", "latitude": latitude, "longitude": longitude}))
    };
    let start = json!({"id": 3, "command": "start", "app": "dev.rocket.demo"});
    assert_eq!(go(&mut setup, 55.7558, 37.6173)["ok"], true);
    assert_eq!(go(&mut setup, -41.0, 0.0000001)["ok"], true);
    assert_eq!(go(&mut setup, 91.0, 0.0)["error"], "bad_location");
    assert_eq!(go(&mut setup, 0.0, -180.1)["error"], "bad_location");
    assert_eq!(setup.send(start.clone())["ok"], true);
    assert_eq!(go(&mut setup, 1.0, 2.0)["ok"], true);
    let (adb, _) = setup.finish();
    let wanted = ["point ", "location restored", "force-stop dev.rocket.demo"];
    let seen: Vec<&str> = adb.lines().filter(|line| wanted.iter().any(|part| line.contains(part))).collect();
    assert_eq!(
        seen,
        [
            "point 55.7558,37.6173",
            "point -41,0.0000001",
            "location restored",
            "-s PHONE shell am force-stop dev.rocket.demo",
            "point 1,2",
            "location restored",
        ]
    );
}

#[test]
fn test_photos_are_removed_before_the_next_start_and_at_the_end() {
    let mut setup = Setup::new("photos", vec![]);
    setup.prepare();
    for name in ["car.jpg", "car.gif", "car", "car.a b"] {
        fs::write(setup.home.join(name), "").unwrap();
    }
    let add = |setup: &mut Setup, name: &str| {
        setup.send(json!({"id": 2, "command": "add_photo", "photo": setup.home.join(name)}))
    };
    let start = json!({"id": 3, "command": "start", "app": "dev.rocket.demo"});
    assert_eq!(setup.send(start.clone())["ok"], true);
    assert_eq!(add(&mut setup, "car.jpg")["ok"], true);
    assert_eq!(setup.send(start.clone())["ok"], true);
    assert_eq!(setup.send(start)["ok"], true);
    for (name, error) in [("car.gif", "photo_failed"), ("car", "bad_photo"), ("car.a b", "bad_photo"), ("no.jpg", "file_not_found")] {
        assert_eq!(add(&mut setup, name)["error"], error, "{name}");
    }
    let (adb, _) = setup.finish();
    let seen: Vec<&str> = adb
        .lines()
        .filter_map(|line| ["for photo in", " push ", "force-stop dev.rocket.demo"].into_iter().find(|part| line.contains(part)))
        .collect();
    let (clean, push, stop) = ("for photo in", " push ", "force-stop dev.rocket.demo");
    assert_eq!(seen, [clean, stop, push, clean, stop, stop, push, clean]);
}

#[test]
fn a_location_that_did_not_come_back_is_repaired_or_named() {
    let mut setup = Setup::new("repair", vec![]);
    setup.prepare();
    let start = json!({"id": 3, "command": "start", "app": "dev.rocket.demo"});
    let go = json!({"id": 2, "command": "set_location", "latitude": 1.0, "longitude": 2.0});
    let repaired = |setup: &Setup| {
        let log = fs::read_to_string(setup.home.join("adb.log")).unwrap();
        log.lines().filter(|line| *line == "location repaired").count()
    };
    assert_eq!(repaired(&setup), 1);
    fs::write(setup.home.join("cut"), "").unwrap();
    assert_eq!(setup.send(go.clone())["ok"], true);
    assert_eq!(setup.send(start.clone())["ok"], true);
    assert_eq!(repaired(&setup), 2);
    fs::write(setup.home.join("stuck"), "").unwrap();
    assert_eq!(setup.send(go)["ok"], true);
    assert_eq!(setup.send(start)["error"], "location_failed");
}

#[test]
fn a_phone_that_refuses_a_location_is_named() {
    let mut setup = Setup::new("no-location", vec![]);
    setup.prepare();
    fs::write(setup.home.join("no-location"), "").unwrap();
    let request = json!({"id": 2, "command": "set_location", "latitude": 1.0, "longitude": 2.0});
    assert_eq!(setup.send(request)["error"], "location_failed");
}

#[test]
fn logs_begin_with_the_start_of_the_app_and_stay_out_of_the_trace() {
    let mut setup = Setup::new("logs", vec![]);
    setup.prepare();
    let mut ask = |tag: &str| setup.send(json!({"id": 2, "command": "logs", "tag": tag}));
    assert_eq!(ask("Shop")["error"], "app_not_started");
    assert_eq!(ask("Shop;reboot")["error"], "bad_log_tag");
    setup.send(json!({"id": 3, "command": "start", "app": "dev.rocket.demo"}));
    assert_eq!(
        setup.send(json!({"id": 4, "command": "logs", "tag": "Shop"})),
        json!({"id": 4, "ok": true, "logs": ["first", "{\"token\": \"SECRET\"}"]})
    );
    let broken = setup.send(json!({"id": 5, "command": "logs", "tag": "Broken"}));
    assert_eq!(broken["error"], "logs_failed");
    assert!(!broken.to_string().contains("SECRET"));
    let (adb, steps) = setup.finish();
    assert!(adb.contains("logcat -d -v raw -T 1700000000.123456789 -s Shop\n"));
    assert!(!adb.contains("reboot"));
    assert!(!json!(steps).to_string().contains("SECRET"));
}

#[test]
fn what_is_read_from_the_screen_stays_out_of_the_trace() {
    let found = json!({"id": 2, "ok": true, "element": {"value": "SECRET"}});
    let listed = json!({"id": 3, "ok": true, "elements": [{"value": "SECRET"}]});
    let wrong = json!({"id": 4, "ok": false, "error": "wrong_state", "message": "is SECRET", "actual": "SECRET"});
    let copied = json!({"id": 5, "ok": true, "clipboard": "SECRET"});
    let image = json!({"id": 6, "ok": true, "image": "SECRET"});
    let answers = [&found, &listed, &wrong, &copied, &image]
        .map(|answer| Some(answer.clone()))
        .to_vec();
    let mut setup = Setup::new("read", answers);
    setup.prepare();
    let target = json!({"role": "field", "name": "Code"});
    assert_eq!(setup.send(json!({"id": 2, "command": "find", "target": target})), found);
    assert_eq!(
        setup.send(json!({"id": 3, "command": "find_all", "target": target})),
        listed
    );
    let check = json!({"id": 4, "command": "check", "target": target, "state": "value", "text": "SECRET"});
    assert_eq!(setup.send(check), wrong);
    assert_eq!(setup.send(json!({"id": 5, "command": "get_clipboard"})), copied);
    assert_eq!(setup.send(json!({"id": 6, "command": "capture"})), image);
    let (_, steps) = setup.finish();
    assert_eq!(steps.len(), 6);
    assert!(!json!(steps).to_string().contains("SECRET"));
    assert_eq!(steps[3]["error"], "wrong_state");
}

#[test]
fn failed_starts_are_named_and_keep_the_data_of_a_missing_app() {
    let mut setup = Setup::new("failed_start", vec![]);
    setup.prepare();
    for (app, error) in [
        ("dev.rocket.missing", "app_not_found"),
        ("dev.rocket.locked", "clear_failed"),
        ("dev.rocket.refused", "clear_failed"),
        ("dev.rocket.broken", "start_failed"),
    ] {
        let answer = setup.send(json!({"id": 2, "command": "clear_data", "app": app}));
        assert_eq!(answer["error"], error, "{app}");
    }
    let (adb, _) = setup.finish();
    assert!(!adb.contains("pm clear dev.rocket.missing"));
}

#[test]
fn broken_adb_is_not_a_missing_phone() {
    let mut setup = Setup::new("broken_adb", vec![]);
    fs::write(setup.home.join("broken"), "").unwrap();
    let answer = setup.send(json!({"id": 1, "command": "prepare", "agent_apk": "app.apk"}));
    assert_eq!(answer["error"], "adb_failed");
    assert!(answer["message"].as_str().unwrap().contains("daemon"));
}

#[test]
fn commands_before_prepare_and_broken_lines_get_an_answer() {
    let mut setup = Setup::new("early", vec![]);
    assert_eq!(setup.send(tap(1))["error"], "not_prepared");
    assert_eq!(setup.send(json!({"id": 2, "command": "fly"}))["error"], "bad_request");
    assert_eq!(setup.send_bytes(b"\xff\n")["error"], "bad_request");
    assert_eq!(setup.send(tap(3))["error"], "not_prepared");
}
