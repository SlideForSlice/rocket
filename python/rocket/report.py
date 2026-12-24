import json
import re
from base64 import b64encode
from html import escape
from itertools import groupby
from pathlib import Path
from typing import Any
from urllib.parse import quote

from rocket.code import action

SCREENSHOT_SCALE = 2
RESULTS = {"passed": "passed", "failed": "failed", "skipped": "skipped"}
STYLE = """
:root { color-scheme: light dark; --line: light-dark(#dfe3e8, #33383f); --soft: light-dark(#f4f6f8, #1d2126);
  --bad: light-dark(#c62828, #ff8a80); --good: light-dark(#2e7d32, #81c784); --pick: light-dark(#dbe9ff, #26405f) }
* { box-sizing: border-box }
body { margin: 0; font: 14px/1.45 system-ui, sans-serif; background: light-dark(#fff, #14171a);
  color: light-dark(#1b1f24, #e6e8ea) }
header { padding: 14px 18px; border-bottom: 1px solid var(--line) }
h1 { margin: 0; font-size: 17px; overflow-wrap: anywhere }
summary { margin-top: 8px; cursor: pointer; color: var(--bad); overflow-wrap: anywhere }
.passed { color: var(--good) } .failed { color: var(--bad) }
pre { margin: 10px 0 0; padding: 10px; max-height: 40vh; overflow: auto; background: var(--soft);
  white-space: pre-wrap; overflow-wrap: anywhere; font-size: 12.5px }
main { display: grid; grid-template-columns: minmax(280px, 2fr) 3fr; align-items: start }
nav { border-right: 1px solid var(--line); max-height: 100vh; overflow: auto; position: sticky; top: 0 }
label { display: grid; grid-template-columns: 1fr auto; gap: 2px 10px; padding: 7px 12px; cursor: pointer;
  border-bottom: 1px solid var(--line) }
label:has(:checked) { background: var(--pick) }
label:has(:focus-visible) { outline: 2px solid; outline-offset: -2px }
label.bad code { color: var(--bad) }
input { position: absolute; opacity: 0; pointer-events: none }
code { overflow-wrap: anywhere }
small { opacity: .7; overflow-wrap: anywhere }
section { display: none; padding: 14px 18px }
.shots { display: flex; flex-wrap: wrap; gap: 14px; margin-top: 10px }
figure { margin: 0; flex: 1 1 200px; max-width: max(200px, 36vh) }
figure div { position: relative }
img { display: block; width: 100%; border: 1px solid var(--line); border-radius: 8px }
i { position: absolute; width: 30px; height: 30px; margin: -15px 0 0 -15px; border-radius: 50%;
  border: 3px solid #ff1744; background: #ff174455 }
video { display: block; margin-top: 10px; max-width: 100%; max-height: 60vh; border-radius: 8px }
@media (max-width: 700px) { main { grid-template-columns: 1fr } nav { max-height: 45vh; border-right: 0 } }
"""


def read_steps(folder: Path, after: int, sources: dict[int, str]) -> list[dict[str, Any]]:
    lines = (folder / "steps.jsonl").read_text(encoding="utf-8").splitlines()
    steps = [step for step in map(json.loads, lines) if step["id"] > after]
    next_picture = None
    for step in reversed(steps):
        if (
            next_picture
            and "after" not in step
            and step["command"] in ("check", "find", "appears", "read_all")
        ):
            step["later"] = next_picture
        next_picture = step.get("before") or step.get("after") or next_picture
    return [{**step, "source": sources[step["id"]]} for step in steps if step["id"] in sources]


