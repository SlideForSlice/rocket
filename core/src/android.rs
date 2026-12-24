use std::collections::hash_map::RandomState;
use std::env;
use std::fs::{File, TryLockError};
use std::hash::{BuildHasher, Hasher};
use std::io::{self, BufRead, BufReader, Read, Write};
use std::path::{Path, PathBuf};
use std::process::{Child, ChildStdin, Command, Output, Stdio};
use std::sync::mpsc::{Receiver, channel};
use std::thread;
use std::time::{Duration, Instant};

use serde_json::json;

use crate::agent::AgentLink;
use crate::platform::Platform;
use crate::protocol::{Failure, Fields, Orientation, PROTOCOL, Request, Theme};

const AGENT: &str = "dev.rocket.agent";
const ADB_TIMEOUT: Duration = Duration::from_secs(30);
const INSTALL_TIMEOUT: Duration = Duration::from_secs(180);
const AGENT_START_TIMEOUT: Duration = Duration::from_secs(15);
const APP_STOP_TIMEOUT: Duration = Duration::from_secs(5);
const DEVICE_BUSY_TIMEOUT: Duration = Duration::from_secs(10);
const LOCATION_TIMEOUT: Duration = Duration::from_secs(15);
const LOCATION_READY: &str = "rocket: location is set";
const SHOW_LOCATION: &str = r#"
trap '' HUP PIPE
saved=/data/local/tmp/rocket-location
was=$(cmd location is-location-enabled)
each() { for name in gps network; do cmd location providers "$1" $name $2 $3 </dev/null || return 1; done; }
{ [ "$was" = true ] || [ "$was" = false ]; } && echo "$was" > $saved &&
  cmd location set-location-enabled true &&
  appops set com.android.shell android:mock_location allow &&
  each add-test-provider && each set-test-provider-enabled true &&
  while read -r -t 1 next; result=$?; [ $result -ne 1 ]; do
    [ $result -ne 0 ] || point=$next
    if [ -n "$point" ] && each set-test-provider-location --location "$point"; then
      [ $result -ne 0 ] || echo "rocket: location is set"
    elif [ $result -eq 0 ]; then
      break
    fi
  done
"#;
const RESTORE_LOCATION: &str = r#"
saved=/data/local/tmp/rocket-location
[ ! -e $saved ] || {
  for name in gps network; do cmd location providers remove-test-provider $name </dev/null; done
  appops set com.android.shell android:mock_location default
  cmd location set-location-enabled "$(cat $saved)" && rm $saved
}
"#;
const NETWORK_TIMEOUT: Duration = Duration::from_secs(60);
const ROTATION_TIMEOUT: Duration = Duration::from_secs(5);
const ROTATE: &str = r#"
saved=/data/local/tmp/rocket-rotation
if [ ! -s $saved ]; then
  echo "$(settings get system accelerometer_rotation) $(settings get system user_rotation)" > $saved
  settings put system accelerometer_rotation 0 || { rm $saved; exit 1; }
fi
settings put system accelerometer_rotation 0 && settings put system user_rotation "#;
const RESTORE_ROTATION: &str = r#"
saved=/data/local/tmp/rocket-rotation
back() { if [ "$2" = null ]; then settings delete system $1; else settings put system $1 "$2"; fi; }
[ ! -s $saved ] || { read -r auto side < $saved && back user_rotation "$side" && back accelerometer_rotation "$auto" && rm $saved; }
"#;
/// Every changed setting leaves a file with the command that brings it back, so even a killed run can be cleaned up.
const RESTORE_SETTINGS: &str = r#"
failed=0
for saved in /data/local/tmp/rocket-undo-*; do
  [ ! -e "$saved" ] || { sh "$saved" </dev/null && rm "$saved"; } || failed=1
done
[ $failed = 0 ]
"#;
const ONLINE: &str = r#"online() { dumpsys connectivity | grep -q "Active default network: [0-9]"; }
wait_for() { tries=0; until $1; do tries=$((tries + 1)); [ $tries -lt $2 ] || return 1; sleep 0.2; done; }
"#;
const GO_OFFLINE: &str = r#"
offline() { ! online; }
undo=/data/local/tmp/rocket-undo-network
if [ ! -s $undo ]; then
  back=true
  case "$(settings get global wifi_on)" in 1|2) back="svc wifi enable";; esac
  sim=$(settings get global multi_sim_data_call)
  data=$(settings get global mobile_data$sim)
  case "$data" in 0|1) ;; *) data=$(settings get global mobile_data);; esac
  [ "$data" != 1 ] || back="$back && svc data enable"
  ! online || back="$back && { wait_for online 150 || true; }"
  echo "$functions
