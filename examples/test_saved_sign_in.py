import pytest


@pytest.fixture
def signed_in(app):
    if not app.load_state("signed in"):
        app.clear_data()
        app.field("Email").fill("anna@test.com")
        app.field("Password").fill("secret")
        app.button("Log in").tap()
        app.text("Hello, Anna").should_be_visible()
        app.save_state("signed in")
    return app


def test_the_cart_counts(signed_in):
    signed_in.button("Add pet food").tap()
    signed_in.text("In the cart: 1").should_be_visible()


def test_the_cart_starts_empty(signed_in):
    signed_in.text("In the cart: 0").should_be_visible()
