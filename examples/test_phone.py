import pytest


@pytest.fixture
def app(app):
    app.clear_data()
    return app


@pytest.fixture
def web(app):
    app.open_link("rocket-demo://web")
    app.text("Delivery").should_be_visible(timeout=15)
    return app


def test_a_link_opens_its_screen(app):
    app.open_link("rocket-demo://map?from=mail&name='a b'".replace(" ", "%20"))
    app.text("Link: rocket-demo://map?from=mail&name='a%20b'").should_be_visible()
    app.open_link("rocket-demo://map/2")
    app.text("Link: rocket-demo://map/2").should_be_visible()


def test_the_screen_turns_and_comes_back(app):
    app.open_link("rocket-demo://map")
    app.rotate("landscape")
    app.text("Screen wide").should_be_visible()
    app.rotate("portrait")
    app.text("Screen tall").should_be_visible()


def test_two_fingers_zoom(app):
    app.open_link("rocket-demo://map")
    app.icon("Map").pinch(2)
    app.text("Closer").should_be_visible()
    app.open_link("rocket-demo://map/2")
    app.icon("Map").pinch(0.5)
    app.text("Farther").should_be_visible()


def test_a_web_page_is_filled_like_a_screen(web):
    web.field("City").fill("Zürich")
    web.field("City").should_have_value("Zürich")
    web.field("Street").fill("Main Road")
    web.field("House").fill("7")
    web.field("Code").fill("1234")
    web.checkbox("Express").tap()
    web.button("Cancel").should_be_disabled()
    web.button("Place order").tap()
    web.test_id("answer").should_have_text("Going to Zürich express")
    web.button("Rules").tap()
    web.text("Rules opened").should_be_visible()


def test_a_web_page_scrolls(web):
    web.text("Address 60").should_be_hidden()
    web.text("Address 60").scroll_to()
    web.text("Address 60").should_be_visible()
    web.scroll_to_end("down")
    web.button("To the top").tap()
    web.text("End of the page").should_be_visible()


def test_a_web_page_is_never_seen_empty(web):
    for page in range(5):
        web.open_link(f"rocket-demo://web/{page}")
        web.text(f"Link: rocket-demo://web/{page}").should_be_visible()
        assert web.button("Place order").count() == 1


def test_the_app_works_without_a_network(app):
    app.open_link("rocket-demo://settings")
    app.set_offline()
    app.button("Is there a network?").tap()
    app.button("Offline").should_be_visible()
    app.set_offline(False)
    app.button("Offline").tap()
    app.button("Online").should_be_visible()


def test_the_theme_and_the_language_change(app):
    app.open_link("rocket-demo://settings")
    app.set_theme("dark")
    app.text("Theme dark").should_be_visible()
    app.set_theme("light")
    app.text("Theme light").should_be_visible()
    app.set_language("pt-BR")
    app.text("Language pt-BR").should_be_visible()
    app.set_language("ru")
    app.text("Language ru").should_be_visible()


def test_a_notification_opens_its_screen(app):
    app.allow("POST_NOTIFICATIONS")
    app.open_link("rocket-demo://notify/5")
    app.should_have_notification("Order 5")
    assert app.notifications() == [{"title": "Order 5", "text": "Ready for pickup"}]
    app.press("home")
    app.open_notification("ready for pickup")
    app.text("Link: rocket-demo://order/5").should_be_visible()
    assert app.notifications() == []


def test_a_video_is_a_file(app, tmp_path):
    app.start_video()
    app.open_link("rocket-demo://map")
    app.icon("Map").pinch(2)
    app.stop_video(tmp_path / "map.mp4")
    assert b"moov" in (tmp_path / "map.mp4").read_bytes()
