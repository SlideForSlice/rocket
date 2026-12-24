import pytest

from rocket import App, CheckError, Core, RocketError, ScreenError


@pytest.fixture
def app(core_log):
    core = Core()
    yield App(core)
    core.close()


def test_actions_become_one_command_each(app, core_log):
    app.field("Email").fill("anna@test.com")
    app.button("Log in").tap(timeout=0.3)
    app.text("Hello").should_be_visible()
    app.icon("Loading").should_be_hidden()
    app.test_id("cart").tap()
    commands = [{key: value for key, value in line.items() if key != "id"} for line in core_log()[1:]]
    assert commands == [
        {
            "command": "fill",
            "target": {"role": "field", "name": "Email"},
            "timeout_ms": 5000,
            "text": "anna@test.com",
        },
        {"command": "tap", "target": {"role": "button", "name": "Log in"}, "timeout_ms": 300},
        {
            "command": "check",
            "target": {"role": "text", "name": "Hello"},
            "timeout_ms": 5000,
            "state": "visible",
        },
        {
            "command": "check",
            "target": {"role": "icon", "name": "Loading"},
            "timeout_ms": 5000,
            "state": "hidden",
        },
        {"command": "tap", "target": {"role": "test_id", "name": "cart"}, "timeout_ms": 5000},
    ]


def test_missing_element_shows_the_screen_and_a_ready_locator(app):
    with pytest.raises(ScreenError) as error:
        app.button("No").tap()
    assert error.value.code == "not_found"
    assert str(error.value) == (
        'Not found in 5 s: app.button("No")\n\n'
        'Did you mean:\n  app.button("No, thanks")\n\n'
        'On the screen now:\n  button "No, thanks"'
    )


def test_other_screen_problems_name_the_locator(app):
    with pytest.raises(
        ScreenError, match=r'Several elements match: app\.text\("Two"\)\. Waited 1\.5 s\.\n\nHint: Pick one'
    ):
        app.text("Two").should_be_visible(timeout=1.5)


def test_lost_connection_is_not_a_failed_check(app):
    app.core.connected = True
    with pytest.raises(RocketError, match="may have worked or not") as error:
        app.button("Cut off").tap()
    assert error.value.code == "connection_lost"
    assert not app.core.connected


def test_dead_core_is_reported_and_does_not_hang(app):
    for _ in range(2):
        with pytest.raises(RocketError, match="core_closed"):
            app.button("Death").tap()


def test_answer_to_an_interrupted_command_is_skipped(app):
    app.core.process.stdin.write('{"id": 0, "command": "tap", "target": {"name": "Log in"}}\n')
    app.core.process.stdin.flush()
    with pytest.raises(ScreenError):
        app.text("No").should_be_visible()
    app.text("Hello").should_be_visible()


def test_screen_is_plain_text(app):
    assert app.screen() == 'text   "Cart"\nbutton "Remove"'


def sent(core_log):
    return [{key: value for key, value in line.items() if key != "id"} for line in core_log()[1:]]


def test_locators_are_built_step_by_step(app):
    card = app.item().filter(has=app.text("100")).filter(has=app.text("kia", exact=False))
    heart = card.last.button("Heart").nth(2)
    assert heart.target == {
        "role": "button",
        "name": "Heart",
        "index": 2,
        "inside": {
            "role": "item",
            "has": [{"role": "text", "name": "100"}, {"role": "text", "name": "kia", "exact": False}],
            "index": -1,
        },
    }
    assert str(heart) == (
        'app.item().filter(has=app.text("100")).filter(has=app.text("kia", exact=False))'
        '.last.button("Heart").nth(2)'
    )
    assert "index" not in card.target
    with pytest.raises(ValueError, match="Call filter before"):
        card.first.filter(has=app.text("x"))


def test_every_role_can_be_found(app):
    elements = [
        app.button(),
        app.field(),
        app.text(),
        app.icon(),
        app.switch(),
        app.checkbox(),
        app.item(),
        app.sheet(),
    ]
    roles = ["button", "field", "text", "icon", "switch", "checkbox", "item", "sheet"]
    assert [element.target for element in elements] == [{"role": role} for role in roles]


def test_actions_send_their_settings(app, core_log):
    button = app.button("Yes")
    target = {"role": "button", "name": "Yes"}
    button.double_tap()
    button.long_press(0.7)
    button.type("12")
    button.clear()
    button.check()
    button.uncheck()
    button.swipe("left", 0.4, 0.1)
    assert (button.scroll("down"), button.scroll("up")) == (True, False)
    button.scroll_to()
    button.scroll_to_end("up")
    common = {"target": target, "timeout_ms": 5000}
    assert sent(core_log) == [
        {"command": "tap", "times": 2, **common},
        {"command": "tap", "hold_ms": 700, **common},
        {"command": "type", "text": "12", **common},
        {"command": "fill", "text": "", **common},
        {"command": "set_checked", "checked": True, **common},
        {"command": "set_checked", "checked": False, **common},
        {"command": "swipe", "direction": "left", "distance": 0.4, "duration_ms": 100, **common},
        {"command": "scroll", "direction": "down", "distance": 0.5, **common},
        {"command": "scroll", "direction": "up", "distance": 0.5, **common},
        {"command": "scroll_to", "direction": "down", "target": target, "timeout_ms": 30000},
        {"command": "scroll_to_end", "direction": "up", "target": target, "timeout_ms": 30000},
    ]


