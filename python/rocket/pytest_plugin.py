from base64 import b64decode
from collections.abc import Generator, Iterator
from contextlib import contextmanager, suppress
from datetime import datetime
from fcntl import LOCK_EX, LOCK_NB, flock
from pathlib import Path
from typing import IO, Any
from warnings import catch_warnings, simplefilter

import pytest

from rocket.app import TIMEOUT, App
from rocket.core import Core, RocketError
from rocket.report import file_name, read_steps, render
from rocket.results import failure, last_steps, save_results

CORE = pytest.StashKey[Core]()
STEPS_BEFORE = pytest.StashKey[int]()
OUTCOME = pytest.StashKey[str]()
ERRORS = pytest.StashKey[list[str]]()
TEST = pytest.StashKey[dict[str, Any]]()
REPORT_MARK = ".rocket-report"


class RunReport:
    def __init__(self, folder: Path) -> None:
        self.folder = folder
        self.started = datetime.now().astimezone()
        self.tests: dict[tuple[str, str], dict[str, Any]] = {}
        self.lock: IO[str] | None = None
        self.outcome = ""

    def pytest_runtest_logreport(self, report: pytest.TestReport) -> None:
        test = getattr(report, "rocket", None)
        if report.when == "???":
            error = {"title": str(report.longrepr).splitlines()[0]}
            test = {
                "name": report.nodeid,
                "duration_s": 0.0,
                "page": None,
                "outcome": "failed",
                "error": error,
            }
        if test:
            self.tests[getattr(report, "worker_id", ""), test["name"]] = test
            if any(test["page"] or "error" in test for test in self.tests.values()):
                self.save(finished=False)

    def pytest_sessionfinish(self, session: pytest.Session, exitstatus: int) -> None:
        stopped = exitstatus not in (0, 1) or session.shouldstop or session.shouldfail
        self.save(finished=not stopped)

    def pytest_terminal_summary(self, terminalreporter: pytest.TerminalReporter) -> None:
        if self.outcome:
            terminalreporter.write_line(self.outcome)

    def pytest_unconfigure(self) -> None:
        if self.lock:
            self.lock.close()

    def save(self, finished: bool) -> None:
        errors = [test.get("error", {}).get("code") for test in self.tests.values()]
        if not self.tests or "trace_busy" in errors:
            return
        try:
            self.take_folder()
            save_results(self.folder, list(self.tests.values()), self.started, finished)
            self.outcome = f"Rocket report: {self.folder / 'index.html'}"
        except BlockingIOError:
            self.outcome = f"No Rocket report: another run is writing to {self.folder}"
        except OSError as error:
            self.outcome = f"No Rocket report: {error}"

    def take_folder(self) -> None:
        if self.lock:
            return
        make_report_folder(self.folder)
        lock = (self.folder / ".report.lock").open("w")
        try:
            flock(lock, LOCK_EX | LOCK_NB)
        except OSError:
            lock.close()
            raise
        self.lock = lock


def pytest_addoption(parser: pytest.Parser) -> None:
    group = parser.getgroup("rocket")
    group.addoption("--rocket-apk", help="path to the APK of the app")
    group.addoption("--rocket-app", help="package name of an installed app, no APK is installed")
    group.addoption(
        "--rocket-serial",
        help="serial of the phone when there are several; for pytest -n 2 give two, with a comma",
    )
    group.addoption(
        "--rocket-report",
        metavar="FOLDER",
        help="write a report with the steps and the pictures of every test to this folder, about a quarter slower",
    )
    group.addoption(
        "--rocket-video",
        choices=("all", "failed"),
        help="add videos to the report: of all tests or only of the failed ones, needs --rocket-report",
    )
    parser.addini("rocket_apk", "path to the APK, relative to the pytest settings file")
    parser.addini("rocket_app", "package name of an installed app, no APK is installed")
    parser.addini("rocket_timeout", "seconds to wait for each command", default=str(TIMEOUT))


