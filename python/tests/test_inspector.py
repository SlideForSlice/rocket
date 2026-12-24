import json
import sys
from threading import Event, Thread
from time import sleep
from urllib.error import HTTPError
from urllib.request import Request, urlopen

import pytest

from rocket import App, Core
from rocket.__main__ import as_test, main
from rocket.code import parse
from rocket.inspector import Inspector

TAP = {"do": "tap", "again": False, "in_list": False, "point": [1, 2]}


@pytest.fixture
def app(core_log, monkeypatch):
    monkeypatch.setenv("BROWSER", "true %s")
    core = Core()
    yield App(core, "com.shop")
    core.close()


@pytest.fixture
def inspector(app):
    inspector = Inspector(app, "Continue <test>")
    person = Thread(target=inspector.run)
    person.start()
    yield inspector
    inspector.finished.set()
    person.join()


def ask(inspector, **request):
    return json.load(urlopen(inspector.url, json.dumps(request).encode()))


@pytest.mark.parametrize(
    "code",
    [
        'app.button("Log in")',
        "app.item().last",
        'app.item().filter(has=app.text("Kia", exact=False)).first.button().nth(2)',
        'app.sheet("Brands").field()',
        'app.switch(near=app.text("Hatch")).first',
        'app.sheet().text("Error", exact=False, near=app.field("VIN"))',
        'app.button("Yes").or_(app.item().first.text("Done")).or_(app.sheet()).last',
        'app.button().or_(app.sheet()).filter(has=app.text("Kia")).text()',
    ],
)
def test_a_locator_is_read_back_from_its_code(code):
    assert str(parse(code, App(core=None))) == code


@pytest.mark.parametrize(
    "code",
    [
        "app",
        "",
        "app.button(",
        "app.first",
        "app.core.close()",
        "app.close()",
        'app.button("Log in").tap()',
        '__import__("os").getcwd()',
        "app.button(name=app.core)",
        "app.button(1, 2, 3, 4)",
        "app.button.__class__",
        '"Log in"',
        "5",
        '"x".first',
        'app.item().filter(has="Kia")',
        'app.or_(app.text("Kia"))',
        'app.button().or_("Kia")',
        'app.switch(near="Hatch")',
        "[app.button() for _ in app]",
    ],
)
def test_other_code_is_never_run(code):
    with pytest.raises(ValueError):
        parse(code, App(core=None))


def test_a_point_turns_into_locators(inspector):
    [element] = ask(inspector, do="inspect", x=10, y=20)["elements"]
    assert element["locators"] == ['app.button("Log in")', 'app.button("Log in").nth(1)']


def test_actions_go_to_the_phone_and_into_the_code(inspector, core_log):
    ask(inspector, do="act", code='app.button("Log in")', action="tap")
    ask(inspector, do="act", code='app.field("Name")', action="fill", text='Anna "A"')
    ask(inspector, do="act", code='app.field("Password")', action="fill", text="hidden word", secret=True)
    ask(inspector, do="press", key="back")
    ask(inspector, do="scroll", direction="down")
    tap = 'app.button("Log in").tap()'
    ask(inspector, do="remove", line=0, code=tap)
    lines = ask(inspector, do="remove", line=0, code=tap)["lines"]
    assert lines == [
        'app.field("Name").fill("Anna \\"A\\"")',
        'app.field("Password").fill(os.environ["ROCKET_PASSWORD"])',
        'app.press("back")',
        'app.scroll("down")',
    ]
    assert [line.get("text") for line in core_log()[1:] if line["command"] == "fill"] == [
        'Anna "A"',
        "hidden word",
    ]


def test_touches_on_the_phone_come_into_the_code(tmp_path, monkeypatch, request):
    touches, told = tmp_path / "touches.json", []
    monkeypatch.setenv("FAKE_TOUCHES", str(touches))
    app = request.getfixturevalue("app")
    monkeypatch.setattr("rocket.inspector.tell", told.append)
    inspector = Inspector(app, "Save")
    person = Thread(target=inspector.run)
    person.start()

    def touch(name, **act):
        ready = tmp_path / "ready.json"
        target = {"role": "button", "name": name}
        ready.write_text(
            json.dumps([{"app": "com.shop", "locators": [target], **TAP, **act}]), encoding="utf-8"
        )
        ready.rename(touches)

    def lines():
        return json.load(urlopen(inspector.url + "lines"))

    while len(told) < 2:
        sleep(0.01)
    touch("Log in")
    while not lines():
        sleep(0.01)
    assert lines() == ['app.button("Log in").tap()']
    inspector.phone.acquire()
    touch("Name", do="fill", text="Anna")
    inspector.finished.set()
    inspector.phone.release()
    person.join()
    assert inspector.lines == ['app.button("Log in").tap()', 'app.button("Name").fill("Anna")']
    assert [text.strip() for text in told[2:]] == inspector.lines


def test_a_phone_that_hides_touches_still_has_the_page(monkeypatch, core_log, request):
    monkeypatch.setenv("FAKE_TOUCHES", "broken")
    app, told = request.getfixturevalue("app"), []
    monkeypatch.setattr("rocket.inspector.tell", told.append)
    inspector = Inspector(app, "Save")
    person = Thread(target=inspector.run)
    person.start()
    while len(told) < 2:
        sleep(0.01)
    assert "not recorded" in told[0]
    assert ask(inspector, do="press", key="back")["lines"] == ['app.press("back")']
    inspector.finished.set()
    person.join()
    assert [line["watch"] for line in core_log() if "watch" in line] == [True, False]