def test_reading_gives_plain_values(app, tmp_path):
    car = app.item("Kia")
    assert (car.inner_text(), car.input_value(), car.is_enabled(), car.is_checked()) == (
        "Kia 5",
        "5",
        True,
        False,
    )
    assert car.bounding_box() == (1, 2, 3, 4)
    assert (car.count(), car.is_visible(), car.all_inner_texts()) == (2, True, ["Kia 5", "Kia 5"])
    assert car.all_bounding_boxes() == [(1, 2, 3, 4), (1, 2, 3, 4)]
    assert car.all() == [car.nth(0), car.nth(1)]
    assert car.screenshot(tmp_path / "car.png") == b"PNG" == (tmp_path / "car.png").read_bytes()


def test_a_missing_element_is_an_answer_for_appears(app, core_log):
    assert app.text("Done").appears() is True
    assert app.text("Nothing").appears(timeout=0.5) is False
    assert [line["timeout_ms"] for line in core_log()[1:]] == [5000, 500]


def test_a_list_is_read_with_its_own_time(app, core_log):
    app.item().all_inner_texts(timeout=20)
    app.item().all_bounding_boxes()
    assert [(line["command"], line["timeout_ms"]) for line in core_log()[1:]] == [
        ("read_all", 20000),
        ("read_all", 5000),
    ]


def test_checks_send_the_state_and_what_is_expected(app, core_log):
    price = app.text("Price")
    price.should_be_enabled()
    price.should_be_disabled()
    price.should_be_invalid()
    price.should_be_invalid(False)
    price.should_be_checked()
    price.should_be_checked(False)
    price.should_have_text("5")
    price.should_contain_text("5")
    price.should_have_value("5")
    price.should_have_count(0, timeout=1)
    checks = [(line["state"], line.get("text"), line.get("count")) for line in sent(core_log)]
    assert checks == [
        ("enabled", None, None),
        ("disabled", None, None),
        ("invalid", None, None),
        ("valid", None, None),
        ("checked", None, None),
        ("unchecked", None, None),
        ("text", "5", None),
        ("contains_text", "5", None),
        ("value", "5", None),
        ("count", None, 0),
    ]


def test_wrong_state_names_what_was_expected_and_what_is_there(app):
    with pytest.raises(ScreenError) as error:
        app.text("Other").should_have_text("6")
    assert str(error.value) == 'app.text("Other"): expected "6", got "5". Waited 5 s.'
    with pytest.raises(ScreenError, match="expected enabled, got disabled"):
        app.button("Off").should_be_enabled()


def test_a_complex_locator_is_shown_whole_when_nothing_is_found(app):
    with pytest.raises(ScreenError) as error:
        app.item().first.button("No").tap(timeout=1)
    text = str(error.value)
    assert text.startswith('Not found in 1 s: app.item().first.button("No")')
    assert 'Did you mean:\n  app.item().first.button("No, thanks")\n' in text


def test_the_app_and_the_phone_are_driven_by_name(app, core_log, tmp_path):
    shop = App(app.core, "com.shop", timeout=9)
    shop.open()
    shop.close()
    shop.back()
    shop.hide_keyboard()
    shop.swipe("up")
    assert (shop.scroll("down"), shop.scroll("up")) == (True, False)
    shop.scroll_to_end()
    shop.wait_still()
    shop.allow("CAMERA")
    shop.deny("com.shop.permission.X")
    shop.set_location(55.7558, 37.6173)
    shop.add_photo(tmp_path / "car.jpg")
    shop.set_clipboard("a")
    shop.button("Yes").tap()
    assert (shop.current_app(), shop.get_clipboard(), shop.screenshot()) == ("com.phone", "link", b"PNG")
    assert shop.logs("Shop") == ["Shop", "second"]
    assert sent(core_log)[:15] == [
        {"command": "open", "app": "com.shop"},
        {"command": "stop", "app": "com.shop"},
        {"command": "press", "key": "back"},
        {"command": "hide_keyboard"},
        {"command": "swipe", "direction": "up", "distance": 0.6, "duration_ms": 200},
        {"command": "scroll", "direction": "down", "distance": 0.5, "timeout_ms": 9000},
        {"command": "scroll", "direction": "up", "distance": 0.5, "timeout_ms": 9000},
        {"command": "scroll_to_end", "direction": "down", "timeout_ms": 30000},
        {"command": "wait_still", "timeout_ms": 9000},
        {
            "command": "permission",
            "app": "com.shop",
            "permission": "android.permission.CAMERA",
            "allow": True,
        },
        {"command": "permission", "app": "com.shop", "permission": "com.shop.permission.X", "allow": False},
        {"command": "set_location", "latitude": 55.7558, "longitude": 37.6173},
        {"command": "add_photo", "photo": str((tmp_path / "car.jpg").resolve())},
        {"command": "set_clipboard", "text": "a"},
        {"command": "tap", "target": {"role": "button", "name": "Yes"}, "timeout_ms": 9000},
    ]


