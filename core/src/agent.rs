use std::io::{self, BufRead, BufReader, Read, Write};
use std::net::{Ipv4Addr, TcpStream};
use std::time::Duration;

use serde_json::Value;

use crate::protocol::{Command, Failure, Fields, Request};

const GREETING_TIMEOUT: Duration = Duration::from_secs(2);
const ANSWER_RESERVE: Duration = Duration::from_secs(10);
const SCREENSHOT_LIMIT: u64 = 50_000_000;

pub struct AgentLink {
    reader: BufReader<TcpStream>,
}

impl AgentLink {
    pub fn connect(port: u16, token: &str) -> io::Result<(Self, Fields)> {
        let stream = TcpStream::connect((Ipv4Addr::LOCALHOST, port))?;
        stream.set_nodelay(true)?;
        stream.set_read_timeout(Some(GREETING_TIMEOUT))?;
        let mut link = Self {
            reader: BufReader::new(stream),
        };
        link.write(token)?;
        let greeting = link.read()?;
        Ok((link, greeting))
    }

    pub fn ask(&mut self, request: &Request, timeout_ms: u32) -> Result<Fields, Failure> {
        self.exchange(request, timeout_ms).map_err(|error| {
            Failure::new(
                "connection_lost",
                format!("no answer from the agent, the command was not repeated: {error}"),
            )
        })
    }

    pub fn screenshot(&mut self, id: u32) -> io::Result<Option<Vec<u8>>> {
        let request = Request {
            id,
            command: Command::Screenshot,
        };
        let answer = self.exchange(&request, 0)?;
        let Some(size) = answer.get("bytes").and_then(Value::as_u64) else {
            return Ok(None);
        };
        if size > SCREENSHOT_LIMIT {
            return Err(io::Error::other("the screenshot is too large"));
        }
        let mut image = vec![0; size as usize];
        self.reader.read_exact(&mut image)?;
        Ok(Some(image))
    }

    pub fn stop(&mut self) -> io::Result<()> {
        self.write(r#"{"command":"stop"}"#)
    }

    fn exchange(&mut self, request: &Request, timeout_ms: u32) -> io::Result<Fields> {
        let limit = Duration::from_millis(timeout_ms.into()) + ANSWER_RESERVE;
        self.reader.get_ref().set_read_timeout(Some(limit))?;
        self.write(&serde_json::to_string(request)?)?;
        let answer = self.read()?;
        let same_id = answer.get("id") == Some(&request.id.into());
        if !same_id || !answer.get("ok").is_some_and(Value::is_boolean) {
            return Err(io::Error::other("the answer belongs to another command"));
        }
        Ok(answer)
    }

    fn write(&mut self, line: &str) -> io::Result<()> {
        self.reader.get_mut().write_all(format!("{line}\n").as_bytes())
    }

    fn read(&mut self) -> io::Result<Fields> {
        let mut line = String::new();
        if self.reader.read_line(&mut line)? == 0 {
            return Err(io::ErrorKind::UnexpectedEof.into());
        }
        Ok(serde_json::from_str(&line)?)
    }
}
