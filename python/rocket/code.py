import ast
import json
from pathlib import Path
from typing import Any

CHECKS = {
    "visible": "should_be_visible()",
    "hidden": "should_be_hidden()",
    "enabled": "should_be_enabled()",
    "disabled": "should_be_disabled()",
    "valid": "should_be_invalid(False)",
    "invalid": "should_be_invalid()",
    "checked": "should_be_checked()",
    "unchecked": "should_be_checked(False)",
    "text": "should_have_text(…)",
    "contains_text": "should_contain_text(…)",
    "value": "should_have_value(…)",
}
COMMANDS = {
    "prepare": "connect to the phone",
    "install": "install the app",
    "start": "start the app",
    "clear_data": "app.clear_data()",
    "open": "app.open()",
    "open_link": "app.open_link(…)",
    "stop": "app.close()",
    "rotate": "app.rotate({orientation})",
    "save_state": "app.save_state(…)",
    "load_state": "app.load_state(…)",
    "logs": "app.logs({tag})",
    "current_app": "app.current_app()",
    "get_clipboard": "app.get_clipboard()",
    "set_clipboard": "app.set_clipboard(…)",
    "snapshot": "app.screen()",
    "hide_keyboard": "app.hide_keyboard()",
    "wait_still": "app.wait_still()",
    "press": "app.press({key})",
    "inspect": "look at the elements in a point",
    "set_theme": "app.set_theme({theme})",
    "set_language": "app.set_language({language})",
    "screenshot": "look at the screen",
    "start_video": "app.start_video()",
    "stop_video": "app.stop_video(…)",
    "notifications": "app.notifications()",
    "check_notification": "app.should_have_notification(…)",
    "open_notification": "app.open_notification(…)",
    "touches": "record the touches on the phone",
    "find": "{element} (read)",
    "find_all": "{element} (find all)",
    "read_all": "{element} (read all)",
    "appears": "{element}.appears()",
    "fill": "{element}.fill(…)",
    "type": "{element}.type(…)",
    "capture": "{element}.screenshot()",
    "swipe": "{element}.swipe({direction})",
    "scroll": "{element}.scroll({direction})",
    "scroll_to": "{element}.scroll_to({direction})",
    "scroll_to_end": "{element}.scroll_to_end({direction})",
}


def quoted(text: str | None) -> str:
    return json.dumps(text, ensure_ascii=False)


def locator(target: dict[str, Any] | None) -> str:
    if target is None:
        return "app"
    arguments = [quoted(target["name"])] if "name" in target else []
    if target.get("exact") is False:
        arguments.append("exact=False")
    if "near" in target:
        arguments.append(f"near={locator(target['near'])}")
    if target["role"] == "either":
        first, second = map(locator, target["any"])
        code = f"{first}.or_({second})"
    else:
        code = f"{locator(target.get('inside'))}.{target['role']}({', '.join(arguments)})"
    code += "".join(f".filter(has={locator(condition)})" for condition in target.get("has", []))
    if (index := target.get("index")) is None:
        return code
    return code + {0: ".first", -1: ".last"}.get(index, f".nth({index})")


def action(step: dict[str, Any]) -> str:
    element = locator(step.get("target"))
    match step["command"]:
        case "tap" if step.get("hold_ms"):
            return f"{element}.long_press({step['hold_ms'] / 1000:g})"
        case "tap":
            return f"{element}.double_tap()" if step.get("times") == 2 else f"{element}.tap()"
        case "check" if step["state"] == "count":
            return f"{element}.should_have_count({step['count']})"
        case "check":
            return f"{element}.{CHECKS[step['state']]}"
        case "set_checked":
            return f"{element}.{'check' if step['checked'] else 'uncheck'}()"
        case "pinch":
            return f"{element}.pinch({step['scale']:g})"
        case "set_location":
            return f"app.set_location({step['latitude']}, {step['longitude']})"
        case "set_offline":
            return f"app.set_offline({step['offline']})"
        case "add_photo":
            return f"app.add_photo({quoted(Path(step['photo']).name)})"
        case "permission":
            return f"app.{'allow' if step['allow'] else 'deny'}({quoted(step['permission'])})"
        case command:
            words = {name: quoted(value) for name, value in step.items() if isinstance(value, str)}
            return COMMANDS.get(command, command).format_map({**words, "element": element})


FINDERS = ("button", "field", "text", "icon", "test_id", "switch", "checkbox", "item", "sheet")


def parse(code: str, app: Any) -> Any:
    try:
        tree = ast.parse(code.strip(), mode="eval").body
    except SyntaxError as error:
        raise ValueError(f"This is not a locator: {error.msg}") from None
    element = built(tree, app)
    if element is app or not is_element(element):
        raise ValueError('Name an element, for example app.button("Log in")')
    return element


def is_element(value: Any) -> bool:
    return hasattr(value, "target")


def built(tree: ast.expr, app: Any) -> Any:
    match tree:
        case ast.Name("app"):
            return app
        case ast.Constant(str() | int() | None as value):
            return value
        case ast.UnaryOp(ast.USub(), ast.Constant(int() as value)):
            return -value
        case ast.Attribute(owner, "first" | "last" as name) if is_element(element := built(owner, app)):
            return getattr(element, name)
        case ast.Call(ast.Attribute(owner, name), arguments, options):
            element = built(owner, app)
            if name in FINDERS or (name in ("filter", "nth", "or_") and is_element(element)):
                values = [built(argument, app) for argument in arguments]
                named = {option.arg: built(option.value, app) for option in options if option.arg}
                try:
                    return getattr(element, name)(*values, **named)
                except (TypeError, AttributeError):
                    pass
    raise ValueError(f"Cannot read: {ast.unparse(tree)}")
