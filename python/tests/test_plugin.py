import pytest

TWO_TESTS = """
def test_first(app):
    app.button("Log in").tap()

def test_second(app):
    app.button("Log in").tap()
"""


BAD_AND_GOOD = (
    'def test_bad(app):\n    app.button("No").tap()\ndef test_good(app):\n    app.button("Yes").tap()'
)


def commands(log):
    return [line["command"] for line in log if isinstance(line, dict) and line["command"] != "screenshot"]


def test_one_core_serves_the_run_and_the_data_stays(pytester, core_log):
    pytester.makeini("[pytest]\nrocket_apk = build/shop.apk")
    pytester.makepyfile(TWO_TESTS)
    pytester.runpytest().assert_outcomes(passed=2)
    log = core_log()
    assert log[0] == ["--trace", str(pytester.path / "rocket-report")]
    assert commands(log) == ["prepare", "install", "start", "tap", "start", "tap", "stop"]
    assert log[2]["apk"] == str(pytester.path / "build/shop.apk")
    assert [line["app"] for line in log[1:-1] if line["command"] == "start"] == ["com.shop", "com.shop"]
    assert log[-1] == "closed"


def test_options_pick_a_phone_and_start_without_a_report(pytester, core_log, without_report):
    pytester.makepyfile(TWO_TESTS)
    options = ["--rocket-apk=shop.apk", "--rocket-serial=PHONE"]
    pytester.runpytest(*options).assert_outcomes(passed=2)
    log = core_log()
    assert log[0] == []
    assert log[1]["serial"] == "PHONE"


def test_failure_points_at_the_test_line_only(pytester, core_log):
    pytester.makepyfile('def test_it(app):\n    app.button("No").tap()')
    result = pytester.runpytest("--rocket-apk=shop.apk")
    result.assert_outcomes(failed=1)
    result.stdout.fnmatch_lines(['>*app.button("No").tap()', 'E*Not found in 5 s: app.button("No")'])
    assert "def _run" not in result.stdout.str()


def test_next_test_gets_a_new_agent_after_a_lost_connection(pytester, core_log):
    pytester.makepyfile(
        'def test_lost(app):\n    app.button("Cut off").tap()\ndef test_next(app):\n    app.button("Log in").tap()'
    )
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(failed=1, passed=1)
    assert commands(core_log()) == ["prepare", "install", "start", "tap", "prepare", "start", "tap", "stop"]


def test_apk_setting_works_without_a_settings_file(pytester, core_log):
    pytester.makepyfile("def test_it(app):\n    pass")
    pytester.runpytest("-o", "rocket_apk=shop.apk").assert_outcomes(passed=1)
    assert core_log()[2]["apk"] == str(pytester.path / "shop.apk")


def test_installed_app_is_used_without_installing(pytester, core_log):
    pytester.makeini("[pytest]\nrocket_app = com.ready")
    pytester.makepyfile("def test_it(app):\n    pass")
    pytester.runpytest().assert_outcomes(passed=1)
    log = core_log()
    assert commands(log) == ["prepare", "start", "stop"]
    assert log[2]["app"] == "com.ready"


def test_timeout_setting_reaches_every_command(pytester, core_log):
    pytester.makeini("[pytest]\nrocket_app = com.ready\nrocket_timeout = 15")
    pytester.makepyfile(
        "def test_it(app):\n    assert app.name == 'com.ready'\n    app.item().button('Yes').tap()"
    )
    pytester.runpytest().assert_outcomes(passed=1)
    assert [line["timeout_ms"] for line in core_log() if "target" in line] == [15000]


def test_app_option_wins_over_the_apk_setting(pytester, core_log):
    pytester.makepyfile("def test_it(app):\n    pass")
    pytester.runpytest("--rocket-app=com.ready").assert_outcomes(passed=1)
    log = core_log()
    assert commands(log) == ["prepare", "start", "stop"]
    assert log[2]["app"] == "com.ready"


