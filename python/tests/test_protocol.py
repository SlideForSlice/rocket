import json
from pathlib import Path
from typing import get_args

import pytest

from rocket import App, Core
from rocket.app import Direction, Key, Orientation
from rocket.code import FINDERS, action

ROOT = Path(__file__).parents[2]
EXAMPLES = [
    json.loads(line) for line in (ROOT / "protocol/examples.jsonl").read_text(encoding="utf-8").splitlines()
]
IN_PYTHON = [example for example in EXAMPLES if example["python"]]


@pytest.mark.parametrize("example", IN_PYTHON, ids=lambda example: example["python"])
def test_python_sends_what_the_example_says(core_log, example):
    core = Core()
    eval(example["python"], {"app": App(core, "com.shop")})
    core.close()
    sent = core_log()[1]
    del sent["id"]
    assert sent == example["request"]


@pytest.mark.parametrize("example", EXAMPLES, ids=lambda example: example["request"]["command"])
def test_a_run_page_names_every_command(example):
    command = example["request"]["command"]
    assert action(example["request"]) != command


def test_every_word_of_python_has_an_example():
    requests = json.dumps([example["request"] for example in IN_PYTHON])
    for name, words in {
        "role": FINDERS,
        "direction": get_args(Direction),
        "key": get_args(Key),
        "orientation": get_args(Orientation),
    }.items():
        for word in words:
            assert f'"{name}": "{word}"' in requests


def test_every_command_is_described():
    described = (ROOT / "docs/protocol.md").read_text(encoding="utf-8")
    for example in EXAMPLES:
        assert f"`{example['request']['command']}`" in described
