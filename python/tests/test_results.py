import json
from fcntl import LOCK_EX, flock

import pytest

from rocket.results import last_steps, render_run

ERROR = {"title": "Not found in 5 s: <b>", "hint": "Pick one"}


def shop_run(pytester, code, *options):
    pytester.makepyfile(test_shop=code)
    result = pytester.runpytest("--rocket-apk=shop.apk", *options)
    folder = pytester.path / "rocket-report"
    return result, json.loads((folder / "results.json").read_text()), (folder / "index.html").read_text()


def run(*tests, finished=True):
    counts = {
        outcome: sum(test["outcome"] == outcome for test in tests)
        for outcome in ("failed", "passed", "skipped")
    }
    return {
        "started_at": "2026-12-23T10:00:00+05:00",
        "duration_s": 61.0,
        "finished": finished,
        **counts,
        "tests": tests,
    }


def one(name, outcome, **fields):
    return {"name": name, "outcome": outcome, "duration_s": 1.5, "page": None, **fields}


def test_a_run_has_one_report_with_every_outcome(pytester, core_log):
    result, results, page = shop_run(
        pytester,
        """
import pytest

def test_good(app):
    app.button("Yes").tap()

def test_bad(app):
    app.button("Yes").tap()
    app.button("No").tap()

@pytest.mark.skip(reason="later")
def test_later(app):
    pass

def test_plain():
    pass
""",
    )
    result.stdout.fnmatch_lines(["Rocket report: *rocket-report/index.html"])
    assert (results["passed"], results["failed"], results["skipped"], results["finished"]) == (1, 1, 1, True)
    good, bad, later = results["tests"]
    assert (good["name"], good["outcome"], good["page"]) == (
        "test_shop.py::test_good",
        "passed",
        "001-test_shop-py-test_good.html",
    )
    assert "error" not in good and "last_steps" not in good
    assert later["outcome"] == "skipped" and later["page"] is None
    assert bad["error"] == {
        "code": "not_found",
        "title": 'Not found in 5 s: app.button("No")',
        "locator": 'app.button("No")',
        "did_you_mean": ['app.button("No, thanks")'],
        "screen": ['button "No, thanks"'],
    }
    assert [(step["code"], step["ok"]) for step in bad["last_steps"][-2:]] == [
        ('app.button("Yes").tap()', True),
        ('app.button("No").tap()', False),
    ]
    assert bad["last_steps"][-1]["line"].startswith("test_shop.py:8")
    assert 'href="002-test_shop-py-test_bad.html"' in page
    assert "test_plain" not in page


@pytest.mark.parametrize(
    ("code", "title"),
    [
        ("    assert app.name == 'other'", "AssertionError: assert 'com.shop' == 'other'"),
        ("    raise ValueError", "ValueError"),
        ("    app.button('Cut off').tap()", "connection_lost: eof"),
        ("    app.should(lambda app: False, timeout=0)", "app: the check <lambda> did not pass. Waited 0 s."),
    ],
)
def test_any_error_has_a_title(pytester, core_log, code, title):
    _, results, _ = shop_run(pytester, f"def test_it(app):\n{code}")
    assert results["tests"][0]["error"]["title"] == title


def test_a_failed_check_shows_the_screen_once(pytester, core_log):
    _, results, _ = shop_run(pytester, "def test_it(app):\n    app.should(lambda app: False, timeout=0)")
    assert results["tests"][0]["error"]["screen"] == ['text   "Cart"', 'button "Remove"']


def test_an_error_before_the_app_starts_is_in_the_report(pytester, core_log):
    pytester.makepyfile("def test_it(app):\n    pass")
    pytester.runpytest().assert_outcomes(errors=1)
    [test] = json.loads((pytester.path / "rocket-report/results.json").read_text())["tests"]
    assert test["outcome"] == "failed" and test["page"] is None
    assert "Set the APK" in test["error"]["title"]


def test_an_error_after_the_test_fails_it(pytester, core_log):
    _, results, _ = shop_run(
        pytester,
        """
import pytest

@pytest.fixture
def shop(app):
    yield app
    app.button("Two").tap()

def test_it(shop):
    pass
""",
    )
    assert (results["failed"], results["passed"]) == (1, 0)
    assert results["tests"][0]["error"]["code"] == "ambiguous"


