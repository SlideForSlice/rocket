# Rocket commands

A test starts the core, `rocket-core`, as a usual process and writes to its stdin. One line is one JSON request. The answer comes as one line in stdout. When stdin closes, the core stops the agent on the phone and exits by itself.

The core talks to the agent on the phone in the same way, JSON line by line, through `adb forward`. The first line is a one-time secret, so that another app on the phone cannot command the agent. The name of the socket on the phone is new and random each time, so that another app cannot take it first and pretend to be the agent.

## Commands

| Command | Fields | Done by |
| --- | --- | --- |
| `prepare` | `agent_apk`, `serial` (when there are several phones; with commas: take a free one) | core |
| `install` | `apk`; answers `app`, the package name, if the Android SDK has `aapt2` | core |
| `start` | `app`: bring the phone settings back and start the app from its first page | core |
| `clear_data` | `app`: erase its data and start it, the phone settings stay | core |
| `open` | `app`: bring back to the screen without a restart | core |
| `open_link` | `app`, `link`: open the link in this very app | core |
| `rotate` | `orientation`: `portrait` or `landscape`; waits until the screen turns | core |
| `stop` | `app` | core |
| `save_state` | `app`, `name`: close the app and copy its files inside its own folder | core |
| `load_state` | `app`, `name`: put the files back from the copy and start, the phone settings stay; `no_state` leaves the app as it was | core |
| `permission` | `app`, `permission`, `allow` | core |
| `add_photo` | `photo` | core |
| `set_location` | `latitude`, `longitude` | core |
| `set_offline` | `offline`: turn Wi-Fi and mobile data off, or bring them back as they were, and wait for the change | core |
| `set_theme` | `theme`: `light` or `dark` | core |
| `set_language` | `app`, `language`: a code like `en` or `pt-BR`, for this app only | core |
| `start_video` | none | core |
| `stop_video` | `video`: the MP4 file on the computer to write | core |
| `screenshot` | none: put a picture of the screen into the trace if the last passed check has none yet | core |
| `notifications` | `app`; answers `notifications`: `title` and `text` of each one, the newest first | core and agent |
| `check_notification`, `open_notification` | `app`, `text`: a part of the title or of the text, `timeout_ms` | core and agent |
| `logs` | `tag`; answers `logs`: lines of the Android log with this tag since the app was last started by `start`, `clear_data` or `load_state` | core |
| `find` | `target`, `timeout_ms`; answers `element` | agent |
| `find_all` | `target`; answers `elements`, without waiting | agent |
| `read_all` | `target`, `timeout_ms`; answers `elements` when their texts and places stop changing | agent |
| `appears` | `target`, `timeout_ms`; answers `appeared`, a missing element is not an error | agent |
| `inspect` | `x`, `y`; answers `elements`: what is seen in this point and what in it can be tapped, each with `locators` | agent |
| `touches` | `watch`; answers `acts`: what a person did on the phone since the last question. The first question with `true` starts the watching, `false` ends it | agent |
| `tap` | `target`, `times`, `hold_ms`, `timeout_ms`; answers `point`, the place of the touch | agent |
| `fill`, `type` | `target`, `text`, `timeout_ms` | agent |
| `set_checked` | `target`, `checked`, `timeout_ms` | agent |
| `check` | `target`, `state`, `text` or `count`, `timeout_ms` | agent |
| `swipe` | `target` (without it the whole screen), `direction` of the finger, `distance` from 0 to 1, `duration_ms`, `timeout_ms` | agent |
| `pinch` | `target` (without it the whole screen), `scale` from 0.1 to 10: how many times the distance between the fingers changes, `duration_ms`, `timeout_ms` | agent |
| `scroll` | `target` (without it the main list), `direction` of the look, `distance`, `timeout_ms`; answers `moved`, `false` at the edge of the list | agent |
| `scroll_to_end` | `target` (without it the main list), `direction`, `timeout_ms` | agent |
| `wait_still` | `timeout_ms`: wait until the main list stops | agent |
| `scroll_to` | `target`, `direction`, `timeout_ms` | agent |
| `press` | `key`: `back`, `home`, `enter`, `delete`, `tab`, `search` | agent |
| `hide_keyboard`, `current_app`, `get_clipboard`, `snapshot` | none | agent |
| `set_clipboard` | `text` | agent |
| `capture` | `target` (without it the whole screen), `preview` (JPEG of half the size, faster), `timeout_ms`; answers `image`, the picture in base64 | agent |