def test_a_number_that_json_does_not_know_is_refused_at_once(app):
    with pytest.raises(ValueError):
        app.set_location(float("nan"), 0)


def test_a_check_is_repeated_until_it_passes(app):
    answers = iter([False, False, True])
    app.button("Yes").should(lambda button: next(answers))
    assert next(answers, "ran out") == "ran out"


def test_an_error_inside_a_check_means_not_yet(app):
    texts = iter(["No", "Yes"])

    def is_there(finder):
        finder.button(next(texts)).tap()
        return True

    app.should(is_there)


def test_a_failed_check_names_itself_and_the_screen(app):
    def be_red(button):
        return False

    with pytest.raises(CheckError) as error:
        app.button("Yes").should(be_red, timeout=0.2)
    assert str(error.value).startswith('app.button("Yes"): the check be_red did not pass. Waited 0.2 s.')
    assert 'button "Remove"' in str(error.value)


def test_a_failed_check_shows_its_own_last_error(app):
    def fail(button):
        raise AssertionError("the color is blue")

    with pytest.raises(CheckError, match="the color is blue"):
        app.button("Yes").should(fail, timeout=0)


@pytest.mark.parametrize("answer", [None, (False, "blue"), 0, test_a_check_is_repeated_until_it_passes])
def test_only_true_or_false_is_an_answer(app, answer):
    with pytest.raises(TypeError, match="Return True or False"):
        app.should(lambda app: answer)


def test_a_check_looks_no_longer_than_the_time_left(app, core_log):
    def look(button):
        button.tap()
        return False

    with pytest.raises(CheckError):
        app.button("Yes").should(look, timeout=1.5)
    waits = [line["timeout_ms"] for line in core_log() if "timeout_ms" in line]
    assert max(waits) <= 1500
    assert waits[-1] == 1000


def test_an_engine_error_shows_the_screen():
    error = RocketError(
        {"error": "not_scrollable", "message": "There is nothing to scroll", "screen": ['button "Log in"']}
    )
    assert str(error) == (
        'not_scrollable: There is nothing to scroll\n\nOn the screen now:\n  button "Log in"'
    )


def test_an_element_of_another_kind_with_this_name_is_suggested(app):
    answer = {"error": "not_found", "screen": ['text   "Log in"', 'text   "Log in"', 'button "Exit"']}
    assert ScreenError(app.button("Log in"), answer, 5).details["did_you_mean"] == ['app.text("Log in")']
    for element in (
        app.button(),
        app.sheet().button("Log in"),
        app.button("Log in").filter(has=app.text("a")),
    ):
        assert ScreenError(element, answer, 5).details["did_you_mean"] == []


def test_a_checkbox_is_suggested_instead_of_a_switch(app):
    answer = {"error": "not_found", "screen": ['checkbox "I agree"']}
    assert ScreenError(app.switch("I agree"), answer, 5).details["did_you_mean"] == [
        'app.checkbox("I agree")'
    ]


def test_a_field_is_suggested_by_its_name_and_not_by_its_value(app):
    answer = {"error": "not_found", "screen": ['field  "City" = "Zürich"']}
    assert ScreenError(app.text("City"), answer, 5).details["did_you_mean"] == ['app.field("City")']
    assert ScreenError(app.text("Zürich"), answer, 5).details["did_you_mean"] == []


def test_a_missing_notification_shows_the_ones_that_came(core_log):
    core = Core()
    with pytest.raises(RocketError) as caught:
        App(core, "com.shop").should_have_notification("No")
    core.close()
    text = str(caught.value)
    assert "POST_NOTIFICATIONS" in text
    assert "Notifications of the app now:\n  Order: Ready" in text
    assert "On the screen" not in text


def test_a_state_that_cannot_be_put_back_is_an_error(monkeypatch, core_log):
    monkeypatch.setenv("FAKE_BROKEN_STATE", "1")
    app = App(Core(), "com.shop")
    app.save_state("signed in")
    with pytest.raises(RocketError, match="no space left"):
        app.load_state("signed in")
    app.core.close()


def test_a_state_that_was_not_saved_again_is_not_loaded(monkeypatch, core_log):
    monkeypatch.setenv("FAKE_BROKEN_STATE", "1")
    app = App(Core(), "com.shop")
    app.save_state("signed in")
    with pytest.raises(RocketError, match="no space left"):
        app.save_state("signed in")
    assert app.load_state("signed in") is False
    app.core.close()


def test_an_unknown_state_of_a_checkbox_is_an_error(app):
    with pytest.raises(ScreenError, match="does not know whether this is on or off"):
        app.checkbox("Express").is_checked()


def test_a_state_saved_again_replaces_the_first_one(app, core_log):
    app.save_state("connecté")
    app.save_state("connecté")
    app.save_state("empty cart")
    names = [line["name"] for line in core_log()[1:] if line["command"] == "save_state"]
    assert names[0] == names[1] != names[2]
    assert all(name.isalnum() and name.isascii() for name in names)
