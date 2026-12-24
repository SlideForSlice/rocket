import json

import pytest

from rocket.code import action, locator
from rocket.report import file_name, jpeg_size, read_steps, render

JPEG = b"\xff\xd8\xff\xe0\x00\x04ab\xff\xc0\x00\x11\x08\x00\x64\x00\x32\x03"
BUTTON = {"role": "button", "name": "Log in"}


def step(number, command="find_all", **fields):
    return {
        "id": number,
        "command": command,
        "target": BUTTON,
        "ok": True,
        "source": "test_shop.py:3  tap()",
        "started_at_ms": 1000 * number,
        "duration_ms": 5.0,
        **fields,
    }


@pytest.mark.parametrize(
    ("fields", "code"),
    [
        ({"command": "tap"}, 'app.button("Log in").tap()'),
        ({"command": "tap", "times": 2}, 'app.button("Log in").double_tap()'),
        ({"command": "tap", "hold_ms": 1500}, 'app.button("Log in").long_press(1.5)'),
        ({"command": "fill"}, 'app.button("Log in").fill(…)'),
        ({"command": "check", "state": "valid"}, 'app.button("Log in").should_be_invalid(False)'),
        ({"command": "check", "state": "unchecked"}, 'app.button("Log in").should_be_checked(False)'),
        ({"command": "check", "state": "count", "count": 2}, 'app.button("Log in").should_have_count(2)'),
        ({"command": "set_checked", "checked": True}, 'app.button("Log in").check()'),
        ({"command": "set_checked", "checked": False}, 'app.button("Log in").uncheck()'),
        ({"command": "scroll", "direction": "up"}, 'app.button("Log in").scroll("up")'),
        ({"command": "swipe", "direction": "up", "target": None}, 'app.swipe("up")'),
        ({"command": "press", "key": "back"}, 'app.press("back")'),
        ({"command": "permission", "permission": "x.CAMERA", "allow": False}, 'app.deny("x.CAMERA")'),
        ({"command": "add_photo", "photo": "/home/a/car.jpg"}, 'app.add_photo("car.jpg")'),
        ({"command": "set_location", "latitude": 1.5, "longitude": -2.0}, "app.set_location(1.5, -2.0)"),
        ({"command": "new_command"}, "new_command"),
    ],
)
def test_a_step_reads_like_the_code(fields, code):
    assert action({"target": BUTTON, **fields}) == code


def test_a_locator_keeps_every_detail():
    row = {"role": "item", "has": [{"role": "text", "name": 'Kia "5"', "exact": False}], "index": -1}
    assert (
        locator({"role": "button", "inside": row, "index": 2})
        == 'app.item().filter(has=app.text("Kia \\"5\\"", exact=False)).last.button().nth(2)'
    )


def test_the_tap_is_marked_on_the_picture_before_it(tmp_path):
    (tmp_path / "1-before.jpg").write_bytes(JPEG)
    assert jpeg_size(JPEG) == (50, 100)
    page = render(tmp_path, "t", [step(1, "tap", before="1-before.jpg", point=[50, 50])], "passed", "")
    assert '<i style="left:50.00%;top:25.00%"></i>' in page
    assert page.count("<img") == 1


def test_a_broken_picture_does_not_break_the_page(tmp_path):
    (tmp_path / "1-before.jpg").write_bytes(b"\xff\xd8\xff")
    assert "<i " not in render(
        tmp_path, "t", [step(1, "tap", before="1-before.jpg", point=[5, 5])], "passed", ""
    )


def test_repeated_reads_take_one_line_and_the_failed_step_is_open(tmp_path):
    steps = [step(1), step(2), step(3, "tap", ok=False, error="not_found", message="<b>"), step(4)]
    page = render(tmp_path, "t", steps, "failed", "def test():\nE   No <button>\nE   On the screen")
    assert page.count("<label") == 3
    assert " ×2</code>" in page
    assert 'id="s1" checked' in page
    assert page.count(" checked>") == 1
    assert "<summary>No &lt;button&gt;</summary>" in page
    assert "not_found: &lt;b&gt;" in page
    assert "<b>" not in page


def test_a_test_without_steps_still_has_a_page(tmp_path):
    assert "0 steps" in render(tmp_path, "t", [], "passed", "")


def test_only_steps_of_this_test_are_taken(tmp_path):
    lines = [json.dumps({"id": number}) for number in (1, 2, 3, 4)]
    (tmp_path / "steps.jsonl").write_text("\n".join(lines))
    assert [step["id"] for step in read_steps(tmp_path, 1, {1: "a", 2: "b", 4: "c"})] == [2, 4]


def test_a_file_name_is_safe_and_unique():
    assert file_name(7, "tests/test_a.py::test_x[1/../2]") == "007-tests-test_a-py-test_x-1-2"
    assert len(file_name(1, "a" * 500)) < 130


def test_a_passed_check_shows_the_next_picture(tmp_path):
    lines = [
        {"id": 1, "command": "tap", "before": "1-before.jpg", "after": "1-after.jpg"},
        {"id": 2, "command": "check"},
        {"id": 3, "command": "find_all"},
        {"id": 4, "command": "check", "after": "4-after.jpg"},
        {"id": 5, "command": "find"},
        {"id": 6, "command": "tap", "before": "6-before.jpg", "after": "6-after.jpg"},
        {"id": 7, "command": "check"},
        {"id": 8, "command": "screenshot", "after": "8-after.jpg"},
        {"id": 9, "command": "check"},
    ]
    (tmp_path / "steps.jsonl").write_text("\n".join(json.dumps(line) for line in lines))
    steps = read_steps(tmp_path, 0, {number: "" for number in (1, 2, 3, 4, 5, 6, 7, 9)})
    assert [step["id"] for step in steps] == [1, 2, 3, 4, 5, 6, 7, 9]
    assert {step["id"]: step["later"] for step in steps if "later" in step} == {
        2: "4-after.jpg",
        5: "6-before.jpg",
        7: "8-after.jpg",
    }
