mod agent;
mod android;
mod engine;
mod platform;
mod protocol;
mod trace;

use std::env;
use std::error::Error;
use std::io::{self, BufRead, Write};
use std::path::Path;
use std::process;

use android::Android;
use engine::Engine;
use trace::Trace;

const TRACE_BUSY: i32 = 75;

fn main() -> Result<(), Box<dyn Error>> {
    let arguments: Vec<String> = env::args().skip(1).collect();
    let arguments: Vec<&str> = arguments.iter().map(String::as_str).collect();
    let trace = match arguments.as_slice() {
        [] => Trace::off(),
        ["--trace", path] => match Trace::to_folder(Path::new(path)) {
            Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                eprintln!("{path}: another run writes here");
                process::exit(TRACE_BUSY);
            }
            trace => trace?,
        },
        _ => return Err("usage: rocket-core [--trace FOLDER]".into()),
    };
    let mut engine = Engine::new(Android::default(), trace);
    let mut output = io::stdout().lock();
    for line in io::stdin().lock().split(b'\n') {
        let answer = match protocol::parse(&line?) {
            Ok(request) => engine.handle(&request),
            Err(answer) => answer,
        };
        writeln!(output, "{answer}")?;
        output.flush()?;
    }
    Ok(())
}
