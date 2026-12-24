import json
import sys

import pytest

pytest_plugins = "pytester"

FAKE_CORE = f"""#!{sys.executable}
import json, os, sys
errors = {{
    "No": {{"error": "not_found", "similar": ["No, thanks"], "screen": ['button "No, thanks"']}},
    "Two": {{"error": "ambiguous", "screen": []}},
    "Cut off": {{"error": "connection_lost", "message": "eof"}},
    "Other": {{"error": "wrong_state", "actual": "5", "screen": []}},
    "Off": {{"error": "wrong_state", "actual": "disabled", "screen": []}},
}}
if sys.argv[1:]:
    os.makedirs(sys.argv[2], exist_ok=True)
steps = open(os.path.join(sys.argv[2], "steps.jsonl"), "w", encoding="utf-8") if sys.argv[1:] else None
states = set()
with open(os.environ["FAKE_LOG"], "a", encoding="utf-8") as log:
    print(json.dumps(sys.argv[1:]), file=log, flush=True)
    for line in sys.stdin:
        print(line, end="", file=log, flush=True)
        request = json.loads(line)
        if request.get("target", {{}}).get("name") == "Death":
            sys.exit(1)
        answer = {{"id": request["id"], "ok": True}}
        if error := errors.get(request.get("target", {{}}).get("name")):
            answer.update(error, ok=False)
        if request["command"] == "prepare":
            answer["serial"] = (request["serial"] or "PHONE").split(",")[0]
        if request["command"] == "clear_data":
            states.clear()
        if request["command"] == "save_state" and request["name"] in states and os.environ.get("FAKE_BROKEN_STATE"):
            answer.update(ok=False, error="state_failed", message="no space left")
        if request["command"] == "save_state":
            states.add(request["name"])
        if request["command"] == "load_state" and request["name"] not in states:
            answer.update(error="no_state", ok=False)
        if request["command"] == "load_state" and os.environ.get("FAKE_BROKEN_STATE"):
            answer.update(ok=False, error="state_failed", message="no space left")
        if request["command"] == "install":
            answer["app"] = "com.shop"
        element = {{"text": "Kia 5", "value": "5", "enabled": True, "checked": False, "bounds": [1, 2, 3, 4]}}
        if request.get("target", {{}}).get("name") == "Express":
            del element["checked"]
        if request["command"] == "find":
            answer["element"] = element
        if request["command"] == "appears":
            answer["appeared"] = request["target"].get("name") != "Nothing"
        if request["command"] in ("find_all", "read_all"):
            answer["elements"] = [element, element]
        if request["command"] == "inspect":
            button = {{"role": "button", "name": "Log in"}}
            answer["elements"] = [{{**element, "password": False, "locators": [button, {{**button, "index": 1}}]}}]
        if request["command"] == "touches":
            file = os.environ.get("FAKE_TOUCHES")
            answer["acts"] = json.load(open(file, encoding="utf-8")) if file and os.path.exists(file) else []
            if file and os.path.exists(file):
                os.remove(file)
            if file == "broken":
                answer.update(ok=False, error="no_touchscreen")
        if request["command"] == "notifications":
            answer["notifications"] = [{{"title": "Order", "text": "Ready"}}]
        if request["command"] in ("check_notification", "open_notification") and request["text"] == "No":
            answer.update(ok=False, error="no_notification", message="No notification", screen=["Order: Ready"])
        if request["command"] == "stop_video" and request["video"] == "/shop.mp4":
            pass
        elif request["command"] == "stop_video" and not os.environ.get("NO_VIDEO"):
            open(request["video"], "wb").write(b"moov")
        elif request["command"] == "stop_video":
            answer.update(ok=False, error="video_failed", message="the recorder did not stop")
        if request["command"] == "scroll":
            answer["moved"] = request["direction"] == "down"
        if request["command"] == "capture":
            answer["image"] = "UE5H"
        if request["command"] == "current_app":
            answer["app"] = "com.phone"
        if request["command"] == "get_clipboard":
            answer["clipboard"] = "link"
        if request["command"] == "logs":
            answer["logs"] = [request["tag"], "second"]
        if request["command"] == "snapshot":
            answer["screen"] = ['text   "Cart"', 'button "Remove"']
        if steps:
            step = {{**request, **answer, "step": request["id"], "started_at_ms": 1000 * request["id"], "duration_ms": 5}}
            print(json.dumps(step), file=steps, flush=True)
        print(json.dumps(answer), flush=True)
    print('"closed"', file=log)
"""


@pytest.fixture
def core_log(tmp_path, monkeypatch):
    program = tmp_path / "fake-core"
    program.write_text(FAKE_CORE, encoding="utf-8")
    program.chmod(0o755)
    log = tmp_path / "log.jsonl"
    monkeypatch.setenv("ROCKET_CORE", str(program))
    monkeypatch.setenv("FAKE_LOG", str(log))
    monkeypatch.setenv("PYTEST_ADDOPTS", "--rocket-report=rocket-report")
    return lambda: [json.loads(line) for line in log.read_text(encoding="utf-8").splitlines()]


@pytest.fixture
def without_report(core_log, monkeypatch):
    monkeypatch.delenv("PYTEST_ADDOPTS")
