# Rocket for Python

- [How a test is written](#how-a-test-is-written)
- [Find an element](#find-an-element)
- [Act](#act)
- [Check](#check)
- [Get values from the screen](#get-values-from-the-screen)
- [The app and the phone](#the-app-and-the-phone)
- [Record a test](#record-a-test)
- [Stop and look](#stop-and-look)
- [Report](#report)
- [Prepare the app](#prepare-the-app)
- [Several phones](#several-phones)
- [Settings](#settings)

## How a test is written

```python
def test_login(app):
    app.clear_data()
    app.field("Email").fill("anna@test.com")
    app.button("Log in").tap()
    app.text("Hello, Anna").should_be_visible()
```

`app` is a pytest fixture: it starts your app and gives it to the test. `app.clear_data()` erases the data of the app, so the test always starts signed out. The other lines have two parts: `app.button("Log in")` says **what** to find, `.tap()` says what to **do** with it.

Every command waits for its element by itself, up to 5 seconds. To wait longer in one place, write `.tap(timeout=20)`.

## Find an element

What you write in quotes is one of two things:

- **A name from your app.** `"Log in"` and `"Email"` below are only examples. Write what you see on the screen of your app, letter for letter: `"Log in"` and `"log in"` are different names. If you make a mistake, the error shows the closest names on the screen.
- **A word from a list**, for example a direction: `"up"`, `"down"`, `"left"`, `"right"`. Below, every such list is given in full after "One of". Any other word is an error, and the error shows the list.

| Write | It finds | The name in quotes |
| --- | --- | --- |
| `app.button("Log in")` | a button or anything else that can be tapped | the text on the button |
| `app.field("Email")` | an input field | the caption or the hint of the field |
| `app.text("Hello")` | a text | the text itself |
| `app.icon("Cart")` | an icon or a picture without a text | its description for screen readers, `contentDescription` in Android. You cannot see it: click the icon in [app.pause()](#stop-and-look) to learn it |
| `app.switch("In stock only")` | a toggle: it is on or off, like "In stock only" in the filters of a shop | the text of the toggle |
| `app.checkbox("I agree to the terms")` | a checkbox: it has a tick or not, like "I agree to the terms" on a sign-up page | the text of the checkbox |
| `app.item("Milk")` | a row of a list: a product, a contact, a message | the whole text of the row. To find a row by a part of it, see `filter` below |
| `app.sheet()` | a sheet that slid up from the bottom over the page | usually nothing: one sheet is open at a time |
| `app.test_id("login")` | any element | the id the developer gave it in the code |

`checkbox` finds checkboxes, `switch` finds toggles. If you mix them up, the error suggests the right one. A few apps draw their own element and do not tell Android what it is: then both words find it.

When the name is not enough, narrow the search down:

| You need | Write |
| --- | --- |
| a part of the name, in small or capital letters | `app.text("hello", exact=False)` |
| an element inside another one | `app.sheet().button("Close")` |
| a row by what is written in it | `app.item().filter(has=app.text("Milk"))` |
| a button in that row | `app.item().filter(has=app.text("Milk")).button("Delete")` |
| a toggle without a name, next to a text; the same for a checkbox | `app.switch(near=app.text("In stock only"))` |
| one of two elements, whichever is there | `app.text("Done").or_(app.text("Error"))` |
| the first or the last of several equal elements | `app.button("Add").first`, `app.button("Add").last` |
| the same by number, counting from zero | `app.button("Add").nth(2)` is the third one |
| all of them, as a list | `app.button("Add").all()` |

If several elements match, an action does not pick one by chance: the test fails and says so.

`near` takes the closest element on the same line. It depends on how the screen is laid out, so use it only for elements without a name.

A usual Android dialog with a question and buttons does not need `app.sheet()`: name what is in it at once, for example `app.button("OK")`. Do the same if `app.sheet()` does not find your sheet: some apps do not mark it for Android.

Web pages inside the app need nothing special: the same commands find buttons, fields and texts there. Only a checkbox on a web page needs `.tap()` instead of `.check()`, and `.should_be_checked()` and `.is_checked()` do not work for it: Android does not tell whether it is ticked.

## Act

First name the element, then say what to do with it. `app.switch("In stock only")` by itself only finds the toggle and changes nothing. `.check()` after it turns the toggle on.

| Write | What happens |
| --- | --- |
| `app.button("Log in").tap()` | tap |
| `app.text("Photo").double_tap()` | tap twice |
| `app.text("Photo").long_press()` | touch and hold for a second. To hold longer, write the seconds: `.long_press(3)` |
| `app.field("Email").fill("anna@test.com")` | put a text into the field, instead of what was there |
| `app.field("Phone").type("1234")` | press the keys one by one. For fields that format the text while you type: a phone, a card, a code |
| `app.field("Email").clear()` | empty the field |
| `app.checkbox("I agree to the terms").check()` | tick the checkbox. If it is ticked already, it stays so |
| `app.checkbox("I agree to the terms").uncheck()` | untick the checkbox. If it is not ticked, it stays so |
| `app.switch("In stock only").check()` | turn the toggle on. If it is on already, it stays on |
| `app.switch("In stock only").uncheck()` | turn the toggle off. If it is off already, it stays off |
| `app.text("Terms of use").scroll_to()` | scroll the page until this element is on the screen: first down to the end, then up. To start another way, write `.scroll_to("up")`. One of: `"down"`, `"up"`, `"left"`, `"right"` |
| `app.test_id("cities").scroll("down")` | scroll this list by half of its size. One of: `"down"`, `"up"`, `"left"`, `"right"`. Returns `False` when the list has ended |
| `app.test_id("cities").scroll_to_end()` | scroll this list to the end. To the start: `.scroll_to_end("up")`. One of: `"down"`, `"up"`, `"left"`, `"right"` |
| `app.test_id("banners").swipe("left")` | swipe across the element, for example a carousel. One of: `"left"`, `"right"`, `"up"`, `"down"` |
| `app.test_id("map").pinch(2)` | zoom with two fingers. A number from 0.1 to 10 except 1: `2` zooms in, `0.5` zooms out |
| `app.test_id("map").screenshot("map.png")` | save a picture of the element. In quotes is the name of the file, any you like |

To scroll or swipe the whole page, no element is needed: `app.scroll("down")`, `app.swipe("left")`.

`scroll` and `swipe` name opposite things. In `scroll` it is what you want to see: `scroll("down")` shows what is below. In `swipe` it is where the finger goes: `swipe("up")` also shows what is below.

To go further at once, add `distance`, a part of the element from 0.05 to 0.9: `app.scroll("down", distance=0.9)`.

A picture is saved in PNG, in the folder where you run `pytest`. You can name another folder, `"pictures/map.png"`, if it exists.

## Check

A check waits until it is true. If the time is over, the test fails and the error shows what is on the screen.

| Write | Passes when |
| --- | --- |
| `app.text("Done").should_be_visible()` | the element is on the screen |
| `app.text("Loading").should_be_hidden()` | it is not on the screen |
| `app.test_id("total").should_have_text("$10")` | its text is exactly this, letter for letter |
| `app.test_id("total").should_contain_text("10")` | its text has this in it, in small or capital letters |
| `app.field("Email").should_have_value("anna@test.com")` | the field holds exactly this |
| `app.button("Pay").should_be_enabled()` | it can be tapped |
| `app.button("Pay").should_be_disabled()` | it cannot be tapped |
| `app.checkbox("I agree to the terms").should_be_checked()` | the checkbox is ticked |
| `app.checkbox("I agree to the terms").should_be_checked(False)` | the checkbox is not ticked |
| `app.switch("In stock only").should_be_checked()` | the toggle is on |
| `app.switch("In stock only").should_be_checked(False)` | the toggle is off |
| `app.field("Email").should_be_invalid()` | the app marked the field as wrong |
| `app.field("Email").should_be_invalid(False)` | the field has no such mark |
| `app.item().should_have_count(3)` | there are three such elements on the screen |

For anything else write a function that returns `True` or `False`. Rocket calls it again until it returns `True`:

```python
def is_sorted(items):
    names = items.all_inner_texts()
    return names == sorted(names)


def test_sorting(app):
    app.button("Sort by name").tap()
    app.item().should(is_sorted)
```

## Get values from the screen

Use these when the test needs the value itself, for example to compare a price before and after.

```python
price = app.test_id("price").inner_text()
app.button("Buy").tap()
app.test_id("total").should_have_text(price)
```

| Write | You get |
| --- | --- |
| `app.test_id("total").inner_text()` | the text of the element |
| `app.field("Email").input_value()` | the text in the field |
| `app.button("Pay").is_enabled()` | `True` if it can be tapped, `False` if not |
| `app.checkbox("I agree to the terms").is_checked()` | `True` if it is ticked, `False` if not. For a toggle: `True` if it is on |
| `app.text("Done").is_visible()` | `True` if it is on the screen right now, `False` if not |
| `app.text("Done").appears(timeout=3)` | `True` if it shows up within three seconds, `False` if not |
| `app.item().count()` | how many such elements are on the screen right now |
| `app.item().all_inner_texts()` | the texts of all such elements, as a list |

`.appears()` is for things that come only sometimes. Unlike a check, it does not fail the test:

```python
if app.text("Rate the app").appears(timeout=3):
    app.button("Later").tap()
```

### Where an element is on the screen

You need this rarely: when the place itself matters. For example, to check that the error is shown under the Email field and not somewhere else:

```python
def test_error_is_under_the_field(app):
    _, _, _, field_bottom = app.field("Email").bounding_box()
    _, error_top, _, _ = app.text("Wrong email").bounding_box()
    assert error_top >= field_bottom
```

`bounding_box()` returns four numbers in pixels: the left, top, right and bottom edges of the element. `all_bounding_boxes()` returns the same for all matching elements at once, as a list.

## The app and the phone

These commands need no element.

**The app**

| Write | What happens |
| --- | --- |
| `app.open()` | open the app again |
| `app.close()` | close the app |
| `app.clear_data()` | erase the data of the app and open it again; its permissions and language are reset too |
| `app.save_state("signed in")` | save the data of the app under a name, any you like, and restart the app: see [Prepare the app](#prepare-the-app) |
| `app.load_state("signed in")` | bring back the data saved under this name and restart the app |
| `app.open_link("myapp://settings")` | open a link in the app. It starts with `https://` or with the scheme of your app, like `myapp://` |
| `app.allow("CAMERA")` | give the app a permission |
| `app.deny("CAMERA")` | take a permission away |
| `app.set_language("en")` | change the language of the app (Android 13+). A language code: `"en"`, `"ru"`, `"pt-BR"` and so on |

A permission is named as in Android, in capital letters: `"CAMERA"`, `"RECORD_AUDIO"`, `"ACCESS_FINE_LOCATION"`, `"READ_CONTACTS"`, `"POST_NOTIFICATIONS"`. [All names](https://developer.android.com/reference/android/Manifest.permission). If your app does not ask for this permission itself, nothing changes and there is no error.

**The screen and the keys**

| Write | What happens |
| --- | --- |
| `app.back()` | press Back |
| `app.press("home")` | press a key. One of: `"back"`, `"home"`, `"enter"`, `"delete"`, `"tab"`, `"search"` |
| `app.hide_keyboard()` | hide the keyboard |
| `app.scroll("down")` | scroll the page by half of the screen. One of: `"down"`, `"up"`, `"left"`, `"right"` |
| `app.scroll_to_end()` | scroll the page to the end. To the start: `app.scroll_to_end("up")`. One of: `"down"`, `"up"`, `"left"`, `"right"` |
| `app.swipe("left")` | swipe across the screen. One of: `"left"`, `"right"`, `"up"`, `"down"` |
| `app.pinch(2)` | zoom with two fingers. A number from 0.1 to 10 except 1: `2` zooms in, `0.5` zooms out |
| `app.wait_still()` | wait until the page or the list stops scrolling |
| `app.rotate("landscape")` | turn the screen. One of: `"landscape"`, `"portrait"` |
| `app.screenshot("page.png")` | save a picture of the screen. In quotes is the name of the file, any you like |
| `app.start_video()` | start recording the screen |
| `app.stop_video("test.mp4")` | stop and save the video. In quotes is the name of the file, any you like |
| `app.screen()` | get what is on the screen as text |

**The phone**

| Write | What happens |
| --- | --- |
| `app.set_offline()` | turn the internet off |
| `app.set_offline(False)` | turn the internet on |
| `app.set_theme("dark")` | change the theme of the phone (Android 10+). One of: `"dark"`, `"light"` |
| `app.set_location(55.75, 37.61)` | change the location of the phone: latitude from -90 to 90, longitude from -180 to 180 |
| `app.add_photo("cat.jpg")` | put a photo into the gallery. In quotes is the path to a picture on your computer |
| `app.should_have_notification("Order 5")` | check that a notification of the app comes. In quotes is its title or text, or a part of it |
| `app.open_notification("Order 5")` | tap such a notification |
| `app.notifications()` | get all notifications of the app, each with `title` and `text` |
| `app.set_clipboard("text")` | put a text into the clipboard |
| `app.get_clipboard()` | get the text from the clipboard |
| `app.current_app()` | get the package name of the app on the screen, like `com.example.myapp` |
| `app.logs("MyTag")` | get the lines of the Android log with this tag. The tag is set in the code of the app |

After the test Rocket brings back the network, the theme, the language, the location and the rotation of the phone and removes the added photos.

## Record a test

```bash
python -m rocket record test_login.py --app com.example.myapp --clear-data
```

Use the app on the phone as usual. Every touch turns into a line of code, and you see it in the terminal:

```python
app.field("Email").fill("anna@test.com")
app.field("Password").fill(os.environ["ROCKET_PASSWORD"])
app.button("Log in").tap()
```

Press Ctrl+C to finish, and the test is saved to `test_login.py`.

- A page with the screen of the phone opens in the browser. There you can add checks: choose one and click an element.
- `--clear-data` erases the data of the app first, and the test begins with `app.clear_data()`. Without this option the data stays.
- Passwords are not saved. Before you run the test, put the password into the variable `ROCKET_PASSWORD`.

## Stop and look

Write `app.pause()` where you want the test to stop:

```python
app.button("Log in").tap()
app.pause()
```

A page with the live screen of the phone opens. Click an element, and it shows how to find it, for example `app.button("Log in")`. You can also write your own code and see what it finds. "Continue the test" goes on.

If the tests run on CI, remove `app.pause()`: it fails there.

## Report

The report is built in. Turn it on and say which folder to put it in:

```bash
pytest --rocket-report my-report
```

`my-report` is any folder you like, a new or an empty one: Rocket creates it in the folder where you run `pytest`. You can also write a full path, `~/reports/shop`. The next run replaces the report, so do not keep your own files there. Rocket refuses a folder that already has files of somebody else. Without this option Rocket writes no report.

Open `my-report/index.html` after the run: all tests, and for each one the steps, the screen before and after, the place of the tap and the error. With pictures a run takes about a quarter longer.

`--rocket-video all` adds a video of every test, `--rocket-video failed` only of the failed ones:

```bash
pytest --rocket-report my-report --rocket-video failed
```

To have the report every time, add a line to `pytest.ini`:

```ini
addopts = --rocket-report my-report
```

The same data for scripts is in `my-report/results.json`.

**What gets into the report.** Pictures and videos show everything that was on the screen: names, phone numbers, messages, a password if the app shows it. Error messages repeat the text of the screen and the lines of your test. If you use Allure, the screen of a failed test gets there too, even without `--rocket-report`.

Rocket keeps all this only on your computer and sends it nowhere. Where to put it, whom to show it to and when to delete it is up to you:

- test with accounts and data made up for tests;
- add a line `my-report/` to `.gitignore`, so that the report does not get into the repository;
- look through the report before you send it to somebody;
- to remove old pictures, delete the whole folder: some of them can stay there after the next run.

## Prepare the app

Rocket opens the app before every test and keeps its data: if you were signed in, you stay signed in. When a test needs a clean app, call `app.clear_data()`. What to prepare and what to clean up is up to you: write it in the test or in a pytest fixture.

**Start from a clean app:**

```python
import pytest


@pytest.fixture
def clean_app(app):
    app.clear_data()
    return app


def test_welcome_page(clean_app):
    clean_app.text("Welcome").should_be_visible()
```

**Sign in once for many tests.** The first test signs in and saves the state of the app, the next ones load it:

```python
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


def test_profile(signed_in):
    signed_in.button("Profile").tap()
    signed_in.text("anna@test.com").should_be_visible()
```

`load_state` returns `False` when there is nothing to load. A saved state can be loaded until the end of the run or until any test calls `clear_data()`: it erases all saved states. The copy stays in the data of the app on the phone, so use a test account.

Saving works with debug builds only: Android does not let anyone copy the data of a release build.

## Several phones

With `pytest-xdist` the tests are shared between phones and the run is faster:

```bash
pip install pytest-xdist
pytest -n 2 --rocket-serial PHONE1,PHONE2
```

`adb devices` shows the serial numbers of the phones. `-n` is how many phones to use.

## Settings

In `pytest.ini`:

| Setting | What for |
| --- | --- |
| `rocket_app = com.example.myapp` | the app to test, already on the phone |
| `rocket_apk = builds/myapp.apk` | or a file on your computer: Rocket installs it on the phone before the run. Useful when a new build comes often. Needs the build-tools of Android Studio |
| `rocket_timeout = 15` | how many seconds commands wait, 5 by default |

On the command line:

| Option | What for |
| --- | --- |
| `--rocket-app NAME`, `--rocket-apk PATH` | the same as in `pytest.ini`, for one run |
| `--rocket-serial SERIAL` | which phone to use when there are several |
| `--rocket-report my-report` | write the report to this folder |
| `--rocket-video all`, `--rocket-video failed` | add videos to the report, together with `--rocket-report` |
