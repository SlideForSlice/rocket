from base64 import b64decode
from collections.abc import Callable
from dataclasses import dataclass, replace
from hashlib import sha256
from pathlib import Path
from time import monotonic, sleep
from typing import Any, Literal, Self

from rocket.code import FINDERS as KINDS
from rocket.code import locator, quoted
from rocket.core import Core, RocketError, on_screen
from rocket.inspector import pause

TIMEOUT = 5.0
SCROLL_TIMEOUT = 30.0
SHORTEST_LOOK = 1.0
BETWEEN_CHECKS = 0.05
PINCH_MS = 400

Direction = Literal["up", "down", "left", "right"]
Key = Literal["back", "home", "enter", "delete", "tab", "search"]
Orientation = Literal["portrait", "landscape"]
Theme = Literal["light", "dark"]

PROBLEMS = {
    "ambiguous": "Several elements match",
    "disabled": "The element is disabled",
    "moving": "The element did not stop moving",
    "covered": "Something covers the element",
    "still_visible": "The element is still on the screen",
    "not_injected": "Android rejected the touch",
    "not_confirmed": "Android did not confirm the touch, it may have worked or not",
    "not_editable": "The field did not accept the text",
    "not_applied": "The field shows another text",
    "not_typable": "The keyboard has no keys for this text",
    "not_checkable": "Android does not know whether this is on or off",
    "not_scrollable": "There is nothing to scroll",
    "endless": "The list did not end",
    "no_screen": "No app window is active",
}
ADVICE = {
    "ambiguous": "Pick one with .first, .last or .nth(1), or search inside another element: app.sheet().button(…).",
    "moving": "Call app.wait_still() first, or wait longer: timeout=20.",
    "covered": "If it is the keyboard, call app.hide_keyboard() first.",
    "not_confirmed": "Check the screen before you repeat the action.",
    "not_editable": "Try .type(…): it presses the keys one by one.",
    "not_applied": "The app may format the text. For a field with a mask use .type(…).",
    "not_typable": "Use .fill(…): it puts in any text at once.",
    "not_checkable": "If it is a switch or a checkbox, use .tap() and check what changes on the screen.",
    "endless": "Look for an element instead: .scroll_to().",
}
STATES = {
    "enabled": "enabled",
    "disabled": "disabled",
    "valid": "without an error",
    "invalid": "marked as an error",
    "checked": "checked",
    "unchecked": "not checked",
}


class ScreenError(AssertionError):
    def __init__(
        self, element: "Element", answer: dict[str, Any], timeout: float, expected: str = ""
    ) -> None:
        self.code: str = answer["error"]
        screen = answer.get("screen") or []
        actual = answer.get("actual")
        advice = ADVICE.get(self.code)
        similar = [str(replace(element, name=name)) for name in answer.get("similar") or []]
        if self.code == "not_found":
            title = f"Not found in {timeout:g} s: {element}"
            similar += other_kinds(element, screen)
        elif self.code == "wrong_state":
            title = f"{element}: expected {expected}, got {STATES.get(actual) or quoted(actual)}. Waited {timeout:g} s."
        else:
            title = f"{PROBLEMS[self.code]}: {element}. Waited {timeout:g} s."
        lines = [title]
        if advice:
            lines += ["", f"Hint: {advice}"]
        if similar:
            lines += ["", "Did you mean:", *(f"  {code}" for code in similar)]
        lines += on_screen(screen)
        super().__init__("\n".join(lines))
        self.details = {
            "code": self.code,
            "title": title,
            "locator": str(element),
            "hint": advice,
            "did_you_mean": similar,
            "screen": screen,
        }


def other_kinds(element: "Element", screen: list[str]) -> list[str]:
    if element.name is None or element.parent or element.conditions or element.near:
        return []
    lines = [line.split(maxsplit=1) for line in screen]
    kinds = [
        kind
        for kind, rest in lines
        if rest == quoted(element.name) or rest.startswith(f"{quoted(element.name)} =")
    ]
    return [
        str(replace(element, role=kind))
        for kind in dict.fromkeys(kinds)
        if kind != element.role and kind in KINDS
    ]