def test_apk_from_the_command_line_wins_over_an_installed_app(pytester, core_log):
    pytester.makeini("[pytest]\nrocket_app = com.ready")
    pytester.makepyfile("def test_it(app):\n    pass")
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(passed=1)
    assert commands(core_log()) == ["prepare", "install", "start", "stop"]


def test_missing_apk_setting_is_explained(pytester, core_log):
    pytester.makepyfile(TWO_TESTS)
    result = pytester.runpytest()
    result.assert_outcomes(errors=2)
    result.stdout.fnmatch_lines(["*Set the APK: --rocket-apk*"])


def test_runs_without_phone_tests_do_not_start_the_core(pytester, core_log, tmp_path):
    pytester.makepyfile("def test_plain():\n    pass")
    pytester.runpytest().assert_outcomes(passed=1)
    assert not (tmp_path / "log.jsonl").exists()


def test_every_test_gets_a_page_and_a_failure_names_it(pytester, core_log):
    trace = pytester.mkdir("rocket-report")
    (trace / "notes.html").write_text("foreign")
    (trace / ".rocket-report").touch()
    pytester.makepyfile(
        test_shop='def test_good(app):\n    app.button("Yes").tap()\ndef test_bad(app):\n    app.button("No").tap()'
    )
    result = pytester.runpytest("--rocket-apk=shop.apk")
    result.assert_outcomes(passed=1, failed=1)
    assert sorted(path.name for path in trace.glob("*.html")) == [
        "001-test_shop-py-test_good.html",
        "002-test_shop-py-test_bad.html",
        "index.html",
        "notes.html",
    ]
    result.stdout.fnmatch_lines(["*Rocket report*", "*002-test_shop-py-test_bad.html"])
    good, bad = (
        (trace / f"00{name}.html").read_text()
        for name in ("1-test_shop-py-test_good", "2-test_shop-py-test_bad")
    )
    assert "Yes" in good and "passed" in good and "test_shop.py:2" in good
    assert "No" in bad and "failed" in bad and "Not found in 5 s" in bad
    assert "Yes&quot;).tap" not in bad


def test_steps_of_a_broken_fixture_are_shown_too(pytester, core_log):
    pytester.makepyfile(
        test_shop="""
import pytest
@pytest.fixture
def shop(app):
    app.button("No").tap()
def test_it(shop):
    pass
"""
    )
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(errors=1)
    assert "failed" in (pytester.path / "rocket-report/001-test_shop-py-test_it.html").read_text()


def test_a_page_that_cannot_be_written_does_not_fail_the_run(pytester, core_log):
    pytester.makepyfile(
        'import shutil\ndef test_it(app, pytestconfig):\n    shutil.rmtree(pytestconfig.rootpath / "rocket-report")'
    )
    result = pytester.runpytest("--rocket-apk=shop.apk")
    result.assert_outcomes(passed=1, warnings=1)


def test_without_the_option_nothing_is_written_and_a_failure_tells_about_it(
    pytester, core_log, without_report
):
    pytester.makepyfile(BAD_AND_GOOD)
    result = pytester.runpytest("--rocket-apk=shop.apk")
    result.assert_outcomes(failed=1, passed=1)
    result.stdout.fnmatch_lines(["*add --rocket-report FOLDER"])
    assert not (pytester.path / "rocket-report").exists()
    assert "add --rocket-report" not in pytester.runpytest("--rocket-apk=shop.apk", "-k", "good").stdout.str()


ALLURE = """
attached = []

class attachment_type:
    PNG = "png"
    TEXT = "text"
    HTML = "html"

class attach:
    def __new__(cls, body, name, kind):
        attached.append((name, kind, body))

    @staticmethod
    def file(path, name, kind):
        attached.append((name, kind, path))
"""


