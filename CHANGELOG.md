# Changes

## 0.1.0

The first version. Android only, tested on a Pixel 8 Pro with Android 17.

- Tests in Python with pytest: elements are found by what a person sees, commands and checks wait by themselves. What has no name of its own is found by the text next to it: `near`.
- Recording: use the app on the phone, and the code of the test is written.
- `app.pause()` stops a test and shows the live screen, where you can pick an element.
- A report with steps, pictures and video, written to the folder you name: `--rocket-report FOLDER`, `--rocket-video`. A failed test attaches the screen to Allure when it is in use.
- Control of the phone: network, theme, language, location, photos, permissions, notifications, rotation. The settings come back after the test.
- Saved sign-in, several phones at once, web pages inside an app.
