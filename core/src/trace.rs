use std::fs::{self, File};
use std::io::{self, Write};
use std::path::{Path, PathBuf};

use serde_json::{Value, json};

use crate::protocol::{Fields, Request};

pub struct Trace {
    output: Option<(PathBuf, File)>,
    step: u32,
    _lock: Option<File>,
}

impl Trace {
    pub fn off() -> Self {
        Self {
            output: None,
            step: 0,
            _lock: None,
        }
    }

    pub fn to_folder(folder: &Path) -> io::Result<Self> {
        fs::create_dir_all(folder)?;
        let lock = File::create(folder.join(".lock"))?;
        lock.try_lock()?;
        for file in fs::read_dir(folder)?.flatten() {
            let name = file.file_name().to_string_lossy().into_owned();
            let ours = name.split_once('-').is_some_and(|(number, rest)| {
                number.parse::<u32>().is_ok() && (rest.ends_with(".html") || rest.ends_with(".mp4") || ["before.jpg", "after.jpg"].contains(&rest))
            });
            if ours {
                fs::remove_file(file.path())?;
            }
        }
        let steps = File::create(folder.join("steps.jsonl"))?;
        Ok(Self {
            output: Some((folder.to_path_buf(), steps)),
            step: 0,
            _lock: Some(lock),
        })
    }

    pub fn is_on(&self) -> bool {
        self.output.is_some()
    }

    pub fn record(
        &mut self,
        request: &Request,
        answer: &Fields,
        times: Fields,
        screenshots: [(&str, Option<Vec<u8>>); 2],
    ) {
        let Some((folder, steps)) = &mut self.output else {
            return;
        };
        self.step += 1;
        let mut line = json!(request);
        if let Value::Object(fields) = &mut line {
            fields.remove("text");
            fields.remove("link");
            fields.extend(answer.clone());
            for private in [
                "screen",
                "similar",
                "element",
                "elements",
                "acts",
                "notifications",
                "clipboard",
                "logs",
                "image",
                "actual",
            ] {
                fields.remove(private);
            }
            if ["not_applied", "wrong_state", "no_notification"]
                .iter()
                .any(|code| answer.get("error") == Some(&json!(code)))
            {
                fields.remove("message");
            }
            fields.extend(times);
            fields.insert("step".into(), json!(self.step));
            for (moment, image) in screenshots {
                let Some(image) = image else { continue };
                let name = format!("{}-{moment}.jpg", self.step);
                match fs::write(folder.join(&name), image) {
                    Ok(()) => drop(fields.insert(moment.into(), json!(name))),
                    Err(error) => eprintln!("{name} was not written: {error}"),
                }
            }
        }
        if let Err(error) = writeln!(steps, "{line}") {
            eprintln!("trace was not written: {error}");
        }
    }
}