def test_a_stopped_run_says_so(pytester, core_log):
    shop_run(
        pytester,
        """
import json

def test_first(app):
    pass

def test_second(app, pytestconfig):
    results = json.loads((pytestconfig.rootpath / "rocket-report/results.json").read_text())
    assert not results["finished"]
    assert [test["name"] for test in results["tests"]] == ["test_shop.py::test_first"]
""",
    )[0].assert_outcomes(passed=2)


def test_a_run_without_phone_tests_or_the_option_leaves_no_report(pytester, core_log, monkeypatch):
    pytester.makepyfile(test_plain="def test_plain():\n    pass")
    assert "Rocket report" not in pytester.runpytest().stdout.str()
    pytester.makepyfile(test_shop="def test_it(app):\n    pass")
    monkeypatch.delenv("PYTEST_ADDOPTS")
    assert "Rocket report" not in pytester.runpytest("--rocket-apk=a.apk").stdout.str()
    assert not (pytester.path / "rocket-report").exists()


def test_a_run_that_found_the_folder_busy_keeps_the_report_of_the_other(pytester, core_log, tmp_path):
    (tmp_path / "fake-core").write_text("#!/bin/sh\nexit 75")
    folder = pytester.mkdir("rocket-report")
    (folder / "results.json").write_text("other")
    (folder / ".rocket-report").touch()
    pytester.makepyfile("def test_it(app):\n    pass")
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(errors=1)
    assert (folder / "results.json").read_text() == "other"


def test_processes_share_one_report(pytester, core_log):
    pytest.importorskip("xdist")
    pytester.makepyfile(
        "def test_a(app):\n    app.button('Yes').tap()\ndef test_b(app):\n    app.button('No').tap()"
    )
    pytester.runpytest_subprocess("--rocket-apk=shop.apk", "--rocket-serial=A,B", "-n2")
    folder = pytester.path / "rocket-report"
    results = json.loads((folder / "results.json").read_text())
    assert (results["passed"], results["failed"], results["finished"]) == (1, 1, True)
    assert all(
        test["page"].startswith("gw") and (folder / test["page"]).exists() for test in results["tests"]
    )
    assert not list(folder.glob("gw*/results.json"))


def test_failures_come_first_and_text_is_escaped():
    page = render_run(run(one("a[<i>]", "passed", page="gw0/a#1.html"), one("b", "failed", error=ERROR)))
    assert page.index('class="failed"') < page.index('class="passed"')
    assert "Not found in 5 s: &lt;b&gt;" in page and "Pick one" in page
    assert '<a href="gw0/a%231.html">a[&lt;i&gt;]</a>' in page
    assert "<b>b" not in page and "<i>" not in page
    assert "1 min 1 s" in page and "not finished" not in page


def test_phones_are_named_when_there_are_several():
    first, second = one("a", "passed", phone="A"), one("a", "passed", phone="B")
    assert "a · A" in render_run(run(first, second))
    assert " · A" not in render_run(run(first, first))


def test_an_unfinished_run_is_marked():
    assert "not finished" in render_run(run(finished=False))


def test_only_the_last_steps_are_kept():
    steps = [
        {"command": "find_all", "target": {"role": "item"}, "source": str(n), "ok": True, "duration_ms": 1}
        for n in range(15)
    ]
    assert [step["line"] for step in last_steps(steps)] == [str(n) for n in range(5, 15)]


@pytest.mark.parametrize("option", ["--rocket-apk=shop.apk", "--rocket-app=com.ready"])
def test_odd_failures_do_not_break_the_run(pytester, core_log, option):
    pytester.makepyfile(
        """
import pytest

class Odd(Exception):
    def __str__(self):
        raise RuntimeError("boom")

@pytest.mark.xfail(strict=True)
def test_passes():
    pass

def test_odd():
    raise Odd

def test_last():
    pass
"""
    )
    pytester.runpytest(option).assert_outcomes(failed=2, passed=1)


def test_a_strict_xfail_that_passes_is_a_failure_with_a_title(pytester, core_log):
    code = "import pytest\n@pytest.mark.xfail(strict=True)\ndef test_it(app):\n    pass"
    _, results, _ = shop_run(pytester, code)
    assert results["failed"] == 1 and "XPASS" in results["tests"][0]["error"]["title"]