def render(
    folder: Path, name: str, steps: list[dict[str, Any]], outcome: str, error: str, video: str = ""
) -> str:
    groups = [list(group) for _, group in groupby(steps, key=repeat_key)]
    broken = [number for number, group in enumerate(groups) if not group[-1]["ok"]]
    chosen = broken[-1] if broken else 0
    started = steps[0]["started_at_ms"] if steps else 0
    rows = "".join(row(number, group, started, number == chosen) for number, group in enumerate(groups))
    details = "".join(detail(folder, number, group[-1]) for number, group in enumerate(groups))
    picks = "".join(
        f"body:has(#s{number}:checked) #p{number} {{ display: block }}\n" for number in range(len(groups))
    )
    seconds = (steps[-1]["started_at_ms"] - started + steps[-1]["duration_ms"]) / 1000 if steps else 0
    film = f'<video controls preload="metadata" src="{quote(video)}"></video>' if video else ""
    return f"""<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; media-src 'self' file:; style-src 'unsafe-inline'">
<title>{escape(name)}</title><style>{STYLE}{picks}</style></head><body>
<header><h1>{escape(name)}</h1>
<span class="{outcome}">{RESULTS[outcome]}</span> · {len(steps)} steps · {seconds:.1f} s
{problem(error)}{film}</header>
<main><nav>{rows}</nav><div>{details}</div></main></body></html>
"""


def problem(error: str) -> str:
    if not error:
        return ""
    lines = [line[1:].strip() for line in error.splitlines() if line.startswith("E ")]
    short = lines[0] if lines else error.splitlines()[0]
    return f"<details><summary>{escape(short)}</summary><pre>{escape(error)}</pre></details>"


def repeat_key(step: dict[str, Any]) -> tuple[Any, ...]:
    unique = step["id"] if "before" in step or "after" in step or not step["ok"] else None
    return action(step), step["source"], unique


def row(number: int, group: list[dict[str, Any]], started: int, chosen: bool) -> str:
    first, last = group[0], group[-1]
    times = f" ×{len(group)}" if len(group) > 1 else ""
    spent = sum(step["duration_ms"] for step in group)
    return (
        f'<label class="{"good" if last["ok"] else "bad"}">'
        f'<code><input type="radio" name="step" id="s{number}"{" checked" if chosen else ""}>'
        f"{escape(action(last))}{times}</code>"
        f"<small>{spent:.0f} ms</small>"
        f"<small>{escape(last['source'])}</small>"
        f"<small>{(first['started_at_ms'] - started) / 1000:.1f} s</small></label>"
    )


def detail(folder: Path, number: int, step: dict[str, Any]) -> str:
    failure = "" if step["ok"] else f"<pre>{escape(step['error'])}: {escape(step.get('message', ''))}</pre>"
    shots = "".join(
        shot(folder / step[moment], title, step.get("point") if moment == "before" else None)
        for moment, title in (("before", "Before"), ("after", "After"), ("later", "A moment later"))
        if moment in step
    )
    return (
        f'<section id="p{number}"><code>{escape(action(step))}</code><br><small>{escape(step["source"])}</small>'
        f'{failure}<div class="shots">{shots or "<small>This step has no pictures</small>"}</div></section>'
    )


def shot(path: Path, title: str, point: list[int] | None) -> str:
    image = path.read_bytes()
    mark = ""
    if point and (size := jpeg_size(image)):
        left, top = (100 * place / (side * SCREENSHOT_SCALE) for place, side in zip(point, size))
        mark = f'<i style="left:{left:.2f}%;top:{top:.2f}%"></i>'
    data = b64encode(image).decode()
    return (
        f'<figure><figcaption>{title}</figcaption><div><img alt="{title}" src="data:image/jpeg;base64,{data}">'
        f"{mark}</div></figure>"
    )


def jpeg_size(image: bytes) -> tuple[int, int] | None:
    place = 2
    while place + 9 <= len(image) and image[place] == 0xFF:
        length = int.from_bytes(image[place + 2 : place + 4])
        if image[place + 1] in (0xC0, 0xC1, 0xC2):
            height, width = (int.from_bytes(image[place + at : place + at + 2]) for at in (5, 7))
            return width, height
        place += 2 + length
    return None


def file_name(number: int, node_id: str) -> str:
    return f"{number:03}-{re.sub(r'[^A-Za-z0-9_]+', '-', node_id)[-120:].strip('-')}"