@pytest.mark.parametrize("options", [[], ["--rocket-report=rocket-report"]])
def test_allure_gets_the_screen_of_a_failure(pytester, core_log, without_report, options):
    pytester.makepyfile(allure=ALLURE, test_shop=BAD_AND_GOOD)
    pytester.makeconftest("""
import allure

def pytest_configure(config):
    config.pluginmanager.register(object(), "allure_listener")

def pytest_unconfigure():
    print("ATTACHED", [(name, kind, body if kind != "html" else "") for name, kind, body in allure.attached])
""")
    result = pytester.runpytest_subprocess("--rocket-apk=shop.apk", *options)
    result.assert_outcomes(failed=1, passed=1)
    output = result.stdout.str()
    expected = (
        "[('Rocket report', 'html', '')]"
        if options
        else "[('Screen', 'png', b'PNG'), ('Screen as text', 'text', "
    )
    assert f"ATTACHED {expected}" in output
    assert "add --rocket-report" not in output


SIGNED_IN = """
import pytest

@pytest.fixture
def signed_in(app):
    if not app.load_state("signed in"):
        app.clear_data()
        app.button("Log in").tap()
        app.save_state("signed in")
    return app

def test_first(signed_in):
    signed_in.item().tap()

def test_second(signed_in):
    signed_in.item().tap()

def test_clean(app):
    app.clear_data()

def test_third(signed_in):
    signed_in.item().tap()
"""


def test_a_fixture_signs_in_once_until_the_data_is_cleared(pytester, core_log):
    pytester.makepyfile(SIGNED_IN)
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(passed=4)
    sign_in = ["clear_data", "tap", "save_state", "open"]
    assert commands(core_log()) == [
        *["prepare", "install", "start", *sign_in, "tap"],
        *["start", "load_state", "tap"],
        *["start", "clear_data"],
        *["start", "load_state", *sign_in, "tap"],
        "stop",
    ]


def test_a_failed_sign_in_is_not_saved(pytester, core_log):
    pytester.makepyfile(SIGNED_IN.replace("Log in", "No"))
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(passed=1, errors=3)
    assert "save_state" not in commands(core_log())


def test_two_processes_use_two_phones(pytester, core_log):
    pytest.importorskip("xdist")
    trace = pytester.mkdir("rocket-report")
    pytester.makepyfile(TWO_TESTS)
    options = ["--rocket-apk=shop.apk", "--rocket-serial=A,B", "-n2"]
    pytester.runpytest_subprocess(*options).assert_outcomes(passed=2)
    log = core_log()
    folders = [line[1] for line in log if isinstance(line, list)]
    assert sorted(folders) == [str(trace / "gw0"), str(trace / "gw1")]
    assert {line["serial"] for line in log if isinstance(line, dict) and line["command"] == "prepare"} == {
        "A,B"
    }
    assert len(list(trace.glob("gw*/*.html"))) == 2


def test_more_processes_than_phones_touch_no_phone(pytester, core_log, tmp_path):
    pytest.importorskip("xdist")
    pytester.makepyfile(TWO_TESTS)
    result = pytester.runpytest_subprocess("--rocket-apk=shop.apk", "-n2")
    result.assert_outcomes(errors=2)
    result.stdout.fnmatch_lines(["*more processes than phones*"])
    assert not (tmp_path / "log.jsonl").exists()


def test_a_new_agent_starts_on_the_same_phone(pytester, core_log):
    pytester.makepyfile(
        'def test_lost(app):\n    app.button("Cut off").tap()\ndef test_next(app):\n    app.button("Log in").tap()'
    )
    pytester.runpytest("--rocket-apk=shop.apk", "--rocket-serial=A,B").assert_outcomes(failed=1, passed=1)
    serials = [line["serial"] for line in core_log()[1:-1] if line["command"] == "prepare"]
    assert serials == ["A,B", "A"]


def test_a_state_that_was_not_saved_whole_is_never_used(pytester, core_log):
    pytester.makepyfile(SIGNED_IN)
    pytester.makeconftest(
        """
import pytest
from rocket import Core, RocketError

run = Core.run

def fail(core, command, **fields):
    if command == "save_state":
        run(core, command, **fields)
        raise RocketError({"error": "state_failed"})
    return run(core, command, **fields)

@pytest.fixture(autouse=True)
def full_phone(monkeypatch):
    monkeypatch.setattr(Core, "run", fail)
"""
    )
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(passed=1, errors=3)
    assert "load_state" not in commands(core_log())


