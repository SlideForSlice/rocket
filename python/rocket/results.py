import json
from collections import Counter
from datetime import datetime
from html import escape
from pathlib import Path
from typing import Any
from urllib.parse import quote

import pytest

from rocket.app import CheckError, ScreenError
from rocket.code import action
from rocket.core import RocketError

LAST_STEPS = 10
OUTCOMES = ("failed", "passed", "skipped")
STYLE = """
:root { color-scheme: light dark; --line: light-dark(#dfe3e8, #33383f); --soft: light-dark(#f4f6f8, #1d2126);
  --failed: light-dark(#c62828, #ff8a80); --passed: light-dark(#2e7d32, #81c784);
  --skipped: light-dark(#6b7280, #9aa3ad) }
* { box-sizing: border-box }
body { margin: 0 auto; max-width: 1100px; padding: 18px; font: 14px/1.45 system-ui, sans-serif;
  background: light-dark(#fff, #14171a); color: light-dark(#1b1f24, #e6e8ea) }
h1 { margin: 0; font-size: 20px }
header p { margin: 4px 0 14px; opacity: .75 }
input { position: absolute; opacity: 0; pointer-events: none }
.filter { display: inline-block; margin: 0 6px 10px 0; padding: 5px 12px; border: 1px solid var(--line);
  border-radius: 8px; cursor: pointer }
.filter:has(:checked) { background: var(--soft); border-color: currentColor }
.filter:has(:focus-visible) { outline: 2px solid; outline-offset: 2px }
article { padding: 9px 4px; border-top: 1px solid var(--line) }
article div { display: flex; gap: 12px; align-items: baseline }
article a, article div span { flex: 1; overflow-wrap: anywhere; color: inherit }
b { font-weight: 600; min-width: 56px }
.failed b { color: var(--failed) } .passed b { color: var(--passed) } .skipped b { color: var(--skipped) }
time { opacity: .7; white-space: nowrap }
p.error { margin: 4px 0 0 68px; color: var(--failed); overflow-wrap: anywhere }
p.hint { margin: 2px 0 0 68px; opacity: .8 }
body:has(#show-failed:checked) article:not(.failed), body:has(#show-passed:checked) article:not(.passed),
body:has(#show-skipped:checked) article:not(.skipped) { display: none }
"""


def failure(caught: pytest.ExceptionInfo[BaseException] | None, text: str) -> dict[str, Any]:
    if caught and isinstance(caught.value, (ScreenError, CheckError, RocketError)):
        return {name: value for name, value in caught.value.details.items() if value}
    return {"title": (caught.exconly() if caught else text).splitlines()[0]}


def last_steps(steps: list[dict[str, Any]]) -> list[dict[str, Any]]:
    return [
        {"code": action(step), "line": step["source"], "ok": step["ok"], "duration_ms": step["duration_ms"]}
        for step in steps[-LAST_STEPS:]
    ]


def save_results(folder: Path, tests: list[dict[str, Any]], started: datetime, finished: bool) -> None:
    results = {
        "started_at": started.isoformat(timespec="seconds"),
        "duration_s": round((datetime.now().astimezone() - started).total_seconds(), 1),
        "finished": finished,
        **{outcome: 0 for outcome in OUTCOMES},
        **Counter(test["outcome"] for test in tests),
        "tests": tests,
    }
    folder.mkdir(parents=True, exist_ok=True)
    text = json.dumps(results, ensure_ascii=False, indent=1)
    (folder / "results.json").write_text(text, encoding="utf-8", errors="replace")
    (folder / "index.html").write_text(render_run(results), encoding="utf-8", errors="replace")


def render_run(results: dict[str, Any]) -> str:
    counts = [("all", len(results["tests"])), *((outcome, results[outcome]) for outcome in OUTCOMES)]
    filters = "".join(
        f'<label class="filter"><input type="radio" name="show" id="show-{name}"'
        f"{' checked' if name == 'all' else ''}>{name.capitalize()} {count}</label>"
        for name, count in counts
    )
    many_phones = len({test.get("phone") for test in results["tests"]} - {None}) > 1
    tests = sorted(results["tests"], key=lambda test: OUTCOMES.index(test["outcome"]))
    state = "" if results["finished"] else " · not finished"
    return f"""<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
<title>Rocket: {results["failed"]} failed, {results["passed"]} passed</title><style>{STYLE}</style></head><body>
<header><h1>Rocket report</h1>
<p>{results["started_at"].replace("T", " ")[:19]} · {spent(results["duration_s"])}{state}</p></header>
{filters}<main>{"".join(row(test, many_phones) for test in tests)}</main></body></html>
"""


def row(test: dict[str, Any], many_phones: bool) -> str:
    name = escape(test["name"])
    if many_phones and test.get("phone"):
        name += f" · {escape(test['phone'])}"
    title = f'<a href="{quote(test["page"])}">{name}</a>' if test["page"] else f"<span>{name}</span>"
    error = test.get("error", {})
    notes = f'<p class="error">{escape(error["title"])}</p>' if error else ""
    if hint := error.get("hint"):
        notes += f'<p class="hint">{escape(hint)}</p>'
    return (
        f'<article class="{test["outcome"]}"><div><b>{test["outcome"].capitalize()}</b>{title}'
        f"<time>{spent(test['duration_s'])}</time></div>{notes}</article>"
    )


def spent(seconds: float) -> str:
    minutes, rest = divmod(round(seconds), 60)
    return f"{minutes} min {rest} s" if minutes else f"{seconds:.1f} s"
