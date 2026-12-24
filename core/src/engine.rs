use std::time::{Instant, SystemTime, UNIX_EPOCH};

use serde_json::{Value, json};

use crate::platform::Platform;
use crate::protocol::{Command, Failure, Fields, Request, answer};
use crate::trace::Trace;

const SNAPSHOT_TIMEOUT_MS: u32 = 5000;

pub struct Engine<P: Platform> {
    platform: P,
    trace: Trace,
    is_unseen: bool,
}

impl<P: Platform> Engine<P> {
    pub fn new(platform: P, trace: Trace) -> Self {
        Self { platform, trace, is_unseen: false }
    }

    pub fn handle(&mut self, request: &Request) -> Value {
        let changes_screen = request.command.changes_screen();
        let before = self.screenshot(request.id, changes_screen || self.is_unseen && request.command.closes_app());
        let started_at = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default();
        let timer = Instant::now();
        let answer = answer(request.id, self.run(request));
        let times = Fields::from_iter([
            ("started_at_ms".into(), json!(started_at.as_millis() as u64)),
            (
                "duration_ms".into(),
                json!(timer.elapsed().as_micros() as f64 / 1000.0),
            ),
        ]);
        // The screen of a passed check is seen on the next picture: before an action or at the end of the test.
        let is_failed = answer.get("ok") != Some(&json!(true));
        let is_last_look = matches!(request.command, Command::Screenshot) && self.is_unseen;
        let reads_screen = request.command.reads_screen();
        let after = self.screenshot(request.id, changes_screen || is_last_look || reads_screen && is_failed);
        self.is_unseen = reads_screen && !is_failed || self.is_unseen && after.is_none() && before.is_none();
        self.trace
            .record(request, &answer, times, [("before", before), ("after", after)]);
        Value::Object(answer)
    }

    fn screenshot(&mut self, id: u32, wanted: bool) -> Option<Vec<u8>> {
        if !wanted || !self.trace.is_on() {
            return None;
        }
        self.platform.screenshot(id)
    }

    fn run(&mut self, request: &Request) -> Result<Fields, Failure> {
        match &request.command {
            Command::Screenshot => {}
            Command::Prepare { agent_apk, serial } => {
                return self.platform.prepare(agent_apk, serial.as_deref());
            }
            Command::Install { apk } => return self.platform.install(apk),
            Command::Start { app } => self.platform.start(app)?,
            Command::ClearData { app } => self.platform.clear_data(app)?,
            Command::Open { app } => self.platform.open(app)?,
            Command::OpenLink { app, link } => self.platform.open_link(app, link)?,
            Command::Rotate { orientation } => self.platform.rotate(*orientation)?,
            Command::Stop { app } => self.platform.stop(app)?,
            Command::SaveState { app, name } => self.platform.save_state(app, name)?,
            Command::LoadState { app, name } => self.platform.load_state(app, name)?,
            Command::Permission { app, permission, allow } => self.platform.permission(app, permission, *allow)?,
            Command::SetLocation { latitude, longitude } => self.platform.set_location(*latitude, *longitude)?,
            Command::AddPhoto { photo } => self.platform.add_photo(photo)?,
            Command::SetOffline { offline } => self.platform.set_offline(*offline)?,
            Command::SetTheme { theme } => self.platform.set_theme(*theme)?,
            Command::SetLanguage { app, language } => self.platform.set_language(app, language)?,
            Command::StartVideo => self.platform.start_video()?,
            Command::StopVideo { video } => self.platform.stop_video(video)?,
            Command::Notifications { .. } => {
                self.platform.allow_notifications()?;
                return self.platform.ask_agent(request, SNAPSHOT_TIMEOUT_MS);
            }
            Command::CheckNotification { timeout_ms, .. } | Command::OpenNotification { timeout_ms, .. } => {
                self.platform.allow_notifications()?;
                return self.platform.ask_agent(request, *timeout_ms);
            }
            Command::Logs { tag } => return self.platform.logs(tag),
            Command::Tap {
                timeout_ms, hold_ms, ..
            } => {
                let limit = timeout_ms.saturating_add(hold_ms.unwrap_or(0));
                return self.platform.ask_agent(request, limit);
            }
            Command::Swipe {
                timeout_ms,
                duration_ms,
                ..
            }
            | Command::Pinch {
                timeout_ms,
                duration_ms,
                ..
            } => {
                return self
                    .platform
                    .ask_agent(request, timeout_ms.saturating_add(*duration_ms));
            }
            Command::Find { timeout_ms, .. }
            | Command::ReadAll { timeout_ms, .. }
            | Command::Appears { timeout_ms, .. }
            | Command::Fill { timeout_ms, .. }
            | Command::Type { timeout_ms, .. }
            | Command::SetChecked { timeout_ms, .. }
            | Command::Scroll { timeout_ms, .. }
            | Command::ScrollTo { timeout_ms, .. }
            | Command::ScrollToEnd { timeout_ms, .. }
            | Command::WaitStill { timeout_ms }
            | Command::Capture { timeout_ms, .. }
            | Command::Check { timeout_ms, .. } => {
                return self.platform.ask_agent(request, *timeout_ms);
            }
            Command::FindAll { .. }
            | Command::Inspect { .. }
            | Command::Touches { .. }
            | Command::Press { .. }
            | Command::HideKeyboard
            | Command::CurrentApp
            | Command::GetClipboard
            | Command::SetClipboard { .. }
            | Command::Snapshot => return self.platform.ask_agent(request, SNAPSHOT_TIMEOUT_MS),
        }
        Ok(Fields::new())
    }
}
