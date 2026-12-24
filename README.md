# Rocket

Rocket is a tool for automating mobile apps on Android and iOS. Tests are written in Python or Java.

| | Available now | Planned |
| --- | --- | --- |
| Platform | Android | iOS |
| Language | Python | Java |
| Computer | Mac with Apple Silicon | Windows, Linux |

```python
def test_login(app):
    app.clear_data()
    app.field("Email").fill("anna@test.com")
    app.field("Password").fill("secret")
    app.button("Log in").tap()
    app.text("Hello, Anna").should_be_visible()
```

- **Simple.** Elements are found by what a person sees. Rocket waits for the app by itself, no `sleep` needed.
- **Records tests.** Use the app on the phone, and every touch becomes a line of the test.
- **Shows what happened.** A report with steps, screenshots and video is built in.
- **Controls the phone.** Network, theme, language, location, permissions, notifications, rotation.

Rocket is young: this is version 0.1.0, and the commands may still change.

## Install

**1. Install Rocket.** You need Python 3.11 or newer:

```bash
pip install rocket-mobile
```

In code it is called `rocket`.

**2. Install adb**, the program that talks to the phone. If you have Android Studio, you already have it.

```bash
brew install --cask android-platform-tools
```

**3. Prepare the phone.** Turn on [USB debugging](https://developer.android.com/studio/debug/dev-options), connect the phone and allow debugging on its screen.

## The first test

**1. Find the package name of your app**, the name Android knows it by. This command lists the apps you have installed:

```bash
adb shell pm list packages -3
```

**2. Write the name into `pytest.ini`** next to your tests. Put your own instead of `com.example.myapp`:

```ini
[pytest]
rocket_app = com.example.myapp
```

**3. Write a test** in `test_login.py`, like the one above, with the buttons and fields of your app. Or record it: start the command, use the app on the phone and press Ctrl+C when you are done.

```bash
python -m rocket record test_login.py --app com.example.myapp --clear-data
```

Rocket opens the app before every test. You choose how it starts:

| The test starts | What to do |
| --- | --- |
| with the data the app has now: signed in, with a full cart | nothing, Rocket keeps the data |
| clean, as after installation: signed out, everything empty | write `app.clear_data()` as the first line. When recording, add `--clear-data`, and this line is written for you |

A login test needs a clean app: otherwise the second run starts already signed in.

**4. Run it:**

```bash
pytest
```

If a test fails, the error shows what was on the screen. To see every step with pictures, say where to put the report: `pytest --rocket-report my-report`. The pictures show everything that was on the screen, so [look through them](https://github.com/SlideForSlice/rocket/blob/main/docs/python.md#report) before you share the report.

On the first run Rocket installs its helper app, Rocket Agent, on the phone. It reads the screen and presses the buttons.

## More

- [All commands and options](https://github.com/SlideForSlice/rocket/blob/main/docs/python.md)
- [What changed](https://github.com/SlideForSlice/rocket/blob/main/CHANGELOG.md)
- [How to help](https://github.com/SlideForSlice/rocket/blob/main/CONTRIBUTING.md)

Rocket is free under the [Apache License 2.0](https://github.com/SlideForSlice/rocket/blob/main/LICENSE).