@pytest.mark.parametrize(
    ("code", "action"),
    [('app.button("No")', "tap"), ("app.close()", "tap"), ("app.button()", "screenshot")],
)
def test_a_failed_action_is_explained_and_not_recorded(inspector, code, action):
    answer = ask(inspector, do="act", code=code, action=action)
    assert answer["error"]
    assert answer["lines"] == []


def test_trying_a_locator_shows_the_places(inspector):
    assert ask(inspector, do="find", code="app.item()")["boxes"] == [[1, 2, 3, 4], [1, 2, 3, 4]]


def test_the_page_and_the_picture_need_the_secret_address(inspector):
    assert "Continue &lt;test&gt;" in urlopen(inspector.url).read().decode()
    assert urlopen(inspector.url + "screen").read() == b"PNG"
    root = inspector.url.rsplit("/", 2)[0]
    for request in (root + "/", root + "/guess/", Request(inspector.url, headers={"Host": "evil.com"})):
        with pytest.raises(HTTPError, match="404"):
            urlopen(request)


def test_the_test_goes_on_after_the_button(pytester, core_log, monkeypatch):
    monkeypatch.setenv("BROWSER", "true %s")
    monkeypatch.delenv("CI", raising=False)
    pytester.makepyfile(
        """
import json
from threading import Timer
from urllib.request import urlopen
from rocket import inspector

def test_it(app, monkeypatch):
    def person(text):
        if "http" in text:
            url = text.split()[-1]
            Timer(0.2, lambda: [urlopen(url, json.dumps(it).encode()).read() for it in (
                {"do": "act", "code": "app.button()", "action": "tap"}, {"do": "finish"})]).start()
    monkeypatch.setattr(inspector, "tell", person)
    app.pause()
    app.button("After").tap()
"""
    )
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(passed=1)
    [page] = (pytester.path / "rocket-report").glob("0*.html")
    assert "After" in page.read_text()
    assert "app.button().tap()" not in page.read_text()


def test_a_pause_on_ci_is_an_error(app, monkeypatch):
    monkeypatch.setenv("CI", "true")
    with pytest.raises(RuntimeError, match="CI"):
        app.pause()


def test_recorded_code_is_a_test():
    assert as_test(["app.button().tap()"]) == "def test_recorded(app):\n    app.button().tap()\n"
    assert as_test(['app.field().fill(os.environ["ROCKET_PASSWORD"])']).startswith("import os\n\n\ndef ")
    assert as_test(["# tap at 1, 2"]) == "def test_recorded(app):\n    # tap at 1, 2\n    pass\n"


def test_recording_never_overwrites_a_file(tmp_path, monkeypatch, core_log):
    ready = tmp_path / "test_ready.py"
    ready.write_text("important")
    monkeypatch.setattr(sys, "argv", ["rocket", "record", str(ready), "--app", "com.shop"])
    with pytest.raises(SystemExit):
        main()
    assert ready.read_text() == "important"


def test_recording_saves_a_test(tmp_path, monkeypatch, core_log):
    monkeypatch.setattr(Inspector, "run", lambda self: self.lines.append("app.button().tap()"))
    monkeypatch.setattr(sys, "argv", ["rocket", "record", str(tmp_path / "test_new.py"), "--apk", "shop.apk"])
    main()
    assert "app.button().tap()" in (tmp_path / "test_new.py").read_text()
    assert [line["command"] for line in core_log()[1:-1]] == ["prepare", "install", "start", "stop"]


def test_a_recording_from_a_clean_app_makes_a_test_that_cleans_it(tmp_path, monkeypatch, core_log):
    monkeypatch.setattr(Inspector, "run", lambda self: self.lines.append("app.button().tap()"))
    file = tmp_path / "test_new.py"
    monkeypatch.setattr(sys, "argv", ["rocket", "record", str(file), "--app", "com.shop", "--clear-data"])
    main()
    assert file.read_text() == "def test_recorded(app):\n    app.clear_data()\n    app.button().tap()\n"
    assert [line["command"] for line in core_log()[1:-1]] == ["prepare", "start", "clear_data", "stop"]


def test_ctrl_c_ends_the_recording_and_saves_the_test(tmp_path, monkeypatch, core_log):
    def interrupted(self):
        self.lines.append("app.button().tap()")
        raise KeyboardInterrupt

    monkeypatch.setattr(Inspector, "run", interrupted)
    monkeypatch.setattr(sys, "argv", ["rocket", "record", str(tmp_path / "test_new.py"), "--app", "com.shop"])
    main()
    assert "app.button().tap()" in (tmp_path / "test_new.py").read_text()
    assert core_log()[-2]["command"] == "stop"


def test_the_test_waits_for_the_last_picture(app, monkeypatch):
    started, sent = Event(), []

    def slow_capture(command, **fields):
        if command == "touches":
            return {"acts": []}
        started.set()
        sleep(1.2)
        sent.append(command)
        return {"image": "UE5H"}

    monkeypatch.setattr(app.core, "run", slow_capture)
    inspector = Inspector(app, "Next")
    person = Thread(target=inspector.run)
    person.start()
    window = Thread(target=lambda: urlopen(inspector.url + "screen").read())
    window.start()
    started.wait()
    inspector.finished.set()
    person.join()
    assert sent == ["capture"]
    window.join()
