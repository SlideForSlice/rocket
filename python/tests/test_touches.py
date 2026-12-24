import pytest

from rocket.touches import add_act

LOGIN = {"role": "button", "name": "Log in"}
EMAIL = {"role": "field", "name": "Email"}


def act(do, target=None, app="com.shop", **fields):
    names = [target] if target else []
    known = {"do": do, "app": app, "locators": names, "point": [10, 20], "again": False, "in_list": False}
    return {**known, **fields}


def recorded(*acts):
    lines = []
    for item in acts:
        add_act(lines, item, "com.shop")
    return lines


@pytest.mark.parametrize(
    ("item", "line"),
    [
        (act("tap", LOGIN), 'app.button("Log in").tap()'),
        (act("long_press", LOGIN), 'app.button("Log in").long_press()'),
        (act("tap"), "# tap at 10, 20: nothing with a name here"),
        (act("swipe", LOGIN, direction="left"), 'app.button("Log in").swipe("left")'),
        (act("swipe", direction="down"), 'app.swipe("down")'),
        (act("scroll", direction="up"), 'app.scroll("up")'),
        (act("pinch", LOGIN, scale=2.0), 'app.button("Log in").pinch(2)'),
        (act("pinch", scale=0.5), "app.pinch(0.5)"),
        (act("press", key="back"), 'app.press("back")'),
        (act("press", key="hide_keyboard"), "app.hide_keyboard()"),
        (act("fill", EMAIL, text='a"b'), 'app.field("Email").fill("a\\"b")'),
        (act("fill", EMAIL, text=""), 'app.field("Email").fill("")'),
        (act("fill", EMAIL), 'app.field("Email").fill(os.environ["ROCKET_PASSWORD"])'),
        (act("fill"), "# fill at 10, 20: nothing with a name here"),
    ],
)
def test_an_action_is_one_line(item, line):
    assert recorded(item) == [line]


def test_typing_replaces_the_tap_on_the_same_field():
    typing = act("fill", EMAIL, text="anna")
    assert recorded(act("tap", EMAIL), typing) == ['app.field("Email").fill("anna")']
    assert len(recorded(act("tap", LOGIN), typing)) == 2


def test_the_second_quick_tap_makes_a_double_tap():
    again = act("tap", LOGIN, again=True)
    assert recorded(act("tap", LOGIN), again) == ['app.button("Log in").double_tap()']
    assert recorded(act("tap", EMAIL), again)[-1] == 'app.button("Log in").tap()'


def test_scrolling_to_an_element_becomes_scroll_to():
    down, up, right = (act("scroll", direction=way) for way in ("down", "up", "right"))
    row = act("tap", LOGIN, in_list=True)
    tap = 'app.button("Log in").tap()'
    assert recorded(down, down, row) == ['app.button("Log in").scroll_to()', tap]
    assert recorded(down, up, row) == ['app.button("Log in").scroll_to("up")', tap]
    assert recorded(down, right, row) == [
        'app.scroll("down")',
        'app.button("Log in").scroll_to("right")',
        tap,
    ]
    assert recorded(down, act("tap", LOGIN)) == ['app.scroll("down")', tap]
    assert recorded(row) == [tap]


def test_other_apps_are_not_recorded_after_home():
    home, other = act("press", key="home"), act("tap", LOGIN, app="com.chat")
    assert recorded(home, other, act("tap", app="com.chat")) == ['app.press("home")']
    assert recorded(home, other, act("tap", LOGIN))[1:] == ["app.open()", 'app.button("Log in").tap()']
    assert recorded(other) == ['app.button("Log in").tap()']
