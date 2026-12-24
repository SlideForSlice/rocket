use std::path::PathBuf;

use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};

pub type Fields = Map<String, Value>;

const EXAMPLES: &str = include_str!("../../protocol/examples.jsonl");

/// The agent gets the same number from `cksum` when it is built, so parts of different builds are told apart.
pub const PROTOCOL: u32 = cksum(EXAMPLES.as_bytes());

const fn cksum(bytes: &[u8]) -> u32 {
    let mut sum = 0u32;
    let mut place = 0;
    let mut length = bytes.len();
    while place < bytes.len() || length > 0 {
        let byte = if place < bytes.len() {
            bytes[place]
        } else {
            let byte = length as u8;
            length >>= 8;
            byte
        };
        place += 1;
        sum ^= (byte as u32) << 24;
        let mut bit = 0;
        while bit < 8 {
            sum = if sum >> 31 == 1 { (sum << 1) ^ 0x04C1_1DB7 } else { sum << 1 };
            bit += 1;
        }
    }
    !sum
}

#[derive(Debug, Serialize, Deserialize)]
pub struct Request {
    pub id: u32,
    #[serde(flatten)]
    pub command: Command,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(tag = "command", rename_all = "snake_case")]
pub enum Command {
    Prepare {
        agent_apk: PathBuf,
        #[serde(default)]
        serial: Option<String>,
    },
    Install {
        apk: PathBuf,
    },
    Start {
        app: String,
    },
    ClearData {
        app: String,
    },
    Open {
        app: String,
    },
    OpenLink {
        app: String,
        link: String,
    },
    Stop {
        app: String,
    },
    SaveState {
        app: String,
        name: String,
    },
    LoadState {
        app: String,
        name: String,
    },
    Permission {
        app: String,
        permission: String,
        allow: bool,
    },
    SetLocation {
        latitude: f64,
        longitude: f64,
    },
    Rotate {
        orientation: Orientation,
    },
    AddPhoto {
        photo: PathBuf,
    },
    SetOffline {
        offline: bool,
    },
    SetTheme {
        theme: Theme,
    },
    SetLanguage {
        app: String,
        language: String,
    },
    StartVideo,
    StopVideo {
        video: PathBuf,
    },
    Notifications {
        app: String,
    },
    CheckNotification {
        app: String,
        text: String,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    OpenNotification {
        app: String,
        text: String,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    Logs {
        tag: String,
    },
    Find {
        target: Target,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    Tap {
        target: Target,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        times: Option<u32>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        hold_ms: Option<u32>,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    Fill {
        target: Target,
        text: String,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    Type {
        target: Target,
        text: String,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    SetChecked {
        target: Target,
        checked: bool,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    Check {
        target: Target,
        state: State,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        text: Option<String>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        count: Option<u32>,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    Swipe {
        #[serde(default, skip_serializing_if = "Option::is_none")]
        target: Option<Target>,
        direction: Direction,
        distance: f64,
        duration_ms: u32,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    Pinch {
        #[serde(default, skip_serializing_if = "Option::is_none")]
        target: Option<Target>,
        scale: f64,
        duration_ms: u32,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    Scroll {
        #[serde(default, skip_serializing_if = "Option::is_none")]
        target: Option<Target>,
        direction: Direction,
        distance: f64,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    WaitStill {
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    ScrollToEnd {
        #[serde(default, skip_serializing_if = "Option::is_none")]
        target: Option<Target>,
        direction: Direction,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    ScrollTo {
        target: Target,
        direction: Direction,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    Capture {
        #[serde(default, skip_serializing_if = "Option::is_none")]
        target: Option<Target>,
        #[serde(default)]
        preview: bool,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    FindAll {
        target: Target,
    },
    ReadAll {
        target: Target,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    Appears {
        target: Target,
        #[serde(default = "default_timeout_ms")]
        timeout_ms: u32,
    },
    Inspect {
        x: i32,
        y: i32,
    },
    Touches {
        watch: bool,
    },
    Press {
        key: Key,
    },
    HideKeyboard,
    CurrentApp,
    GetClipboard,
    SetClipboard {
        text: String,
    },
    Snapshot,
    Screenshot,
}

impl Command {
    pub fn changes_screen(&self) -> bool {
        matches!(
            self,
            Self::Start { .. }
                | Self::ClearData { .. }
                | Self::LoadState { .. }
                | Self::Open { .. }
                | Self::OpenLink { .. }
                | Self::Rotate { .. }
                | Self::SetTheme { .. }
                | Self::SetLanguage { .. }
                | Self::OpenNotification { .. }
                | Self::Pinch { .. }
                | Self::Tap { .. }
                | Self::Fill { .. }
                | Self::Type { .. }
                | Self::SetChecked { .. }
                | Self::Swipe { .. }
                | Self::Scroll { .. }
                | Self::ScrollTo { .. }
                | Self::ScrollToEnd { .. }
                | Self::Press { .. }
        )
    }

    /** The app may leave the screen, though the command is not about the screen. */
    pub fn closes_app(&self) -> bool {
        matches!(self, Self::Stop { .. } | Self::SaveState { .. } | Self::Permission { .. })
    }

    pub fn reads_screen(&self) -> bool {
        matches!(self, Self::Find { .. } | Self::Check { .. } | Self::Appears { .. } | Self::ReadAll { .. })
    }
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Target {
    role: Role,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    name: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    exact: Option<bool>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    has: Vec<Target>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    inside: Option<Box<Target>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    near: Option<Box<Target>>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    any: Vec<Target>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    index: Option<i32>,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Role {
    Button,
    Field,
    Text,
    Icon,
    TestId,
    Switch,
    Checkbox,
    Item,
    Sheet,
    Either,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Direction {
    Up,
    Down,
    Left,
    Right,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Orientation {
    Portrait,
    Landscape,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Theme {
    Light,
    Dark,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Key {
    Back,
    Home,
    Enter,
    Delete,
    Tab,
    Search,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum State {
    Visible,
    Hidden,
    Enabled,
    Disabled,
    Valid,
    Invalid,
    Checked,
    Unchecked,
    Text,
    ContainsText,
    Value,
    Count,
}

fn default_timeout_ms() -> u32 {
    5000
}

#[derive(Debug)]
pub struct Failure {
    pub code: &'static str,
    pub message: String,
}

impl Failure {
    pub fn new(code: &'static str, message: impl Into<String>) -> Self {
        Self {
            code,
            message: message.into(),
        }
    }
}

pub fn parse(line: &[u8]) -> Result<Request, Value> {
    let value: Value = serde_json::from_slice(line)
        .map_err(|error| bad_request(Value::Null, &error.to_string()))?;
    let id = value.get("id").cloned().unwrap_or(Value::Null);
    serde_json::from_value(value).map_err(|error| bad_request(id, &error.to_string()))
}

pub fn answer(id: u32, result: Result<Fields, Failure>) -> Fields {
    let mut fields = match result {
        Ok(mut fields) => {
            fields.entry("ok").or_insert(json!(true));
            fields
        }
        Err(failure) => failed(failure.code, &failure.message),
    };
    fields.insert("id".into(), json!(id));
    fields
}

fn failed(code: &str, message: &str) -> Fields {
    Fields::from_iter([
        ("ok".into(), json!(false)),
        ("error".into(), json!(code)),
        ("message".into(), json!(message)),
    ])
}

fn bad_request(id: Value, message: &str) -> Value {
    let mut fields = failed("bad_request", message);
    fields.insert("id".into(), id);
    Value::Object(fields)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tap_keeps_its_shape_on_the_way_to_the_agent() {
        let sent = json!({"id": 7, "command": "tap",
            "target": {"role": "button", "name": "Log in"}, "times": 2, "hold_ms": 9, "timeout_ms": 300});
        let request = parse(sent.to_string().as_bytes()).unwrap();
        assert_eq!(serde_json::to_value(request).unwrap(), sent);
    }

    fn examples() -> Vec<Value> {
        EXAMPLES.lines().map(|line| serde_json::from_str(line).unwrap()).collect()
    }

    fn known_words(broken: Value) -> Vec<String> {
        let error = serde_json::from_value::<Command>(broken).unwrap_err().to_string();
        let words = error.split_once("expected one of ").or(error.split_once("expected "));
        words.unwrap_or_else(|| panic!("{error}")).1.split('`').skip(1).step_by(2).map(str::to_string).collect()
    }

    fn collect<'a>(value: &'a Value, name: &str, found: &mut Vec<&'a str>) {
        match value {
            Value::Object(fields) => {
                found.extend(fields.get(name).and_then(Value::as_str));
                fields.values().for_each(|inner| collect(inner, name, found));
            }
            Value::Array(items) => items.iter().for_each(|inner| collect(inner, name, found)),
            _ => {}
        }
    }

    #[test]
    fn the_checksum_is_the_one_of_cksum() {
        assert_eq!(cksum(b"123456789"), 930_766_865);
        assert_eq!(cksum(b""), 4_294_967_295);
    }

    #[test]
    fn every_example_passes_through_and_loses_nothing() {
        for example in examples() {
            let mut sent = example["request"].clone();
            sent["id"] = json!(1);
            let request = parse(sent.to_string().as_bytes()).unwrap_or_else(|error| panic!("{sent}: {error}"));
            let passed = serde_json::to_value(request).unwrap();
            for (name, value) in sent.as_object().unwrap() {
                let same = value == &passed[name] || value.as_f64().is_some_and(|number| passed[name].as_f64() == Some(number));
                assert!(same, "{name} of {sent} became {}", passed[name]);
            }
        }
    }

    #[test]
    fn every_word_of_the_core_has_an_example() {
        let target = json!({"role": "button"});
        let words = [
            ("command", known_words(json!({"command": "?"}))),
            ("role", known_words(json!({"command": "find_all", "target": {"role": "?"}}))),
            ("state", known_words(json!({"command": "check", "target": target, "state": "?"}))),
            ("direction", known_words(json!({"command": "scroll_to", "target": target, "direction": "?"}))),
            ("key", known_words(json!({"command": "press", "key": "?"}))),
            ("orientation", known_words(json!({"command": "rotate", "orientation": "?"}))),
        ];
        let examples = Value::Array(examples());
        for (name, words) in words {
            assert!(words.len() > 1, "{name}: {words:?}");
            let mut shown = vec![];
            collect(&examples, name, &mut shown);
            for word in words {
                assert!(shown.contains(&word.as_str()), "add an example of {name} {word} to protocol/examples.jsonl");
            }
        }
    }

    #[test]
    fn a_nested_target_reaches_the_agent_whole() {
        let card = json!({"role": "item", "has": [{"role": "text", "name": "100"}], "index": -1});
        let sent = json!({"id": 1, "command": "find_all",
            "target": {"role": "button", "name": "Heart", "exact": false, "inside": card}});
        let request = parse(sent.to_string().as_bytes()).unwrap();
        assert_eq!(serde_json::to_value(request).unwrap(), sent);
    }

    #[test]
    fn a_misspelled_target_is_refused() {
        let line = br#"{"id":1,"command":"find_all","target":{"role":"item","hsa":[]}}"#;
        assert_eq!(parse(line).unwrap_err()["error"], "bad_request");
    }

    #[test]
    fn timeout_has_a_default() {
        let tap = parse(br#"{"id":1,"command":"tap","target":{"role":"test_id","name":"x"}}"#);
        assert_eq!(serde_json::to_value(tap.unwrap()).unwrap()["timeout_ms"], 5000);
    }

    #[test]
    fn bad_requests_keep_the_id_when_there_is_one() {
        for (line, id) in [
            ("not json", Value::Null),
            (r#"{"command":"snapshot"}"#, Value::Null),
            (r#"{"id":3,"command":"fly"}"#, json!(3)),
            (r#"{"id":4,"command":"tap"}"#, json!(4)),
            (
                r#"{"id":5,"command":"check","target":{"role":"text","name":"x"},"state":"gone"}"#,
                json!(5),
            ),
        ] {
            let answer = parse(line.as_bytes()).unwrap_err();
            assert_eq!(answer["error"], "bad_request", "{line}");
            assert_eq!(answer["id"], id, "{line}");
        }
    }
}
