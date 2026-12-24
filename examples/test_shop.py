import pytest


@pytest.fixture
def app(app):
    app.clear_data()
    return app


@pytest.fixture
def shop(app):
    app.field("Email").fill("anna@test.com")
    app.field("Password").fill("secret")
    app.button("Log in").tap()
    app.text("Hello, Anna").should_be_visible()
    return app


def test_wrong_password(app):
    app.field("Email").fill("anna@test.com")
    app.field("Password").fill("wrong")
    app.button("Log in").tap()
    app.text("Wrong email or password").should_be_visible()


def test_add_to_cart(shop):
    shop.button("Add pet food").tap()
    shop.text("In the cart: 1").should_be_visible()


def test_tap_right_after_a_screen_closes(shop):
    shop.button("About the shop").tap()
    shop.button("Close").tap()
    shop.button("Add pet food").tap()
    shop.text("In the cart: 1").should_be_visible()


def test_tap_right_after_a_dialog_closes(shop):
    shop.button("Terms").tap()
    shop.button("Got it").tap()
    shop.button("Add pet food").tap()
    shop.text("In the cart: 1").should_be_visible()


def test_a_switch_is_found_by_the_text_next_to_it(shop):
    sound = shop.switch(near=shop.text("Sound"))
    sound.check()
    sound.should_be_checked()
    shop.switch("Newsletter").should_be_checked(False)


def test_one_of_two_screens(app):
    result = app.text("Hello, Anna").or_(app.text("Wrong email or password"))
    assert not result.appears(timeout=0.5)
    app.button("Log in").tap()
    result.should_have_text("Wrong email or password")
    assert not app.text("Hello, Anna").appears(timeout=0.5)


def test_a_list_is_read_when_it_stops(shop):
    shop.swipe("up", distance=0.2, seconds=0.05)
    goods = shop.text("Item", exact=False)
    assert goods.all_inner_texts() == goods.all_inner_texts()
    assert goods.all_bounding_boxes() == goods.all_bounding_boxes()
