import re
from typing import Any

from rocket.code import locator, quoted

SECRET = "ROCKET_PASSWORD"
HOME = 'app.press("home")'
SCROLL = re.compile(r'app\.scroll\("(\w+)"\)')
SIDEWAYS = ("left", "right")


def add_act(lines: list[str], act: dict[str, Any], app_name: str) -> None:
    if lines[-1:] == [HOME]:
        if act["app"] != app_name:
            return
        lines.append("app.open()")
    names = act["locators"]
    element = locator(names[0]) if names else "app"
    match act["do"]:
        case "press" if act["key"] == "hide_keyboard":
            lines.append("app.hide_keyboard()")
        case "press":
            lines.append(f"app.press({quoted(act['key'])})")
        case "scroll" | "swipe":
            lines.append(f"{element}.{act['do']}({quoted(act['direction'])})")
        case "pinch":
            lines.append(f"{element}.pinch({act['scale']:g})")
        case kind if not names:
            x, y = act["point"]
            lines.append(f"# {kind} at {x}, {y}: nothing with a name here")
        case "fill":
            if lines[-1:] == [f"{element}.tap()"]:
                lines.pop()
            text = act.get("text")
            value = f'os.environ["{SECRET}"]' if text is None else quoted(text)
            lines.append(f"{element}.fill({value})")
        case "tap" if act["again"] and lines[-1:] == [f"{element}.tap()"]:
            lines[-1] = f"{element}.double_tap()"
        case kind:
            if act["in_list"] and (way := take_scrolls(lines)):
                lines.append(f"{element}.scroll_to({'' if way == 'down' else quoted(way)})")
            lines.append(f"{element}.{kind}()")


def take_scrolls(lines: list[str]) -> str | None:
    last = None
    while lines and (scroll := SCROLL.fullmatch(lines[-1])):
        way = scroll[1]
        if last and (way in SIDEWAYS) != (last in SIDEWAYS):
            break
        last = last or way
        lines.pop()
    return last