$back" > $undo
fi
svc wifi disable && svc data disable && wait_for offline 50 || { echo "still online"; exit 1; }
"#;
const GO_ONLINE: &str = "undo=/data/local/tmp/rocket-undo-network; [ ! -s $undo ] || { sh $undo && rm $undo; }";
const SET_THEME: &str = r#"
undo=/data/local/tmp/rocket-undo-theme
was=$(cmd uimode night) && was=${was#Night mode: } || exit 1
case "$was" in *[!a-z_]*|"") echo "$was"; exit 1;; esac
[ -s $undo ] || echo "cmd uimode night $was" > $undo
cmd uimode night "#;
const SET_LANGUAGE: &str = r#"
was=$(cmd locale get-app-locales $app --user 0) || exit 1
was=${was##*[}; was=${was%%]*}
case "$was" in *[!A-Za-z0-9,-]*) echo "$was"; exit 1;; esac
undo=/data/local/tmp/rocket-undo-language-$app
[ -s $undo ] || echo "[ -z \"\$(pm path $app)\" ] || cmd locale set-app-locales $app --user 0 --locales '$was'" > $undo
cmd locale set-app-locales $app --user 0 --locales $language
"#;
const ALLOW_NOTIFICATIONS: &str = r#"
listener=dev.rocket.agent/dev.rocket.agent.Notifications
echo "cmd notification disallow_listener $listener && { appops set dev.rocket.agent RECEIVE_SENSITIVE_NOTIFICATIONS default >/dev/null 2>&1 || true; }" > /data/local/tmp/rocket-undo-notifications
appops set dev.rocket.agent RECEIVE_SENSITIVE_NOTIFICATIONS allow >/dev/null 2>&1
cmd notification allow_listener $listener
"#;
const VIDEO: &str = "/data/local/tmp/rocket-video.mp4";
const STOP_RECORDER: &str = "pkill -l INT -f 'screenrecord.*rocket-vide[o]'; true";
const VIDEO_BITS: &str = "4000000";
const VIDEO_TIMEOUT: Duration = Duration::from_secs(10);
const PHOTOS: &str = "/sdcard/Pictures/rocket-test-photo-";
const REMOVE_PHOTOS: &str = r#"for photo in /sdcard/Pictures/rocket-test-photo-*; do
  [ ! -e "$photo" ] || { rm "$photo" && content call --uri content://media --method scan_file --arg "$photo"; }
done"#;
const STATES: &str = "rocket-state";
const NO_SAVED_STATE: &str = "rocket: no saved state";

#[derive(Default)]
pub struct Android {
    session: Option<Session>,
}

struct Session {
    device: Device,
    agent: Child,
    port: Option<u16>,
    link: Option<AgentLink>,
    app_started_at: Option<String>,
    location: Option<Location>,
    has_photos: bool,
    is_rotated: bool,
    has_settings: bool,
    sees_notifications: bool,
    video: Option<Child>,
}

struct Location {
    shell: Child,
    points: Option<ChildStdin>,
    answers: Receiver<String>,
}

struct Device {
    adb: PathBuf,
    serial: String,
    _lock: File,
}

impl Platform for Android {
    fn prepare(&mut self, agent: &Path, serial: Option<&str>) -> Result<Fields, Failure> {
        self.session = None;
        let device = Device::find(serial)?;
        device.install(agent)?;
        let _ = device.shell(&["cmd", "package", "compile", "-m", "speed", "-f", AGENT]);
        [
            device.restore_location(),
            device.remove_photos(),
            device.restore_rotation(),
            device.restore_settings(),
            device.remove_video(),
        ]
            .into_iter()
            .collect::<Result<(), Failure>>()?;
        device.shell(&["input", "keyevent", "KEYCODE_WAKEUP"])?;
        let serial = device.serial.clone();
        let _ = device.shell(&["wm", "dismiss-keyguard"]);
        let (session, greeting) = Session::open(device)?;
        if greeting.get("protocol") != Some(&json!(PROTOCOL)) {
            let other = greeting.get("protocol").map_or("an older one".to_string(), |protocol| protocol.to_string());
            return Err(Failure::new("version_mismatch", format!("the core speaks protocol {PROTOCOL}, the agent {other}")));
        }
        if greeting.get("locked") == Some(&json!(true)) {
            return Err(Failure::new("device_locked", format!("{serial}: unlock the screen")));
        }
        self.session = Some(session);
        Ok(Fields::from_iter([
            ("serial".into(), json!(serial)),
            ("sdk".into(), json!(greeting.get("sdk"))),
        ]))
    }

    fn install(&mut self, app: &Path) -> Result<Fields, Failure> {
        self.session()?.device.install(app)?;
        let name = package_name(app).map(|name| ("app".into(), json!(name)));
        Ok(Fields::from_iter(name))
    }

    fn start(&mut self, app: &str) -> Result<(), Failure> {
        let session = self.session()?;
        session.restore_phone()?;
        let device = &session.device;
        let activity = device.launcher(app)?;
        device.shell(&["am", "force-stop", app])?;
        session.app_started_at = Some(device.shell(&["date", "+%s.%N"])?);
        device.launch(app, &activity)
    }

    fn clear_data(&mut self, app: &str) -> Result<(), Failure> {
        let session = self.session()?;
        let device = &session.device;
        let activity = device.launcher(app)?;
        device.shell(&["am", "force-stop", app])?;
        session.app_started_at = Some(device.shell(&["date", "+%s.%N"])?);
        let output = device
            .shell(&["pm", "clear", app])
            .map_err(|failure| Failure::new("clear_failed", format!("{app}: {}", failure.message)))?;
        if output != "Success" {
            return Err(Failure::new("clear_failed", format!("{app}: {output}")));
        }
        device.launch(app, &activity)
    }

    fn open(&mut self, app: &str) -> Result<(), Failure> {
        let device = &self.session()?.device;
        let activity = device.launcher(app)?;
        device.launch(app, &activity)
    }

    fn open_link(&mut self, app: &str, link: &str) -> Result<(), Failure> {
        let device = &self.session()?.device;
        check_package(app)?;
        check_link(link)?;
        let link = format!("'{}'", link.replace('\'', r"'\''"));
        // Android repeats the link in its answer, and a link may carry a one-time code, so the answer is not shown.
        let view = ["am", "start", "-W", "-a", "android.intent.action.VIEW", "-c", "android.intent.category.BROWSABLE"];
        let output = device.shell(&[&view[..], &["-p", app, "-d", &link, "2>&1; true"]].concat())?;
        if output.contains("Status: ok") {
            return Ok(());
        }
        if output.contains("Status: timeout") {
            return Err(Failure::new("start_failed", format!("{app} opens the link for too long")));
        }
        Err(Failure::new("link_not_opened", format!("{app} has no screen for this link")))
    }

    fn rotate(&mut self, orientation: Orientation) -> Result<(), Failure> {
        let session = self.session()?;
        let device = &session.device;
        let wide = orientation == Orientation::Landscape;
        let natural = device.is_wide("init")?;
        let side = if natural == wide { "0" } else { "1" };
        device
            .shell(&[&format!("{ROTATE}{side}")])
            .map_err(|failure| Failure::new("rotation_failed", failure.message))?;
        session.is_rotated = true;
        let deadline = Instant::now() + ROTATION_TIMEOUT;
        while device.is_wide("cur")? != wide {
            if Instant::now() >= deadline {
                return Err(Failure::new("not_rotated", "the app on the screen keeps its own orientation"));
            }
            thread::sleep(Duration::from_millis(50));
        }
        Ok(())
    }

    fn permission(&mut self, app: &str, permission: &str, allow: bool) -> Result<(), Failure> {
        let device = &self.session()?.device;
        check_package(app)?;
        check_package(permission)?;
        let action = if allow { "grant" } else { "revoke" };
        device
            .shell(&["pm", action, app, permission])
            .map_err(|failure| Failure::new("permission_failed", format!("{app} {permission}: {}", failure.message)))?;
        Ok(())
    }

    fn set_location(&mut self, latitude: f64, longitude: f64) -> Result<(), Failure> {
        let session = self.session()?;
        if !(-90.0..=90.0).contains(&latitude) || !(-180.0..=180.0).contains(&longitude) {
            return Err(Failure::new("bad_location", format!("{latitude}, {longitude} is not on Earth")));
        }
        if session.location.is_none() {
            session.location = Some(Location::start(&session.device)?);
        }
        let point = format!("{latitude},{longitude}");
        if session.location.as_mut().is_some_and(|location| location.show(&point)) {
            return Ok(());
        }
        session.restore_phone()?;
        Err(Failure::new("location_failed", "the phone has no working `cmd location providers`"))
    }

    fn add_photo(&mut self, photo: &Path) -> Result<(), Failure> {
        let session = self.session()?;
        if !photo.is_file() {
            return Err(Failure::new("file_not_found", photo.display().to_string()));
        }
        let kind = photo.extension().and_then(|kind| kind.to_str()).unwrap_or_default();
        if kind.is_empty() || !kind.chars().all(|c| c.is_ascii_alphanumeric()) {
            return Err(Failure::new("bad_photo", format!("{} has no usual extension", photo.display())));
        }
        session.has_photos = true;
        let place = format!("{PHOTOS}{}.{kind}", new_token());
        session.device.adb(&["push", &photo.to_string_lossy(), &place], ADB_TIMEOUT)?;
        let script = format!(
            "touch -t 203701010000 {place} && content call --uri content://media --method scan_file --arg {place}"
        );
        let answer = session.device.shell(&[&script])?;
        if !answer.contains("STREAM") {
            return Err(Failure::new("photo_failed", format!("the gallery did not take the photo: {answer}")));
        }
        Ok(())
    }

    fn set_offline(&mut self, offline: bool) -> Result<(), Failure> {
        let session = self.session()?;
        if session.device.serial.contains(':') || session.device.serial.contains("._adb") {
            return Err(Failure::new("wireless_phone", "the phone is connected over the network, connect it with a cable"));
        }
        session.has_settings = true;
        let script = if offline {
            offline_script()
        } else {
            GO_ONLINE.to_string()
        };
        session
            .device
            .adb(&["shell", &script], NETWORK_TIMEOUT)
            .map_err(|failure| Failure::new("network_failed", failure.message))?;
        Ok(())
    }

    fn set_theme(&mut self, theme: Theme) -> Result<(), Failure> {
        let session = self.session()?;
        session.has_settings = true;
        let night = match theme {
            Theme::Dark => "yes",
            Theme::Light => "no",
        };
        session
            .device
            .shell(&[&format!("{SET_THEME}{night}")])
            .map_err(|failure| Failure::new("theme_failed", failure.message))?;
        Ok(())
    }

    fn set_language(&mut self, app: &str, language: &str) -> Result<(), Failure> {
        let session = self.session()?;
        check_package(app)?;
        if language.is_empty() || !language.chars().all(|c| c.is_ascii_alphanumeric() || c == '-') {
            return Err(Failure::new("bad_language", format!("{language:?} is not a language like en or pt-BR")));
        }
        session.has_settings = true;
        session
            .device
            .shell(&[&format!("app={app}; language={language}\n{SET_LANGUAGE}")])
            .map_err(|failure| Failure::new("language_failed", failure.message))?;
        Ok(())
    }

    fn start_video(&mut self) -> Result<(), Failure> {
        let session = self.session()?;
        if session.video.is_some() {
            return Err(Failure::new("video_failed", "the video is already being recorded, by the test itself or by --rocket-video"));
        }
        let size = session.device.half_size()?;
        // Before Android 14 a video cannot be longer than three minutes.
        let record = format!(
            "limit=180; [ $(getprop ro.build.version.sdk) -lt 34 ] || limit=0; \
             exec screenrecord --size {size} --bit-rate {VIDEO_BITS} --time-limit $limit {VIDEO}"
        );
        let video = session
            .device
            .command(&["shell", &record])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .map_err(|error| Failure::new("adb_failed", error.to_string()))?;
        session.video = Some(video);
        Ok(())
    }

    fn stop_video(&mut self, video: &Path) -> Result<(), Failure> {
        let session = self.session()?;
        let Some(mut recorder) = session.video.take() else {
            return Err(Failure::new("video_failed", "no video is being recorded"));
        };
        let device = &session.device;
        let saved = device.stop_recorder(&mut recorder).and_then(|()| {
            device.adb(&["pull", VIDEO, &video.to_string_lossy()], ADB_TIMEOUT)?;
            Ok(())
        });
        device.remove_video()?;
        saved.map_err(|failure| Failure::new("video_failed", failure.message))
    }

    fn allow_notifications(&mut self) -> Result<(), Failure> {
        let session = self.session()?;
        if session.sees_notifications {
            return Ok(());
        }
        session.has_settings = true;
        session
            .device
            .shell(&[ALLOW_NOTIFICATIONS])
            .map_err(|failure| Failure::new("notifications_failed", failure.message))?;
        session.sees_notifications = true;
        Ok(())
    }

    fn stop(&mut self, app: &str) -> Result<(), Failure> {
        let device = &self.session()?.device;
        check_package(app)?;
        device.shell(&["am", "force-stop", app])?;
        Ok(())
    }

    fn save_state(&mut self, app: &str, name: &str) -> Result<(), Failure> {
        let device = &self.session()?.device;
        check_state_name(name)?;
        device.run_as(app, "true")?;
        device.shell(&["input", "keyevent", "KEYCODE_HOME"])?;
        device.wait_until_stopped(app)?;
        device.shell(&["am", "force-stop", app])?;
        let copy = format!("cp -a \"$f\" {STATES}/{name}/ || exit 1");
        let script = format!(
            "umask 077; rm -rf {STATES}/{name}; mkdir -p {STATES}/{name} || exit 1; {}",
            each_file("", &copy)
        );
        device.run_as(app, &script)?;
        Ok(())
    }

    fn load_state(&mut self, app: &str, name: &str) -> Result<(), Failure> {
        let session = self.session()?;
        let device = &session.device;
        check_state_name(name)?;
        let activity = device.launcher(app)?;
        device.run_as(app, &format!("[ -d {STATES}/{name} ] || {{ echo {NO_SAVED_STATE}; exit 1; }}"))?;
        device.shell(&["am", "force-stop", app])?;
        session.app_started_at = Some(device.shell(&["date", "+%s.%N"])?);
        let script = format!(
            "{}; rm -rf cache/*; {}",
            each_file("", "rm -rf \"$f\" || exit 1"),
            each_file(&format!("{STATES}/{name}/"), "cp -a \"$f\" . || exit 1")
        );
        device.run_as(app, &script)?;
        device.launch(app, &activity)
    }

    fn logs(&mut self, tag: &str) -> Result<Fields, Failure> {
        let session = self.session()?;
        check_package(tag).map_err(|_| Failure::new("bad_log_tag", format!("{tag:?} is not a log tag")))?;
        let since = session
            .app_started_at
            .as_deref()
            .ok_or_else(|| Failure::new("app_not_started", "send start first"))?;
        let output = session
            .device
            .shell(&["logcat", "-d", "-v", "raw", "-T", since, "-s", tag])
            .map_err(|_| Failure::new("logs_failed", "logcat did not finish"))?;
        let lines: Vec<&str> = output.lines().filter(|line| !line.starts_with("--------- ")).collect();
        Ok(Fields::from_iter([("logs".into(), json!(lines))]))
    }

    fn ask_agent(&mut self, request: &Request, timeout_ms: u32) -> Result<Fields, Failure> {
        let link = &mut self.session()?.link;
        let answer = link
            .as_mut()
            .ok_or_else(|| Failure::new("connection_lost", "the agent is gone, send prepare again"))?
            .ask(request, timeout_ms);
        if answer.is_err() {
            *link = None;
        }
        answer
    }

    fn screenshot(&mut self, id: u32) -> Option<Vec<u8>> {
        let link = &mut self.session.as_mut()?.link;
        let image = link.as_mut()?.screenshot(id);
        if image.is_err() {
            *link = None;
        }
        image.ok().flatten()
    }
}

impl Android {
    fn session(&mut self) -> Result<&mut Session, Failure> {
        self.session
            .as_mut()
            .ok_or_else(|| Failure::new("not_prepared", "send prepare first"))
    }
}

impl Session {
    fn open(device: Device) -> Result<(Self, Fields), Failure> {
        let token = new_token();
        let socket = format!("rocket-{}", new_token());
        device.shell(&["am", "force-stop", AGENT])?;
        let runner = format!("{AGENT}/{AGENT}.AgentInstrumentation");
        let agent = device
            .command(&["shell", "am", "instrument", "-w", "-r", "-e", "token", &token, "-e", "socket", &socket, &runner])
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .spawn()
            .map_err(|error| Failure::new("adb_failed", error.to_string()))?;
        let mut session = Self {
            device,
            agent,
            port: None,
            link: None,
            app_started_at: None,
            location: None,
            has_photos: false,
            is_rotated: false,
            has_settings: false,
            sees_notifications: false,
            video: None,
        };
        let forwarded = session.device.adb(&["forward", "tcp:0", &format!("localabstract:{socket}")], ADB_TIMEOUT)?;
        let port = forwarded
            .parse()
            .map_err(|_| Failure::new("adb_failed", format!("adb forward answered: {forwarded}")))?;
        session.port = Some(port);
        let greeting = session.connect(port, &token)?;
        Ok((session, greeting))
    }

    fn restore_phone(&mut self) -> Result<(), Failure> {
        let mut results = vec![];
        if let Some(mut video) = self.video.take() {
            results.push(self.device.remove_video());
            let _ = video.kill();
            let _ = video.wait();
        }
        if self.location.take().is_some_and(|mut location| !location.finish()) {
            results.push(self.device.restore_location());
        }
        if self.has_photos {
            let result = self.device.remove_photos();
            self.has_photos = result.is_err();
            results.push(result);
        }
        if self.is_rotated {
            let result = self.device.restore_rotation();
            self.is_rotated = result.is_err();
            results.push(result);
        }
        if self.has_settings {
            let result = self.device.restore_settings();
            self.has_settings = result.is_err();
            self.sees_notifications = false;
            results.push(result);
        }
        results.into_iter().collect()
    }

    fn connect(&mut self, port: u16, token: &str) -> Result<Fields, Failure> {
        let deadline = Instant::now() + AGENT_START_TIMEOUT;
        while Instant::now() < deadline {
            if let Ok(Some(_)) = self.agent.try_wait() {
                let mut output = String::new();
                if let Some(mut stdout) = self.agent.stdout.take() {
                    let _ = stdout.read_to_string(&mut output);
                }
                return Err(Failure::new("agent_not_started", output.trim()));
            }
            if let Ok((link, greeting)) = AgentLink::connect(port, token) {
                self.link = Some(link);
                return Ok(greeting);
            }
            thread::sleep(Duration::from_millis(50));
        }
        Err(Failure::new("agent_not_started", "the agent did not answer in 15 seconds"))
    }
}

impl Drop for Session {
    fn drop(&mut self) {
        let _ = self.restore_phone();
        if let Some(link) = &mut self.link {
            let _ = link.stop();
        }
        if let Some(port) = self.port {
            let _ = self.device.adb(&["forward", "--remove", &format!("tcp:{port}")], ADB_TIMEOUT);
        }
        let _ = self.device.shell(&["am", "force-stop", AGENT]);
        let _ = self.agent.kill();
        let _ = self.agent.wait();
    }
}

impl Location {
    fn start(device: &Device) -> Result<Self, Failure> {
        let mut shell = device
            .command(&["shell", &format!("{SHOW_LOCATION}{RESTORE_LOCATION}")])
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .spawn()
            .map_err(|error| Failure::new("adb_failed", error.to_string()))?;
        let (sender, answers) = channel();
        if let Some(stdout) = shell.stdout.take() {
            thread::spawn(move || {
                BufReader::new(stdout)
                    .lines()
                    .map_while(Result::ok)
                    .take_while(|line| sender.send(line.clone()).is_ok())
                    .count()
            });
        }
        let points = shell.stdin.take();
        Ok(Self { shell, points, answers })
    }

    fn show(&mut self, point: &str) -> bool {
        let sent = self.points.as_mut().is_some_and(|points| writeln!(points, "{point}").is_ok());
        let deadline = Instant::now() + LOCATION_TIMEOUT;
        while sent && let Ok(line) = self.answers.recv_timeout(deadline.saturating_duration_since(Instant::now())) {
            if line == LOCATION_READY {
                return true;
            }
        }
        false
    }

    fn finish(&mut self) -> bool {
        self.points = None;
        let deadline = Instant::now() + LOCATION_TIMEOUT;
        while Instant::now() < deadline {
            if let Ok(Some(status)) = self.shell.try_wait() {
                return status.success();
            }
            thread::sleep(Duration::from_millis(5));
        }
        false
    }
}

impl Drop for Location {
    fn drop(&mut self) {
        let _ = self.shell.kill();
        let _ = self.shell.wait();
    }
}

impl Device {
    fn find(serial: Option<&str>) -> Result<Self, Failure> {
        let adb = find_adb()?;
        let listing = successful(Command::new(&adb).arg("devices"), ADB_TIMEOUT)?;
        let serials = pick_devices(&listing, serial)?;
        let deadline = Instant::now() + DEVICE_BUSY_TIMEOUT;
        loop {
            for serial in &serials {
                if let Some(lock) = lock_device(serial)? {
                    return Ok(Self {
                        adb,
                        serial: serial.clone(),
                        _lock: lock,
                    });
                }
            }
            if Instant::now() >= deadline {
                return Err(Failure::new("device_busy", serials.join(", ")));
            }
            thread::sleep(Duration::from_millis(100));
        }
    }

    fn install(&self, apk: &Path) -> Result<(), Failure> {
        if !apk.is_file() {
            return Err(Failure::new("file_not_found", apk.display().to_string()));
        }
        self.adb(&["install", "-r", &apk.to_string_lossy()], INSTALL_TIMEOUT)
            .map_err(|failure| Failure::new("install_failed", failure.message))?;
        Ok(())
    }

    fn launcher(&self, app: &str) -> Result<String, Failure> {
        check_package(app)?;
        let category = "android.intent.category.LAUNCHER";
        self.shell(&["cmd", "package", "query-activities", "--brief", "-c", category, app])?
            .lines()
            .map(str::trim)
            .find(|line| line.starts_with(&format!("{app}/")))
            .map(str::to_string)
            .ok_or_else(|| {
                Failure::new(
                    "app_not_found",
                    format!("{app} is not installed or has no launcher screen"),
                )
            })
    }

    fn launch(&self, app: &str, activity: &str) -> Result<(), Failure> {
        let activity = format!("'{activity}'");
        let launcher = [
            "-a",
            "android.intent.action.MAIN",
            "-c",
            "android.intent.category.LAUNCHER",
        ];
        let output = self.shell(&[&["am", "start", "-W"][..], &launcher, &["-n", &activity, "2>&1"]].concat())?;
        if output.contains("Status: ok") {
            return Ok(());
        }
        Err(Failure::new("start_failed", format!("{app}: {output}")))
    }

    fn run_as(&self, app: &str, script: &str) -> Result<String, Failure> {
        check_package(app)?;
        let inside = format!("case \"$PWD\" in */{app}) ;; *) exit 1;; esac; {script}");
        self.shell(&["run-as", app, "sh", "-c", &format!("'{inside}'")])
            .map_err(|failure| {
                if failure.message.contains("not debuggable") {
                    return Failure::new("not_debuggable", format!("{app} is not a debug build"));
                }
                if failure.message.contains(NO_SAVED_STATE) {
                    return Failure::new("no_state", format!("{app} has no such saved state"));
                }
                Failure::new("state_failed", format!("{app}: {}", failure.message))
            })
    }

    fn is_wide(&self, size: &str) -> Result<bool, Failure> {
        is_wide(&self.shell(&["dumpsys", "window", "displays"])?, size)
            .ok_or_else(|| Failure::new("rotation_failed", "the phone does not tell the size of its screen"))
    }

    fn restore_location(&self) -> Result<(), Failure> {
        self.shell(&[RESTORE_LOCATION])
            .map_err(|failure| Failure::new("location_failed", format!("the real location is not back: {}", failure.message)))?;
        Ok(())
    }

    fn restore_rotation(&self) -> Result<(), Failure> {
        self.shell(&[RESTORE_ROTATION])
            .map_err(|failure| Failure::new("rotation_failed", format!("the screen did not turn back: {}", failure.message)))?;
        Ok(())
    }

    fn restore_settings(&self) -> Result<(), Failure> {
        self.adb(&["shell", RESTORE_SETTINGS], NETWORK_TIMEOUT)
            .map_err(|failure| Failure::new("settings_failed", format!("a setting of the phone is not back: {}", failure.message)))?;
        Ok(())
    }

    fn half_size(&self) -> Result<String, Failure> {
        half_size(&self.shell(&["dumpsys", "window", "displays"])?)
            .ok_or_else(|| Failure::new("video_failed", "the phone does not tell the size of its screen"))
    }

    fn stop_recorder(&self, recorder: &mut Child) -> Result<(), Failure> {
        let deadline = Instant::now() + VIDEO_TIMEOUT;
        self.shell(&[STOP_RECORDER])?;
        while Instant::now() < deadline {
            if let Ok(Some(_)) = recorder.try_wait() {
                return Ok(());
            }
            thread::sleep(Duration::from_millis(20));
        }
        let _ = recorder.kill();
        let _ = recorder.wait();
        Err(Failure::new("video_failed", "the recorder did not stop"))
    }

    fn remove_video(&self) -> Result<(), Failure> {
        self.shell(&[STOP_RECORDER])?;
        self.shell(&["rm", "-f", VIDEO])?;
        Ok(())
    }

    fn remove_photos(&self) -> Result<(), Failure> {
        self.shell(&[REMOVE_PHOTOS])?;
        Ok(())
    }

    fn wait_until_stopped(&self, app: &str) -> Result<(), Failure> {
        let deadline = Instant::now() + APP_STOP_TIMEOUT;
        while !all_stopped(&self.shell(&["dumpsys", "activity", "activities"])?, app) {
            if Instant::now() >= deadline {
                return Err(Failure::new("state_failed", format!("{app} did not go to the background")));
            }
        }
        Ok(())
    }

    fn shell(&self, arguments: &[&str]) -> Result<String, Failure> {
        self.adb(&[&["shell"][..], arguments].concat(), ADB_TIMEOUT)
    }

    fn adb(&self, arguments: &[&str], limit: Duration) -> Result<String, Failure> {
        successful(&mut self.command(arguments), limit)
    }

    fn command(&self, arguments: &[&str]) -> Command {
        let mut command = Command::new(&self.adb);
        command.args(["-s", &self.serial]).args(arguments);
        command
    }
}

fn successful(command: &mut Command, limit: Duration) -> Result<String, Failure> {
    let output = finish(command, limit)?;
    let stdout = String::from_utf8_lossy(&output.stdout).trim().to_string();
    if output.status.success() {
        return Ok(stdout);
    }
    let stderr = String::from_utf8_lossy(&output.stderr);
    Err(Failure::new("adb_failed", format!("{stdout}\n{stderr}").trim()))
}

fn finish(command: &mut Command, limit: Duration) -> Result<Output, Failure> {
    let failed = |error: io::Error| Failure::new("adb_failed", error.to_string());
    let mut child = command
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(failed)?;
    let stdout = read_in_background(child.stdout.take());
    let stderr = read_in_background(child.stderr.take());
    let deadline = Instant::now() + limit;
    let status = loop {
        if let Some(status) = child.try_wait().map_err(failed)? {
            break status;
        }
        if Instant::now() >= deadline {
            let _ = child.kill();
            let _ = child.wait();
            return Err(Failure::new("adb_failed", format!("adb did not finish in {} s", limit.as_secs())));
        }
        thread::sleep(Duration::from_millis(5));
    };
    Ok(Output {
        status,
        stdout: stdout.join().unwrap_or_default(),
        stderr: stderr.join().unwrap_or_default(),
    })
}

fn read_in_background(stream: Option<impl Read + Send + 'static>) -> thread::JoinHandle<Vec<u8>> {
    thread::spawn(move || {
        let mut bytes = Vec::new();
        if let Some(mut stream) = stream {
            let _ = stream.read_to_end(&mut bytes);
        }
        bytes
    })
}

fn find_adb() -> Result<PathBuf, Failure> {
    let name = format!("adb{}", env::consts::EXE_SUFFIX);
    let path = env::var_os("PATH").unwrap_or_default();
    configured_sdks()
        .map(|sdk| sdk.join("platform-tools"))
        .chain(env::split_paths(&path))
        .chain(default_sdk().map(|sdk| sdk.join("platform-tools")))
        .map(|folder| folder.join(&name))
        .find(|adb| adb.is_file())
        .ok_or_else(|| Failure::new("adb_not_found", "install Android platform-tools or set ANDROID_HOME"))
}

fn configured_sdks() -> impl Iterator<Item = PathBuf> {
    ["ANDROID_HOME", "ANDROID_SDK_ROOT"]
        .into_iter()
        .filter_map(env::var_os)
        .map(PathBuf::from)
}

fn default_sdk() -> Option<PathBuf> {
    env::home_dir().map(|home| home.join("Library/Android/sdk"))
}

fn package_name(apk: &Path) -> Option<String> {
    let name = format!("aapt2{}", env::consts::EXE_SUFFIX);
    let aapt = configured_sdks()
        .chain(default_sdk())
        .filter_map(|sdk| sdk.join("build-tools").read_dir().ok())
        .flatten()
        .filter_map(|version| Some(version.ok()?.path().join(&name)))
        .find(|aapt| aapt.is_file())?;
    successful(Command::new(aapt).args(["dump", "packagename"]).arg(apk), ADB_TIMEOUT).ok()
}

fn lock_device(serial: &str) -> Result<Option<File>, Failure> {
    let name = serial.replace(|c: char| !c.is_ascii_alphanumeric(), "-");
    let path = env::temp_dir().join(format!("rocket-{name}.lock"));
    let failed = |error: io::Error| Failure::new("lock_failed", format!("{}: {error}", path.display()));
    let file = File::options()
        .create(true)
        .append(true)
        .open(&path)
        .map_err(failed)?;
    match file.try_lock() {
        Ok(()) => Ok(Some(file)),
        Err(TryLockError::WouldBlock) => Ok(None),
        Err(TryLockError::Error(error)) => Err(failed(error)),
    }
}

fn pick_devices(listing: &str, wanted: Option<&str>) -> Result<Vec<String>, Failure> {
    let rows: Vec<(&str, &str)> = listing.lines().filter_map(|line| line.split_once('\t')).collect();
    if let Some(wanted) = wanted {
        let ready = |serial: &str| match rows.iter().find(|row| row.0 == serial) {
            Some((_, "device")) => Ok(serial.to_string()),
            Some((_, state)) => Err(Failure::new("device_not_ready", format!("{serial}: {state}"))),
            None => Err(Failure::new("no_device", format!("{serial} is not connected"))),
        };
        return wanted.split(',').map(|serial| ready(serial.trim())).collect();
    }
    let ready: Vec<&str> = rows.iter().filter(|row| row.1 == "device").map(|row| row.0).collect();
    match (ready.as_slice(), rows.first()) {
        ([serial], _) => Ok(vec![serial.to_string()]),
        ([], Some((serial, state))) => Err(Failure::new("device_not_ready", format!("{serial}: {state}"))),
        ([], None) => Err(Failure::new("no_device", "connect a phone and turn on USB debugging")),
        _ => Err(Failure::new("many_devices", format!("choose one by serial: {}", ready.join(", ")))),
    }
}

fn each_file(folder: &str, action: &str) -> String {
    format!(
        "for f in {folder}* {folder}.[!.]*; do case \"$f\" in cache|code_cache|lib|{STATES}) continue;; esac; \
         [ -e \"$f\" ] || [ -L \"$f\" ] || continue; {action}; done"
    )
}

fn all_stopped(activities: &str, app: &str) -> bool {
    let mut lines = activities.lines();
    let record = format!(" {app}/");
    while lines
        .by_ref()
        .any(|line| line.contains("Hist ") && line.contains(&record))
    {
        let state = lines.by_ref().find_map(|line| line.trim().strip_prefix("state="));
        if !state.is_some_and(|state| state.starts_with("STOPPED") || state.starts_with("DESTROYED")) {
            return false;
        }
    }
    true
}

fn is_wide(displays: &str, size: &str) -> Option<bool> {
    let size = displays.split_whitespace().find_map(|word| word.strip_prefix(size)?.strip_prefix('='))?;
    let (width, height) = size.split_once('x')?;
    Some(width.parse::<u32>().ok()? > height.parse::<u32>().ok()?)
}

fn offline_script() -> String {
    format!("functions='{ONLINE}'\n{ONLINE}{GO_OFFLINE}")
}

fn half_size(displays: &str) -> Option<String> {
    let size = displays.split_whitespace().find_map(|word| word.strip_prefix("cur="))?;
    let (width, height) = size.split_once('x')?;
    let half = |side: &str| side.parse::<u32>().ok().map(|side| side / 4 * 2);
    Some(format!("{}x{}", half(width)?, half(height)?))
}

fn check_link(link: &str) -> Result<(), Failure> {
    let scheme = link.split_once(':').map_or("", |(scheme, _)| scheme);
    let valid = scheme.starts_with(|c: char| c.is_ascii_alphabetic())
        && scheme.chars().all(|c| c.is_ascii_alphanumeric() || "+-.".contains(c))
        && !link.chars().any(|c| c.is_control() || c.is_whitespace());
    valid
        .then_some(())
        .ok_or_else(|| Failure::new("bad_link", "a link looks like shop://cart or https://shop.com/cart"))
}

fn check_package(app: &str) -> Result<(), Failure> {
    let valid = !app.is_empty() && app.chars().all(|c| c.is_ascii_alphanumeric() || "._".contains(c));
    valid
        .then_some(())
        .ok_or_else(|| Failure::new("bad_app_name", format!("{app:?} is not an Android package name")))
}

fn check_state_name(name: &str) -> Result<(), Failure> {
    let valid = !name.is_empty() && name.chars().all(|c| c.is_ascii_alphanumeric());
    valid
        .then_some(())
        .ok_or_else(|| Failure::new("bad_state_name", format!("{name:?} must be latin letters and digits")))
}

fn new_token() -> String {
    let part = || RandomState::new().build_hasher().finish();
    format!("{:016x}{:016x}", part(), part())
}

#[cfg(test)]
mod tests {
    use super::*;

    const HEADER: &str = "List of devices attached\n";

    fn pick(rows: &str, wanted: Option<&str>) -> Result<String, &'static str> {
        pick_devices(&format!("{HEADER}{rows}"), wanted)
            .map(|serials| serials.join(" "))
            .map_err(|failure| failure.code)
    }

    #[test]
    fn picks_a_device_only_when_the_choice_is_clear() {
        assert_eq!(pick("A\tdevice\n", None), Ok("A".into()));
        assert_eq!(pick("A\tunauthorized\nB\tdevice\n", None), Ok("B".into()));
        assert_eq!(pick("A\tdevice\nB\tdevice\n", Some("B")), Ok("B".into()));
        assert_eq!(pick("A\tdevice\nB\tdevice\n", Some("B, A")), Ok("B A".into()));
        assert_eq!(pick("A\tdevice\nB\toffline\n", Some("A,B")), Err("device_not_ready"));
        assert_eq!(pick("A\tdevice\n", Some("A,")), Err("no_device"));
        assert_eq!(pick("A\tdevice\nB\tdevice\n", None), Err("many_devices"));
        assert_eq!(pick("A\tunauthorized\n", None), Err("device_not_ready"));
        assert_eq!(pick("A\toffline\n", Some("A")), Err("device_not_ready"));
        assert_eq!(pick("A\tdevice\n", Some("B")), Err("no_device"));
        assert_eq!(pick("", None), Err("no_device"));
    }

    #[test]
    fn an_app_is_stopped_when_none_of_its_screens_works() {
        let screens = |first: &str, second: &str| {
            format!(
                "* Hist  #1: ActivityRecord{{1 u0 shop/.Pay t7}}\n  packageName=shop\n  state={first} finishing=false\n    state=STOPPED\n\
                 * Hist  #0: ActivityRecord{{2 u0 shop/.Main t7}}\n  state={second} finishing=false\n\
                 * Hist  #0: ActivityRecord{{3 u0 shop.other/.Main t8}}\n  state=RESUMED finishing=false\n"
            )
        };
        assert!(all_stopped(&screens("STOPPED", "DESTROYED"), "shop"));
        assert!(!all_stopped(&screens("PAUSED", "STOPPED"), "shop"));
        assert!(!all_stopped(&screens("STOPPED", "STOPPING"), "shop"));
        assert!(all_stopped("", "shop"));
    }

    #[test]
    fn a_phone_serves_one_run_at_a_time() {
        let first = lock_device("TEST:1").unwrap();
        assert!(first.is_some());
        assert!(lock_device("TEST:1").unwrap().is_none());
        assert!(lock_device("TEST:2").unwrap().is_some());
        drop(first);
        // A process that another test starts right now holds a copy of the file for a moment.
        assert!((0..100).any(|_| {
            std::thread::sleep(Duration::from_millis(10));
            lock_device("TEST:1").unwrap().is_some()
        }));
    }

    #[test]
    fn the_first_display_tells_how_the_screen_is_turned() {
        let displays = "Display: mDisplayId=0\n  init=1080x2400 420dpi cur=2400x1080 app=2337x1080 rng=1080x1017\n\
                        Display: mDisplayId=2\n  init=900x100 1dpi cur=100x900";
        assert_eq!(is_wide(displays, "init"), Some(false));
        assert_eq!(is_wide(displays, "cur"), Some(true));
        assert_eq!(is_wide("Display: mDisplayId=0", "cur"), None);
        assert_eq!(half_size(displays), Some("1200x540".into()));
        assert_eq!(half_size("cur=1081x2403"), Some("540x1200".into()));
        assert_eq!(half_size("Display: mDisplayId=0"), None);
    }

    #[cfg(unix)]
    #[test]
    fn the_first_rotation_is_remembered_and_a_refusal_leaves_nothing_behind() {
        let folder = env::temp_dir().join(format!("rocket-test-{}", new_token()));
        std::fs::create_dir(&folder).unwrap();
        let run = |script: &str, refuse: bool| {
            let phone = format!(
                "settings() {{ if [ $1 = get ]; then cat $3 2>/dev/null || echo null; elif [ $1 = delete ]; then mv $3 $3.gone; \
                 else {refuse} && return 255; echo $4 > $3; fi; }}\n"
            );
            let script = script.replace("/data/local/tmp/", "");
            Command::new("sh").arg("-c").arg(phone + &script).current_dir(&folder).status().unwrap().success()
        };
        let read = |name: &str| std::fs::read_to_string(folder.join(name)).unwrap_or_default().trim().to_string();
        std::fs::write(folder.join("accelerometer_rotation"), "1").unwrap();

        assert!(!run(&format!("{ROTATE}1"), true));
        assert_eq!((read("rocket-rotation"), read("accelerometer_rotation")), ("".into(), "1".into()));
        assert!(run(RESTORE_ROTATION, true));

        assert!(run(&format!("{ROTATE}1"), false) && run(&format!("{ROTATE}0"), false));
        assert_eq!((read("user_rotation"), read("accelerometer_rotation")), ("0".into(), "0".into()));
        assert!(run(RESTORE_ROTATION, false));
        assert_eq!((read("user_rotation"), read("accelerometer_rotation")), ("".into(), "1".into()));
        assert_eq!(read("rocket-rotation"), "");
        std::fs::remove_dir_all(folder).unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn changed_settings_come_back_as_they_were() {
        let folder = env::temp_dir().join(format!("rocket-test-{}", new_token()));
        std::fs::create_dir(&folder).unwrap();
        let phone = r#"#!/bin/sh
here=$(dirname "$0")
get() { cat "$here/$1"; }
case "$(basename "$0") $*" in
  "cmd uimode night") echo "Night mode: $(get theme)";;
  "cmd uimode night "*) echo "$3" > "$here/theme"; echo "Night mode: $3";;
  "cmd locale get-app-locales "*) echo "Locales for $3 for user 0 are [$(get language)]";;
  "cmd locale set-app-locales "*) echo "$7" > "$here/language";;
  "settings get global wifi_on") case $(get wifi) in enable) echo 2;; *) echo 0;; esac;;
  "settings get global multi_sim_data_call") echo 1;;
  "settings get global mobile_data1") get data;;
  "settings get global mobile_data") echo 1;;
  "pm path com.shop") echo "package:/shop.apk";;
  "svc wifi "*) echo "$2" > "$here/wifi";;
  "svc data "*) case $2 in enable) echo 1;; *) echo 0;; esac > "$here/data";;
  "dumpsys connectivity") case "$(get wifi)$(get data)" in disable0) echo "Active default network: none";; *) echo "Active default network: 100";; esac;;
