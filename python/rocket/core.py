import json
import linecache
import os
import subprocess
import sys
from pathlib import Path
from typing import Any

CORE_NAME = "rocket-core.exe" if os.name == "nt" else "rocket-core"
PACKED = Path(__file__).resolve().parent / "bin"
ROOT = Path(__file__).resolve().parents[2]
CORE = PACKED / CORE_NAME if PACKED.is_dir() else ROOT / "core/target/release" / CORE_NAME
AGENT_APK = PACKED / "rocket-agent.apk" if PACKED.is_dir() else ROOT / "apk/rocket-agent.apk"

TRACE_BUSY = 75
TYPING = ("fill", "type", "set_clipboard", "open_link")

ON_SCREEN = "On the screen now:"
HINTS = {
    "adb_not_found": "adb was not found. Install Android platform-tools or set ANDROID_HOME.",
    "no_device": "No phone was found. Check the cable and turn on USB debugging.",
    "many_devices": "Several phones are connected. Choose one: --rocket-serial SERIAL.",
    "device_busy": "Another Rocket run is using the phone.",
    "trace_busy": "Another run is writing its report to the same folder. "
    "Wait for it or give another folder: --rocket-report FOLDER.",
    "not_debuggable": "Only a debug build of the app can have its state saved.",
    "device_not_ready": "The phone is not ready. Unlock it and allow USB debugging.",
    "device_locked": "The phone is locked. Unlock the screen and run again.",
    "version_mismatch": "The Rocket core and the agent come from different versions. Build both again: "
    "./build-agent.sh and cargo build --release --manifest-path core/Cargo.toml. "
    "If you installed Rocket with pip, install it again.",
    "bad_link": "A link starts with a scheme, like shop://cart or https://shop.com/cart.",
    "link_not_opened": "The app did not open the link: it has no screen for it.",
    "rotation_failed": "The phone did not let Rocket turn the screen. In the developer options, "
    "check that settings may be changed over USB.",
    "not_rotated": "The screen did not turn: the app keeps its own orientation.",
    "bad_scale": "The scale is a number from 0.1 to 10 except 1: 2 moves the fingers apart, 0.5 together.",
    "connection_lost": "The connection to the phone was lost. The last command may have worked or not.",
    "wireless_phone": "Without a network a phone connected over Wi-Fi would be lost. Connect it with a cable.",
    "network_failed": "The phone did not change its network. Check that it is not connected in another way.",
    "theme_failed": "The phone cannot change the theme with a command: it needs Android 10 or newer.",
    "language_failed": "The language of one app can be changed on Android 13 or newer.",
    "bad_language": "Give the code of a language: en, ru or pt-BR.",
    "settings_failed": "Rocket could not bring back a setting of the phone. Run any test again to retry.",
    "no_notification": 'If the app asks for permission, give it first: app.allow("POST_NOTIFICATIONS").',
    "still_moving": "The list does not stop by itself. Wait longer: app.wait_still(timeout=20).",
}


class RocketError(Exception):
    def __init__(self, answer: dict[str, Any]) -> None:
        self.code: str = answer["error"]
        message = f"{self.code}: {answer.get('message', '')}"
        hint = HINTS.get(self.code)
        screen = answer.get("screen") or []
        title = "Notifications of the app now:" if self.code == "no_notification" else ON_SCREEN
        super().__init__("\n".join([*([hint] if hint else []), message, *on_screen(screen, title)]))
        self.details = {"code": self.code, "title": message, "hint": hint, "screen": screen}


def on_screen(lines: list[str], title: str = ON_SCREEN) -> list[str]:
    return ["", title, *(f"  {line}" for line in lines)] if lines else []


class Core:
    def __init__(self, trace: Path | None = None) -> None:
        program = Path(os.environ.get("ROCKET_CORE", CORE))
        if not program.is_file():
            raise FileNotFoundError(
                f"The Rocket core was not found: {program}. Build it: cargo build --release"
            )
        arguments = ["--trace", str(trace)] if trace else []
        self.process = subprocess.Popen(
            [program, *arguments],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            encoding="utf-8",
            start_new_session=True,
        )
        self.trace = trace
        self.sources: dict[int, str] = {}
        self.is_watched = True
        self.last_id = 0
        self.connected = False
        self.serial: str | None = None
        self.states: set[str] = set()

    def ask(self, command: str, **fields: Any) -> dict[str, Any]:
        self.last_id += 1
        if self.trace and self.is_watched:
            self.sources[self.last_id] = calling_line(with_code=command not in TYPING)
        request = {"id": self.last_id, "command": command, **fields}
        try:
            self.process.stdin.write(json.dumps(request, ensure_ascii=False, allow_nan=False) + "\n")
            self.process.stdin.flush()
        except BrokenPipeError:
            raise self._closed(command) from None
        answer: dict[str, Any] = {}
        while answer.get("id") != self.last_id:
            line = self.process.stdout.readline()
            if not line:
                raise self._closed(command)
            answer = json.loads(line)
        if answer.get("error") == "connection_lost":
            self.connected = False
        return answer

    def _closed(self, command: str) -> RocketError:
        code = "trace_busy" if self.process.wait() == TRACE_BUSY else "core_closed"
        return RocketError({"error": code, "message": f"the core stopped on the command {command}"})

    def run(self, command: str, **fields: Any) -> dict[str, Any]:
        answer = self.ask(command, **fields)
        if not answer["ok"]:
            raise RocketError(answer)
        return answer

    def prepare(self, serial: str | None = None) -> None:
        self.serial = self.run("prepare", agent_apk=str(AGENT_APK), serial=self.serial or serial).get(
            "serial"
        )
        self.connected = True

    def close(self) -> None:
        self.connected = False
        try:
            self.process.stdin.close()
        except BrokenPipeError:
            pass
        self.process.wait()
        self.process.stdout.close()


def calling_line(with_code: bool) -> str:
    frame = sys._getframe(1)
    while frame and Path(frame.f_code.co_filename).parent == Path(__file__).parent:
        frame = frame.f_back
    if not frame or "site-packages" in frame.f_code.co_filename:
        return ""
    path, line = frame.f_code.co_filename, frame.f_lineno
    place = f"{Path(path).name}:{line}"
    return f"{place}  {linecache.getline(path, line).strip()}" if with_code else place
