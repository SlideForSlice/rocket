import json
import os
import secrets
import webbrowser
from base64 import b64decode
from html import escape
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Event, Lock, Thread
from typing import TYPE_CHECKING, Any

from rocket.code import locator, parse, quoted
from rocket.core import RocketError
from rocket.touches import SECRET, add_act

if TYPE_CHECKING:
    from rocket.app import App

PAGE = Path(__file__).with_name("inspector.html")
LOOK_AT_TOUCHES_S = 0.3
ACTIONS = ("tap", "double_tap", "long_press", "check", "uncheck", "scroll_to", "should_be_visible")
ACTIONS_WITH_TEXT = ("fill", "type", "should_have_text", "should_contain_text", "should_have_value")


class Inspector:
    def __init__(self, app: "App", finish: str) -> None:
        self.app = app
        self.finish = finish
        self.lines: list[str] = []
        self.finished = Event()
        self.phone = Lock()
        self.token = secrets.token_urlsafe(24)
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), handler(self))
        self.url = f"http://127.0.0.1:{self.server.server_port}/{self.token}/"

    def run(self) -> list[str]:
        Thread(target=self.server.serve_forever, daemon=True).start()
        self.app.core.is_watched = False
        try:
            sees_touches = self.add_touches()
            tell(f"\nRocket is waiting for you: {self.url}\n")
            if sees_touches:
                tell("Use the app on the phone, the code appears here and on the page:\n")
            webbrowser.open(self.url)
            while not self.finished.wait(LOOK_AT_TOUCHES_S):
                sees_touches = sees_touches and self.add_touches()
        finally:
            self.add_touches(watch=False)
            self.server.shutdown()
            self.server.server_close()
            self.phone.acquire()
            self.app.core.is_watched = True
        return self.lines

    def add_touches(self, watch: bool = True) -> bool:
        with self.phone:
            try:
                acts = self.app.core.run("touches", watch=watch)["acts"]
            except RocketError as error:
                if watch:
                    tell(f"\nTouches on the phone are not recorded, use the page. {error}\n")
                return False
            old = list(self.lines)
            for act in acts:
                add_act(self.lines, act, self.app.name)
            for line in self.lines[len(os.path.commonprefix([old, self.lines])) :]:
                tell(f"  {line}\n")
        return True

    def screen(self) -> bytes:
        with self.phone:
            return b64decode(self.app.core.run("capture", preview=True)["image"])

    def answer(self, request: dict[str, Any]) -> dict[str, Any]:
        with self.phone:
            try:
                result = self.do(**request)
            except (AssertionError, RocketError, ValueError) as error:
                result = {"error": str(error)}
        return {**result, "lines": self.lines}

    def do(self, do: str, **fields: Any) -> dict[str, Any]:
        match do:
            case "inspect":
                found = self.app.core.run("inspect", x=fields["x"], y=fields["y"])["elements"]
                return {
                    "elements": [{**item, "locators": list(map(locator, item["locators"]))} for item in found]
                }
            case "find":
                target = parse(fields["code"], self.app).target
                found = self.app.core.run("find_all", target=target)["elements"]
                return {"boxes": [item["bounds"] for item in found]}
            case "act":
                self.act(**fields)
            case "press":
                self.app.press(fields["key"])
                self.lines.append(f"app.press({quoted(fields['key'])})")
            case "scroll":
                self.app.scroll(fields["direction"])
                self.lines.append(f"app.scroll({quoted(fields['direction'])})")
            case "hide_keyboard":
                self.app.hide_keyboard()
                self.lines.append("app.hide_keyboard()")
            case "remove":
                if self.lines[fields["line"] : fields["line"] + 1] == [fields["code"]]:
                    del self.lines[fields["line"]]
            case "finish":
                pass
            case _:
                raise ValueError(f"Unknown command: {do}")
        return {}

    def act(self, code: str, action: str, text: str = "", secret: bool = False) -> None:
        element = parse(code, self.app)
        if action in ACTIONS:
            getattr(element, action)()
            self.lines.append(f"{element}.{action}()")
        elif action in ACTIONS_WITH_TEXT:
            getattr(element, action)(text)
            value = f'os.environ["{SECRET}"]' if secret else quoted(text)
            self.lines.append(f"{element}.{action}({value})")
        else:
            raise ValueError(f"Unknown action: {action}")


def handler(inspector: Inspector) -> type[BaseHTTPRequestHandler]:
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            if not self.is_allowed():
                return
            if self.path.endswith("/lines"):
                self.send(json.dumps(inspector.lines).encode(), "application/json")
            elif self.path.endswith("/screen"):
                try:
                    self.send(inspector.screen(), "image/jpeg")
                except RocketError as error:
                    self.send(str(error).encode(), "text/plain; charset=utf-8", 503)
            else:
                page = PAGE.read_text(encoding="utf-8").replace("{{finish}}", escape(inspector.finish))
                self.send(page.encode(), "text/html; charset=utf-8")

        def do_POST(self) -> None:
            if not self.is_allowed():
                return
            request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            self.send(json.dumps(inspector.answer(request)).encode(), "application/json")
            if request["do"] == "finish":
                inspector.finished.set()

        def is_allowed(self) -> bool:
            address = f"127.0.0.1:{self.server.server_port}"
            known = self.path in [f"/{inspector.token}/{page}" for page in ("", "screen", "lines")]
            if known and self.headers.get("Host") == address:
                return True
            self.send(b"", "text/plain", 404)
            return False

        def send(self, body: bytes, kind: str, status: int = 200) -> None:
            self.send_response(status)
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("Referrer-Policy", "no-referrer")
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *arguments: Any) -> None:
            pass

    return Handler


def tell(text: str) -> None:
    try:
        with open("/dev/tty", "w", encoding="utf-8") as terminal:
            terminal.write(text)
    except OSError:
        print(text, end="", flush=True)


def pause(app: "App") -> None:
    if os.environ.get("CI"):
        raise RuntimeError(
            "app.pause() waits for a person and there is none on CI. Remove this line from the test"
        )
    if lines := Inspector(app, "Continue the test").run():
        tell("\nActions during the pause:\n" + "\n".join(lines) + "\n")