def pytest_configure(config: pytest.Config) -> None:
    if hasattr(config, "workerinput"):
        return
    if has_report(config):
        folder = report_folder(config)
        check_report_folder(folder)
        config.pluginmanager.register(RunReport(folder))
    elif config.getoption("rocket_video"):
        raise pytest.UsageError("Say where to put the videos: --rocket-report FOLDER")


def pytest_terminal_summary(terminalreporter: pytest.TerminalReporter, config: pytest.Config) -> None:
    is_failed = terminalreporter.stats.get("failed") or terminalreporter.stats.get("error")
    if CORE in config.stash and is_failed and not has_report(config) and not has_allure(config):
        terminalreporter.write_line(
            "To see the steps and the pictures of every test add --rocket-report FOLDER"
        )


def has_report(config: pytest.Config) -> bool:
    return config.getoption("rocket_report") is not None


def has_allure(config: pytest.Config) -> bool:
    return config.pluginmanager.has_plugin("allure_listener")


def installed_app(config: pytest.Config) -> str | None:
    if config.getoption("rocket_apk"):
        return None
    return config.getoption("rocket_app") or config.getini("rocket_app")


def apk_path(config: pytest.Config) -> Path:
    if option := config.getoption("rocket_apk"):
        return config.invocation_params.dir / option
    if setting := config.getini("rocket_apk"):
        folder = config.inipath.parent if config.inipath else config.rootpath
        return folder / setting
    raise pytest.UsageError("Set the APK: --rocket-apk PATH or rocket_apk in the pytest settings")


def report_folder(config: pytest.Config) -> Path:
    return config.invocation_params.dir / Path(config.getoption("rocket_report")).expanduser()


def check_report_folder(folder: Path) -> None:
    if folder.exists() and not folder.is_dir():
        raise pytest.UsageError(f"--rocket-report needs a folder, and this is a file: {folder}")
    files = {file.name for file in folder.iterdir()} - {".DS_Store"} if folder.is_dir() else set()
    if files and REPORT_MARK not in files:
        raise pytest.UsageError(
            f"{folder} has other files, and the report could replace them. "
            "Give a new or an empty folder: --rocket-report FOLDER"
        )


def make_report_folder(folder: Path) -> None:
    folder.mkdir(parents=True, exist_ok=True)
    (folder / REPORT_MARK).touch()


@pytest.fixture(scope="session")
def rocket_core(pytestconfig: pytest.Config) -> Iterator[Core]:
    trace = report_folder(pytestconfig) if has_report(pytestconfig) else None
    if hasattr(pytestconfig, "workerinput"):
        phones = (pytestconfig.getoption("rocket_serial") or "").split(",")
        if len(phones) < pytestconfig.workerinput["workercount"]:
            raise pytest.UsageError(
                "There are more processes than phones. Give the serials: --rocket-serial A,B"
            )
        trace = trace and trace / pytestconfig.workerinput["workerid"]
    if trace:
        make_report_folder(report_folder(pytestconfig))
    core = Core(trace)
    pytestconfig.stash[CORE] = core
    try:
        yield core
    finally:
        core.close()


@pytest.fixture(scope="session")
def rocket_app_name(rocket_core: Core, pytestconfig: pytest.Config) -> Iterator[str]:
    name = installed_app(pytestconfig)
    apk = None if name else apk_path(pytestconfig)
    rocket_core.prepare(pytestconfig.getoption("rocket_serial"))
    if apk:
        name = rocket_core.run("install", apk=str(apk)).get("app")
    if not name:
        raise pytest.UsageError("Could not read the package name: install Android SDK build-tools")
    yield name
    rocket_core.ask("stop", app=name)


@pytest.fixture
def app(
    rocket_core: Core,
    rocket_app_name: str,
    pytestconfig: pytest.Config,
    request: pytest.FixtureRequest,
) -> Iterator[App]:
    request.node.stash[STEPS_BEFORE] = rocket_core.last_id
    if not rocket_core.connected:
        rocket_core.prepare(pytestconfig.getoption("rocket_serial"))
    app = App(rocket_core, rocket_app_name, float(pytestconfig.getini("rocket_timeout")))
    rocket_core.run("start", app=rocket_app_name)
    wanted = pytestconfig.getoption("rocket_video")
    if wanted:
        with unwatched(rocket_core):
            rocket_core.run("start_video")
    yield app
    take_last_look(rocket_core)
    if wanted:
        with unwatched(rocket_core):
            save_video(rocket_core, request.node)