def test_an_app_asked_for_inside_the_test_is_in_the_report(pytester, core_log):
    code = "def test_it(request):\n    request.getfixturevalue('app').button('No').tap()"
    _, results, _ = shop_run(pytester, code)
    assert (results["failed"], results["tests"][0]["error"]["code"]) == (1, "not_found")


@pytest.mark.parametrize(
    ("body", "options"), [("raise KeyboardInterrupt", ()), ("assert False", ("-x",)), ("assert False", ())]
)
def test_only_a_run_that_reached_its_end_is_finished(pytester, core_log, body, options):
    pytester.makepyfile(
        f"def test_a(app):\n    pass\ndef test_b(app):\n    {body}\ndef test_c(app):\n    pass"
    )
    pytester.runpytest_subprocess("--rocket-apk=shop.apk", *options)
    results = json.loads((pytester.path / "rocket-report/results.json").read_text())
    assert results["finished"] is (body == "assert False" and not options)


def test_a_report_that_cannot_be_written_does_not_stop_the_run(pytester, core_log):
    pytester.makepyfile(
        """
def test_a(app, pytestconfig):
    (pytestconfig.rootpath / "rocket-report/index.html").mkdir()
    (pytestconfig.rootpath / "rocket-report/steps.jsonl").write_bytes(bytes(9))

def test_b(app):
    pass
"""
    )
    result = pytester.runpytest("--rocket-apk=shop.apk", "-W", "error")
    result.assert_outcomes(passed=2, warnings=2)
    result.stdout.fnmatch_lines(["No Rocket report: *Is a directory*"])


def test_a_second_run_leaves_the_report_of_the_first_alone(pytester, core_log):
    folder = pytester.mkdir("rocket-report")
    (folder / "results.json").write_text("first")
    (folder / ".rocket-report").touch()
    pytester.makepyfile("def test_it(app):\n    pass")
    with (folder / ".report.lock").open("w") as lock:
        flock(lock, LOCK_EX)
        result = pytester.runpytest("--rocket-apk=shop.apk")
        result.stdout.fnmatch_lines(["No Rocket report: another run is writing*"])
        assert (folder / "results.json").read_text() == "first"
    pytester.runpytest("--rocket-apk=shop.apk")
    assert json.loads((folder / "results.json").read_text())["passed"] == 1


def test_a_refused_run_that_starts_with_a_skip_does_not_touch_the_folder(pytester, core_log, tmp_path):
    (tmp_path / "fake-core").write_text("#!/bin/sh\nexit 75")
    pytester.makepyfile(
        "import pytest\n@pytest.mark.skip\ndef test_a(app):\n    pass\ndef test_b(app):\n    pass"
    )
    pytester.runpytest("--rocket-apk=shop.apk").assert_outcomes(skipped=1, errors=1)
    assert not (pytester.path / "rocket-report/results.json").exists()


def test_a_crashed_process_is_a_failure(pytester, core_log):
    pytest.importorskip("xdist")
    pytester.makepyfile(
        "import os\ndef test_a(app):\n    pass\ndef test_b(app):\n    os._exit(3)\ndef test_c(app):\n    pass"
    )
    pytester.runpytest_subprocess("--rocket-apk=shop.apk", "--rocket-serial=A,B", "-n2")
    results = json.loads((pytester.path / "rocket-report/results.json").read_text())
    assert (results["passed"], results["failed"]) == (2, 1)
    [crashed] = [test for test in results["tests"] if test["outcome"] == "failed"]
    assert crashed["name"].endswith("::test_b") and "crashed" in crashed["error"]["title"]


def test_the_same_test_on_two_phones_is_two_results(pytester, core_log):
    pytest.importorskip("xdist")
    pytester.makepyfile("def test_it(app):\n    pass")
    pytester.runpytest_subprocess("--rocket-apk=shop.apk", "--rocket-serial=A,B", "-n2", "--dist=each")
    folder = pytester.path / "rocket-report"
    tests = json.loads((folder / "results.json").read_text())["tests"]
    assert len(tests) == 2 and len({test["page"] for test in tests}) == 2