def test_odd_characters_and_a_broken_trace_do_not_stop_the_run(pytester, core_log):
    pytester.makepyfile(
        """
def test_odd(app):
    raise AssertionError("half " + chr(0xD83D))

def test_broken(app, pytestconfig):
    (pytestconfig.rootpath / "rocket-report/steps.jsonl").write_bytes(bytes(9))

def test_last(app):
    pass
"""
    )
    result = pytester.runpytest("--rocket-apk=shop.apk")
    result.assert_outcomes(passed=2, failed=1, warnings=2)
    assert (
        pytester.path
        / "rocket-report/001-test_odd_characters_and_a_broken_trace_do_not_stop_the_run-py-test_odd.html"
    ).exists()


def test_typed_text_stays_out_of_the_page(pytester, core_log):
    pytester.makepyfile(
        'def test_it(app):\n    app.field("Password").fill("secret-123")\n    app.button("Yes").tap()'
    )
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(passed=1)
    [page] = (pytester.path / "rocket-report").glob("0*.html")
    assert "secret-123" not in page.read_text()
    assert ".py:2" in page.read_text()
    assert "app.button(&quot;Yes&quot;).tap()" in page.read_text()


def test_a_busy_trace_folder_is_explained(pytester, core_log, tmp_path):
    (tmp_path / "fake-core").write_text("#!/bin/sh\nexit 75")
    pytester.makepyfile("def test_it(app):\n    pass")
    result = pytester.runpytest("--rocket-apk=shop.apk")
    result.assert_outcomes(errors=1)
    result.stdout.fnmatch_lines(["*Another run is writing*"])


def test_a_second_attempt_gets_a_page_of_its_own(pytester, core_log):
    pytester.makepyfile(
        """
attempts = []

def test_it(app):
    attempts.append(1)
    assert len(attempts) == 2, "first try"
"""
    )
    pytester.makeconftest(
        """
from _pytest.runner import runtestprotocol

def pytest_runtest_protocol(item, nextitem):
    runtestprotocol(item, nextitem=item, log=False)
    runtestprotocol(item, nextitem=nextitem)
    return True
"""
    )
    pytester.runpytest("--rocket-apk=shop.apk")
    [page] = (pytester.path / "rocket-report").glob("0*.html")
    assert "first try" not in page.read_text()


@pytest.mark.parametrize(("wanted", "films"), [("all", 2), ("failed", 1)])
def test_a_video_of_the_test_is_on_its_page(pytester, core_log, wanted, films):
    pytester.makepyfile(BAD_AND_GOOD)
    pytester.runpytest("--rocket-apk=shop.apk", f"--rocket-video={wanted}").assert_outcomes(
        failed=1, passed=1
    )
    trace = pytester.path / "rocket-report"
    assert len(list(trace.glob("*.mp4"))) == films
    for page in trace.glob("0*.html"):
        text = page.read_text()
        assert (f'src="{page.stem}.mp4"' in text) == page.with_suffix(".mp4").exists()
        assert "_video()" not in text and "stop_video" not in text
    sent = commands(core_log())
    assert sent[2:6] == ["start", "start_video", "tap", "stop_video"]


def test_a_lost_video_is_only_a_warning(pytester, core_log, monkeypatch):
    monkeypatch.setenv("NO_VIDEO", "1")
    pytester.makepyfile(BAD_AND_GOOD)
    result = pytester.runpytest("--rocket-apk=shop.apk", "--rocket-video=all", "-W", "error")
    result.assert_outcomes(failed=1, passed=1, warnings=2)
    result.stdout.fnmatch_lines(["*No video of the test: the recorder did not stop*"])


def test_a_video_needs_a_folder(pytester, core_log, tmp_path, without_report):
    pytester.makepyfile("def test_it(app):\n    pass")
    result = pytester.runpytest("--rocket-apk=shop.apk", "--rocket-video=all")
    result.stderr.fnmatch_lines(["*Say where to put the videos: --rocket-report FOLDER"])
    assert not (tmp_path / "log.jsonl").exists()
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(passed=1)
    assert "start_video" not in commands(core_log())