`state`: `visible`, `hidden`, `enabled`, `disabled`, `valid`, `invalid`, `checked`, `unchecked`, `text`, `contains_text`, `value`, `count`.

In `target` only `role` is required: `button`, `field`, `text`, `icon`, `test_id`, `switch`, `checkbox`, `item`, `sheet`, `either` (whatever is found of the list `any`). The rest is optional: `name`, `exact` (`false`: a part of the name is enough), `has` (a list of `target` that must be inside), `inside` (a `target` to look inside), `near` (a `target` on the same line, the closest element to it counts), `index` (a negative one counts from the end). `timeout_ms` is 5000 by default.

## Example

    {"id": 7, "command": "tap", "target": {"role": "button", "name": "Log in"}, "timeout_ms": 5000}
    {"id": 7, "ok": true}
    {"id": 7, "ok": false, "error": "not_found", "message": "...", "similar": ["Log in with a code"], "screen": ["..."]}

The answer of the agent also has measurements: `agent_ms`, `read_ms`, `match_ms`, `reads`, `nodes`.

## Errors

| From | Codes |
| --- | --- |
| agent | `not_found`, `ambiguous`, `disabled`, `moving`, `covered`, `still_visible`, `wrong_state` (what it really is lies in `actual`), `not_typable`, `not_checkable`, `not_scrollable`, `endless`, `still_moving`, `keyboard_open`, `not_injected`, `bad_scale`, `not_confirmed`, `not_editable`, `not_applied`, `no_screen`, `unknown_command`, `internal` |
| core | `bad_request`, `not_prepared`, `connection_lost` |
| phone and adb | `adb_not_found`, `adb_failed`, `no_device`, `many_devices`, `device_busy`, `lock_failed`, `device_not_ready`, `device_locked`, `permission_failed`, `bad_photo`, `photo_failed`, `bad_location`, `location_failed`, `bad_log_tag`, `logs_failed`, `app_not_started`, `file_not_found`, `install_failed`, `agent_not_started`, `version_mismatch`, `bad_link`, `link_not_opened`, `not_rotated`, `rotation_failed`, `bad_app_name`, `app_not_found`, `clear_failed`, `start_failed`, `not_debuggable`, `no_state`, `state_failed`, `bad_state_name` |

`connection_lost` and `not_confirmed` mean that the result is unknown. The core does not repeat the command, otherwise a "Pay" button could be pressed twice.

## Common examples and the version check

`protocol/examples.jsonl` has an example for every command and every word of the protocol: the Python code and the request it sends. All three parts check themselves against this file: Python sends exactly this request, the core accepts it and passes it on without losses, the agent reads every field of it. A new command starts with a line in this file, then the tests show where it is still missing.

A checksum of the file, `cksum`, is computed at build time. The agent names its own when it connects, the core compares it with its own and answers `version_mismatch` if they differ. So after a change in the examples build both the core and the agent. The checksum does not notice changes that leave the commands as they were.

## One phone, one run

The core holds the phone from `prepare` until it exits: it locks the file `rocket-<serial>.lock` in the temporary folder. If all named phones are busy, `prepare` waits 10 seconds and answers `device_busy`.

## Trace

The core locks the trace folder with the file `.lock`. If another run writes there, the core touches nothing and exits with code 75. At the start it removes the pictures and the pages `<number>-*.html` of the previous run.

With `--trace FOLDER` the core writes one JSON line per command to `FOLDER/steps.jsonl`: the request, the answer, `step`, `started_at_ms`, `duration_ms`. For commands that change the screen, pictures before and after lie next to it (`7-before.jpg`, `7-after.jpg`), for `find`, `read_all`, `check` and `appears` only after and only when they fail: the screen of a passed one is on the next picture. `screenshot` at the end of a test adds this picture if the last check has none yet. `stop`, `save_state` and `permission` take it before they close the app. The fields `before` and `after` hold the file names. `duration_ms` does not include the time of the pictures. Typed text, links, everything read from the screen, the clipboard and the log, `capture` pictures, the fields `screen` and `similar` and the messages of `not_applied` and `wrong_state` do not get there: they may hold passwords and codes. They stay in the answer to the test. The pictures show typed text unless the app hides it, so do not publish the trace folder.