esac
"#;
        for name in ["cmd", "settings", "svc", "dumpsys", "pm"] {
            use std::os::unix::fs::PermissionsExt;
            std::fs::write(folder.join(name), phone).unwrap();
            std::fs::set_permissions(folder.join(name), std::fs::Permissions::from_mode(0o755)).unwrap();
        }
        let path = format!("{}:{}", folder.display(), env::var("PATH").unwrap());
        let run = |script: &str| {
            let script = script.replace("/data/local/tmp/", "");
            let shell = Command::new("sh").arg("-c").arg(script).current_dir(&folder).env("PATH", &path).output().unwrap();
            shell.status.success()
        };
        let read = |name: &str| std::fs::read_to_string(folder.join(name)).unwrap_or_default().trim().to_string();
        let write = |name: &str, value: &str| std::fs::write(folder.join(name), value).unwrap();
        let language = |code: &str| format!("app=com.shop; language={code}\n{SET_LANGUAGE}");
        for (wifi, data) in [("enable", "0"), ("disable", "1"), ("enable", "1"), ("disable", "0")] {
            for (name, value) in [("theme", "custom_schedule"), ("language", "ru-RU,en"), ("wifi", wifi), ("data", data)] {
                write(name, value);
            }
            assert!(run(&offline_script()) && run(&offline_script()));
            assert_eq!((read("wifi"), read("data")), ("disable".into(), "0".into()));
            assert!(run(GO_ONLINE) && run(GO_ONLINE));
            assert_eq!((read("wifi"), read("data")), (wifi.into(), data.into()));

            assert!(run(&offline_script()) && run(&format!("{SET_THEME}yes")) && run(&format!("{SET_THEME}no")));
            assert!(run(&language("en")) && run(&language("pt-BR")));
            assert_eq!((read("theme"), read("language")), ("no".into(), "pt-BR".into()));
            assert!(run(RESTORE_SETTINGS));
            assert_eq!((read("theme"), read("language")), ("custom_schedule".into(), "ru-RU,en".into()));
            assert_eq!((read("wifi"), read("data")), (wifi.into(), data.into()));
            assert!(std::fs::read_dir(&folder).unwrap().flatten().all(|file| !file.file_name().to_string_lossy().contains("undo")));
        }
        write("rocket-undo-a", "false");
        write("rocket-undo-b", "echo back > theme");
        assert!(!run(RESTORE_SETTINGS));
        assert_eq!((read("theme"), read("rocket-undo-a"), read("rocket-undo-b")), ("back".into(), "false".into(), "".into()));
        write("theme", "$(reboot)");
        write("language", "a; reboot");
        assert!(!run(&format!("{SET_THEME}yes")) && !run(&language("en")));
        std::fs::remove_dir_all(folder).unwrap();
    }

    #[test]
    fn a_link_has_a_scheme_and_no_line_breaks() {
        for link in ["shop://cart/5?a=1&b='x'", "https://shop.com", "mailto:anna@test.com"] {
            assert!(check_link(link).is_ok(), "{link}");
        }
        for link in ["", "cart", "/cart", "://cart", "1a://b", "-n://b", "shop://a b", "shop://a\nreboot"] {
            assert!(check_link(link).is_err(), "{link}");
        }
    }

    #[test]
    fn state_names_stay_inside_their_folder() {
        assert!(check_state_name("a1B2").is_ok());
        for name in ["", ".", "..", "a/b", "a b", "$(id)"] {
            assert!(check_state_name(name).is_err(), "{name}");
        }
    }

    #[test]
    fn package_names_cannot_carry_shell_commands() {
        assert!(check_package("dev.rocket.demo_1").is_ok());
        for name in ["", "a;reboot", "a b", "$(id)", "a/b"] {
            assert!(check_package(name).is_err(), "{name}");
        }
    }
}