def test_the_report_goes_where_the_person_says(pytester, core_log, tmp_path, without_report, monkeypatch):
    pytester.makepyfile("def test_it(app):\n    pass")
    monkeypatch.setenv("HOME", str(tmp_path))
    near, far = pytester.path / "out/run 1", tmp_path / "elsewhere"
    for option, folder in (("out/run 1", near), (str(far), far), ("~/home report", tmp_path / "home report")):
        result = pytester.runpytest("--rocket-apk=shop.apk", f"--rocket-report={option}")
        result.assert_outcomes(passed=1)
        result.stdout.fnmatch_lines([f"Rocket report: {folder}/index.html"])
        assert (folder / "001-test_the_report_goes_where_the_person_says-py-test_it.html").exists()
    assert not (pytester.path / "rocket-report").exists()


def test_a_folder_with_files_of_the_person_is_not_touched(pytester, core_log, tmp_path, without_report):
    pytester.makepyfile("def test_it(app):\n    pass")
    site = pytester.mkdir("site")
    (site / "index.html").write_text("mine")
    (site / "1-intro.html").write_text("mine")
    (site / ".lock").write_text("mine")
    result = pytester.runpytest("--rocket-apk=shop.apk", "--rocket-report=site")
    result.stderr.fnmatch_lines(["*site has other files*--rocket-report FOLDER"])
    result = pytester.runpytest("--rocket-apk=shop.apk", "--rocket-report=site/index.html")
    result.stderr.fnmatch_lines(["*needs a folder, and this is a file*"])
    assert {path.name for path in site.iterdir()} == {"index.html", "1-intro.html", ".lock"}
    assert all(path.read_text() == "mine" for path in site.iterdir())
    assert not (tmp_path / "log.jsonl").exists()


def test_a_folder_of_an_earlier_report_is_used_again(pytester, core_log):
    pytester.makepyfile("def test_it(app):\n    pass")
    folder = pytester.mkdir("rocket-report")
    (folder / ".DS_Store").touch()
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(passed=1)
    (folder / "index.html").write_text("old")
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(passed=1)
    assert (folder / "index.html").read_text() != "old"


def test_a_report_of_a_killed_run_is_used_again(pytester, core_log, tmp_path):
    program = tmp_path / "fake-core"
    core = program.read_text()
    program.write_text("#!/bin/sh\nmkdir -p rocket-report\ntouch rocket-report/steps.jsonl\nkill -9 $PPID")
    pytester.makepyfile("def test_it(app):\n    pass")
    assert pytester.runpytest_subprocess("--rocket-apk=shop.apk").ret == -9
    program.write_text(core)
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(passed=1)


def test_an_empty_name_of_the_folder_is_an_error(pytester, core_log):
    pytester.makepyfile("def test_it(app):\n    pass")
    result = pytester.runpytest("--rocket-apk=shop.apk", "--rocket-report=")
    result.stderr.fnmatch_lines(["*has other files*--rocket-report FOLDER"])


def test_a_video_of_a_test_that_fails_at_its_end_is_kept(pytester, core_log):
    pytester.makepyfile("""
import pytest

@pytest.fixture
def cart(app):
    yield
    assert False

def test_it(cart):
    pass
""")
    pytester.runpytest("--rocket-apk=shop.apk", "--rocket-video=failed").assert_outcomes(passed=1, errors=1)
    assert len(list((pytester.path / "rocket-report").glob("*.mp4"))) == 1


def test_the_screen_at_the_end_of_a_test_gets_into_the_report(pytester, core_log):
    pytester.makepyfile(TWO_TESTS)
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(passed=2)
    assert [line.get("command") for line in core_log()[1:-1]].count("screenshot") == 2


def test_the_page_of_a_failed_assert_has_the_last_screen_at_once(pytester, core_log):
    pytester.makepyfile("def test_it(app):\n    app.button('Yes').tap()\n    assert False")
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(failed=1)
    assert [line.get("command") for line in core_log()[1:-1]].count("screenshot") == 2