def take_last_look(core: Core) -> None:
    if core.trace and core.connected:
        with unwatched(core), suppress(RocketError):
            core.ask("screenshot")


@contextmanager
def unwatched(core: Core) -> Iterator[None]:
    core.is_watched = False
    try:
        yield
    finally:
        core.is_watched = True


def save_video(core: Core, item: pytest.Item) -> None:
    answer = core.ask("stop_video", video=str(core.trace / f"{page_name(item)}.mp4"))
    if not answer["ok"]:
        warn(item, f"No video of the test: {answer.get('message')}")


def warn(item: pytest.Item, text: str) -> None:
    with catch_warnings():
        simplefilter("always")
        item.warn(pytest.PytestWarning(text))


@pytest.hookimpl(wrapper=True)
def pytest_runtest_makereport(
    item: pytest.Item, call: pytest.CallInfo[None]
) -> Generator[None, pytest.TestReport, pytest.TestReport]:
    report = yield
    if report.when == "setup":
        item.stash[OUTCOME] = "passed"
        item.stash[ERRORS] = []
        item.stash[TEST] = {"name": item.nodeid, "duration_s": 0.0, "page": None}
    test = item.stash[TEST]
    test["duration_s"] = round(test["duration_s"] + report.duration, 2)
    if report.outcome != "passed":
        item.stash[OUTCOME] = report.outcome
    if report.failed:
        item.stash[ERRORS].append(report.longreprtext)
        test.setdefault("error", failure(call.excinfo, report.longreprtext))
    test["outcome"] = "failed" if item.stash[ERRORS] else item.stash[OUTCOME]
    core = item.config.stash.get(CORE, None)
    if core and core.trace and STEPS_BEFORE in item.stash and (report.failed or report.when == "teardown"):
        if report.failed:
            take_last_look(core)
        try:
            save_page(item, core)
        except (OSError, ValueError) as error:
            warn(item, f"The page of the test was not written: {error}")
        else:
            if report.failed:
                path = report_folder(item.config) / test["page"]
                report.sections.append(("Rocket report", str(path)))
                if has_allure(item.config):
                    attach_page(path)
    elif core and core.connected and report.failed and has_allure(item.config):
        attach_screen(core)
    is_rocket = STEPS_BEFORE in item.stash or "rocket_core" in getattr(item, "fixturenames", ())
    if report.when == "teardown" and is_rocket:
        report.rocket = test
    return report


def save_page(item: pytest.Item, core: Core) -> None:
    test = item.stash[TEST]
    steps = read_steps(core.trace, item.stash[STEPS_BEFORE], core.sources)
    name = page_name(item)
    film = core.trace / f"{name}.mp4"
    if item.config.getoption("rocket_video") == "failed" and not item.stash[ERRORS]:
        film.unlink(missing_ok=True)
    video = film.name if film.is_file() else ""
    path = core.trace / f"{name}.html"
    page = render(core.trace, name, steps, test["outcome"], "\n\n".join(item.stash[ERRORS]), video)
    path.write_text(page, encoding="utf-8", errors="replace")
    test["page"] = path.relative_to(report_folder(item.config)).as_posix()
    test["phone"] = core.serial
    test["steps"] = len(steps)
    if "error" in test:
        test["last_steps"] = last_steps(steps)


def page_name(item: pytest.Item) -> str:
    return file_name(item.session.items.index(item) + 1, item.nodeid)


def attach_page(path: Path) -> None:
    import allure

    allure.attach.file(str(path), "Rocket report", allure.attachment_type.HTML)


def attach_screen(core: Core) -> None:
    import allure

    with suppress(RocketError):
        image = b64decode(core.run("capture")["image"])
        allure.attach(image, "Screen", allure.attachment_type.PNG)
        text = "\n".join(core.run("snapshot")["screen"])
        allure.attach(text, "Screen as text", allure.attachment_type.TEXT)