class CheckError(AssertionError):
    def __init__(self, title: str, problem: str, screen: list[str]) -> None:
        super().__init__("\n".join([title, *(["", problem] if problem else []), *on_screen(screen)]))
        self.details = {"code": "check_failed", "title": title, "problem": problem or None, "screen": screen}


class Finder:
    core: Core
    timeout: float

    def button(
        self,
        name: str | None = None,
        *,
        exact: bool = True,
        near: "Element | None" = None,
    ) -> "Element":
        return self._find("button", name, exact, near)

    def field(
        self,
        name: str | None = None,
        *,
        exact: bool = True,
        near: "Element | None" = None,
    ) -> "Element":
        return self._find("field", name, exact, near)

    def text(
        self,
        name: str | None = None,
        *,
        exact: bool = True,
        near: "Element | None" = None,
    ) -> "Element":
        return self._find("text", name, exact, near)

    def icon(
        self,
        name: str | None = None,
        *,
        exact: bool = True,
        near: "Element | None" = None,
    ) -> "Element":
        return self._find("icon", name, exact, near)

    def test_id(
        self,
        name: str,
        *,
        exact: bool = True,
        near: "Element | None" = None,
    ) -> "Element":
        return self._find("test_id", name, exact, near)

    def switch(
        self,
        name: str | None = None,
        *,
        exact: bool = True,
        near: "Element | None" = None,
    ) -> "Element":
        return self._find("switch", name, exact, near)

    def checkbox(
        self,
        name: str | None = None,
        *,
        exact: bool = True,
        near: "Element | None" = None,
    ) -> "Element":
        return self._find("checkbox", name, exact, near)

    def item(
        self,
        name: str | None = None,
        *,
        exact: bool = True,
        near: "Element | None" = None,
    ) -> "Element":
        return self._find("item", name, exact, near)

    def sheet(
        self,
        name: str | None = None,
        *,
        exact: bool = True,
        near: "Element | None" = None,
    ) -> "Element":
        return self._find("sheet", name, exact, near)

    def should(self, check: Callable[[Self], bool], timeout: float | None = None) -> None:
        __tracebackhide__ = True
        timeout = self.timeout if timeout is None else timeout
        deadline = monotonic() + timeout
        while True:
            left = max(deadline - monotonic(), SHORTEST_LOOK)
            problem = ""
            try:
                result = check(replace(self, timeout=min(self.timeout, left)))
            except AssertionError as error:
                result, problem = False, str(error)
            if not isinstance(result, bool):
                raise TypeError(f"The check {check_name(check)} returned {result!r}. Return True or False")
            if result:
                return
            if monotonic() >= deadline:
                break
            sleep(BETWEEN_CHECKS)
        title = f"{self}: the check {check_name(check)} did not pass. Waited {timeout:g} s."
        screen = [] if problem else self.core.ask("snapshot").get("screen") or []
        raise CheckError(title, problem, screen)

    def _find(self, role: str, name: str | None, exact: bool, near: "Element | None") -> "Element":
        raise NotImplementedError


