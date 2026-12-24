import argparse
from pathlib import Path

from rocket.app import App
from rocket.core import Core
from rocket.inspector import Inspector
from rocket.touches import SECRET


def main() -> None:
    parser = argparse.ArgumentParser(prog="python -m rocket")
    commands = parser.add_subparsers(required=True, metavar="record")
    record = commands.add_parser(
        "record", help="record a test: use the app on the phone and Rocket writes the code"
    )
    record.add_argument("file", type=Path, help="where to save it, for example tests/test_login.py")
    source = record.add_mutually_exclusive_group(required=True)
    source.add_argument("--app", help="package name of an installed app")
    source.add_argument("--apk", type=Path, help="APK to install")
    record.add_argument("--serial", help="serial of the phone when there are several")
    record.add_argument("--clear-data", action="store_true", help="erase the data of the app first")
    options = parser.parse_args()
    if options.file.exists():
        parser.error(f"{options.file} already exists, choose another name")
    if not options.file.parent.is_dir():
        parser.error(f"there is no folder {options.file.parent}")
    record_test(options.file, options.app, options.apk, options.serial, options.clear_data)


def record_test(file: Path, name: str | None, apk: Path | None, serial: str | None, clear_data: bool) -> None:
    core = Core()
    try:
        core.prepare(serial)
        if apk:
            name = core.run("install", apk=str(apk.resolve())).get("app")
        if not name:
            raise SystemExit("Could not read the package name: install Android SDK build-tools")
        core.run("start", app=name)
        app = App(core, name)
        if clear_data:
            app.clear_data()
        inspector = Inspector(app, "Save the test")
        try:
            inspector.run()
        except KeyboardInterrupt:
            print()
        finally:
            if inspector.lines:
                lines = ["app.clear_data()", *inspector.lines] if clear_data else inspector.lines
                file.write_text(as_test(lines), encoding="utf-8")
                print(f"Saved: {file}")
            else:
                print("Nothing was recorded")
        core.run("stop", app=name)
    finally:
        core.close()


def as_test(lines: list[str]) -> str:
    start = "import os\n\n\n" if any(SECRET in line for line in lines) else ""
    body = "\n".join(f"    {line}" for line in lines)
    if all(line.startswith("#") for line in lines):
        body += "\n    pass"
    return f"{start}def test_recorded(app):\n{body}\n"


if __name__ == "__main__":
    main()