@dataclass(frozen=True)
class Element(Finder):
    core: Core
    role: str
    name: str | None = None
    exact: bool = True
    conditions: tuple["Element", ...] = ()
    parent: "Element | None" = None
    near: "Element | None" = None
    either: tuple["Element", ...] = ()
    index: int | None = None
    timeout: float = TIMEOUT

    def filter(self, *, has: "Element") -> "Element":
        if self.index is not None:
            raise ValueError("Call filter before first, last or nth")
        return replace(self, conditions=(*self.conditions, has))

    def or_(self, other: "Element") -> "Element":
        return Element(self.core, "either", either=(self, other), timeout=self.timeout)

    def nth(self, index: int) -> "Element":
        return replace(self, index=index)

    @property
    def first(self) -> "Element":
        return self.nth(0)

    @property
    def last(self) -> "Element":
        return self.nth(-1)

    def all(self) -> list["Element"]:
        return [self.nth(index) for index in range(self.count())]

    def tap(self, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self._run("tap", timeout)

    def double_tap(self, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self._run("tap", timeout, times=2)

    def long_press(self, seconds: float = 1.0, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self._run("tap", timeout, hold_ms=round(seconds * 1000))

    def fill(self, text: str, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self._run("fill", timeout, text=text)

    def clear(self, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self.fill("", timeout)

    def type(self, text: str, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self._run("type", timeout, text=text)

    def check(self, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self.set_checked(True, timeout)

    def uncheck(self, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self.set_checked(False, timeout)

    def set_checked(self, checked: bool, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        expected = STATES["checked" if checked else "unchecked"]
        self._run("set_checked", timeout, expected, checked=checked)

    def swipe(
        self,
        direction: Direction,
        distance: float = 0.6,
        seconds: float = 0.2,
        timeout: float | None = None,
    ) -> None:
        __tracebackhide__ = True
        self._run("swipe", timeout, direction=direction, distance=distance, duration_ms=round(seconds * 1000))

    def pinch(self, scale: float, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self._run("pinch", timeout, scale=scale, duration_ms=PINCH_MS)

    def scroll(self, direction: Direction, distance: float = 0.5, timeout: float | None = None) -> bool:
        __tracebackhide__ = True
        return self._run("scroll", timeout, direction=direction, distance=distance)["moved"]

    def scroll_to_end(self, direction: Direction = "down", timeout: float = SCROLL_TIMEOUT) -> None:
        __tracebackhide__ = True
        self._run("scroll_to_end", timeout, direction=direction)

    def scroll_to(self, direction: Direction = "down", timeout: float = SCROLL_TIMEOUT) -> None:
        __tracebackhide__ = True
        self._run("scroll_to", timeout, direction=direction)

    def screenshot(self, path: str | Path | None = None, timeout: float | None = None) -> bytes:
        __tracebackhide__ = True
        return saved(self._run("capture", timeout)["image"], path)

    def count(self) -> int:
        return len(self.core.run("find_all", target=self.target)["elements"])

    def is_visible(self) -> bool:
        return self.count() > 0

    def appears(self, timeout: float | None = None) -> bool:
        __tracebackhide__ = True
        return self._run("appears", timeout)["appeared"]

    def is_enabled(self, timeout: float | None = None) -> bool:
        __tracebackhide__ = True
        return self._element(timeout)["enabled"]

    def is_checked(self, timeout: float | None = None) -> bool:
        __tracebackhide__ = True
        element = self._element(timeout)
        if "checked" not in element:
            raise ScreenError(self, {"error": "not_checkable"}, self.timeout if timeout is None else timeout)
        return element["checked"]

    def inner_text(self, timeout: float | None = None) -> str:
        __tracebackhide__ = True
        return self._element(timeout)["text"]

    def all_bounding_boxes(self, timeout: float | None = None) -> list[tuple[int, int, int, int]]:
        __tracebackhide__ = True
        return [tuple(element["bounds"]) for element in self._run("read_all", timeout)["elements"]]

    def all_inner_texts(self, timeout: float | None = None) -> list[str]:
        __tracebackhide__ = True
        return [element["text"] for element in self._run("read_all", timeout)["elements"]]

    def input_value(self, timeout: float | None = None) -> str | None:
        __tracebackhide__ = True
        return self._element(timeout).get("value")

    def bounding_box(self, timeout: float | None = None) -> tuple[int, int, int, int]:
        __tracebackhide__ = True
        left, top, right, bottom = self._element(timeout)["bounds"]
        return left, top, right, bottom

    def should_be_visible(self, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self._check("visible", timeout)

    def should_be_hidden(self, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self._check("hidden", timeout)

    def should_be_enabled(self, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self._check("enabled", timeout, STATES["enabled"])

    def should_be_disabled(self, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self._check("disabled", timeout, STATES["disabled"])

    def should_be_invalid(self, invalid: bool = True, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        state = "invalid" if invalid else "valid"
        self._check(state, timeout, STATES[state])

    def should_be_checked(self, checked: bool = True, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        state = "checked" if checked else "unchecked"
        self._check(state, timeout, STATES[state])

    def should_have_text(self, text: str, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self._check("text", timeout, quoted(text), text=text)

    def should_contain_text(self, text: str, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self._check("contains_text", timeout, f"a text with {quoted(text)}", text=text)

    def should_have_value(self, value: str, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self._check("value", timeout, quoted(value), text=value)

    def should_have_count(self, count: int, timeout: float | None = None) -> None:
        __tracebackhide__ = True
        self._check("count", timeout, f"{quoted(str(count))} elements", count=count)

    @property
    def is_simple(self) -> bool:
        return self.name is not None and self == Element(
            self.core, self.role, self.name, timeout=self.timeout
        )

    @property
    def target(self) -> dict[str, Any]:
        target: dict[str, Any] = {"role": self.role}
        if self.name is not None:
            target["name"] = self.name
        if not self.exact:
            target["exact"] = False
        if self.conditions:
            target["has"] = [condition.target for condition in self.conditions]
        if self.parent:
            target["inside"] = self.parent.target
        if self.near:
            target["near"] = self.near.target
        if self.either:
            target["any"] = [element.target for element in self.either]
        if self.index is not None:
            target["index"] = self.index
        return target

    def __str__(self) -> str:
        return locator(self.target)

    def _find(self, role: str, name: str | None, exact: bool, near: "Element | None") -> "Element":
        return Element(self.core, role, name, exact, parent=self, near=near, timeout=self.timeout)

    def _element(self, timeout: float | None) -> dict[str, Any]:
        __tracebackhide__ = True
        return self._run("find", timeout)["element"]

    def _check(self, state: str, timeout: float | None, expected: str = "", **fields: Any) -> None:
        __tracebackhide__ = True
        self._run("check", timeout, expected, state=state, **fields)

    def _run(self, command: str, timeout: float | None, expected: str = "", **fields: Any) -> dict[str, Any]:
        __tracebackhide__ = True
        timeout = self.timeout if timeout is None else timeout
        answer = self.core.ask(command, target=self.target, timeout_ms=round(timeout * 1000), **fields)
        if answer["ok"]:
            return answer
        if answer["error"] in PROBLEMS or answer["error"] in ("not_found", "wrong_state"):
            raise ScreenError(self, answer, timeout, expected)
        raise RocketError(answer)


@dataclass(frozen=True)
class App(Finder):
    core: Core
    name: str = ""
    timeout: float = TIMEOUT

    def __str__(self) -> str:
        return "app"

    def open(self) -> None:
        self.core.run("open", app=self.name)

    def open_link(self, link: str) -> None:
        self.core.run("open_link", app=self.name, link=link)

    def close(self) -> None:
        self.core.run("stop", app=self.name)

    def clear_data(self) -> None:
        self.core.run("clear_data", app=self.name)

    def save_state(self, name: str) -> None:
        self.core.states.discard(name)
        self.core.run("save_state", app=self.name, name=state_name(name))
        self.core.states.add(name)
        self.open()

    def load_state(self, name: str) -> bool:
        if name not in self.core.states:
            return False
        answer = self.core.ask("load_state", app=self.name, name=state_name(name))
        if answer.get("error") == "no_state":
            return False
        if not answer["ok"]:
            raise RocketError(answer)
        return True

    def rotate(self, orientation: Orientation) -> None:
        self.core.run("rotate", orientation=orientation)

    def back(self) -> None:
        self.press("back")

    def press(self, key: Key) -> None:
        self.core.run("press", key=key)

    def hide_keyboard(self) -> None:
        self.core.run("hide_keyboard")

    def swipe(self, direction: Direction, distance: float = 0.6, seconds: float = 0.2) -> None:
        self.core.run("swipe", direction=direction, distance=distance, duration_ms=round(seconds * 1000))

    def pinch(self, scale: float) -> None:
        self.core.run("pinch", scale=scale, duration_ms=PINCH_MS)

    def scroll(self, direction: Direction, distance: float = 0.5) -> bool:
        timeout_ms = round(self.timeout * 1000)
        return self.core.run("scroll", direction=direction, distance=distance, timeout_ms=timeout_ms)["moved"]

    def scroll_to_end(self, direction: Direction = "down", timeout: float = SCROLL_TIMEOUT) -> None:
        self.core.run("scroll_to_end", direction=direction, timeout_ms=round(timeout * 1000))

    def wait_still(self, timeout: float | None = None) -> None:
        timeout = self.timeout if timeout is None else timeout
        self.core.run("wait_still", timeout_ms=round(timeout * 1000))

    def allow(self, permission: str) -> None:
        self._permission(permission, True)

    def deny(self, permission: str) -> None:
        self._permission(permission, False)

    def set_location(self, latitude: float, longitude: float) -> None:
        self.core.run("set_location", latitude=latitude, longitude=longitude)

    def add_photo(self, path: str | Path) -> None:
        self.core.run("add_photo", photo=str(Path(path).resolve()))

    def set_offline(self, offline: bool = True) -> None:
        self.core.run("set_offline", offline=offline)

    def set_theme(self, theme: Theme) -> None:
        self.core.run("set_theme", theme=theme)

    def set_language(self, language: str) -> None:
        self.core.run("set_language", app=self.name, language=language)

    def notifications(self) -> list[dict[str, str]]:
        return self.core.run("notifications", app=self.name)["notifications"]

    def should_have_notification(self, text: str, timeout: float | None = None) -> None:
        self._notification("check_notification", text, timeout)

    def open_notification(self, text: str, timeout: float | None = None) -> None:
        self._notification("open_notification", text, timeout)

    def start_video(self) -> None:
        self.core.run("start_video")

    def stop_video(self, path: str | Path) -> None:
        self.core.run("stop_video", video=str(Path(path).resolve()))

    def pause(self) -> None:
        pause(self)

    def current_app(self) -> str:
        return self.core.run("current_app")["app"]

    def get_clipboard(self) -> str:
        return self.core.run("get_clipboard")["clipboard"]

    def set_clipboard(self, text: str) -> None:
        self.core.run("set_clipboard", text=text)

    def logs(self, tag: str) -> list[str]:
        return self.core.run("logs", tag=tag)["logs"]

    def screen(self) -> str:
        return "\n".join(self.core.run("snapshot")["screen"])

    def screenshot(self, path: str | Path | None = None) -> bytes:
        return saved(self.core.run("capture")["image"], path)

    def _notification(self, command: str, text: str, timeout: float | None) -> None:
        timeout = self.timeout if timeout is None else timeout
        self.core.run(command, app=self.name, text=text, timeout_ms=round(timeout * 1000))

    def _permission(self, permission: str, allow: bool) -> None:
        full = permission if "." in permission else f"android.permission.{permission}"
        self.core.run("permission", app=self.name, permission=full, allow=allow)

    def _find(self, role: str, name: str | None, exact: bool, near: Element | None) -> Element:
        return Element(self.core, role, name, exact, near=near, timeout=self.timeout)


def check_name(check: Callable[..., object]) -> str:
    return getattr(check, "__name__", str(check))


def saved(image: str, path: str | Path | None) -> bytes:
    data = b64decode(image)
    if path:
        Path(path).write_bytes(data)
    return data


def state_name(name: str) -> str:
    return sha256(name.encode()).hexdigest()[:16]
