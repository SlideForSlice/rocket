import json
import subprocess
import sys

CORE = "core/target/release/rocket-core"
DEMO = "dev.rocket.demo"


class Core:
    def __init__(self) -> None:
        self.process = subprocess.Popen(
            [CORE, "--trace", "core/target/login-trace"],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            start_new_session=True,
        )
        self.id = 0

    def send(self, command: str, **fields: object) -> dict:
        self.id += 1
        request = {"id": self.id, "command": command, **fields}
        self.process.stdin.write(json.dumps(request, ensure_ascii=False) + "\n")
        self.process.stdin.flush()
        answer = json.loads(self.process.stdout.readline())
        assert answer["ok"], answer
        return answer

    def close(self) -> None:
        self.process.stdin.close()
        self.process.wait()


def main(agent_apk: str, demo_apk: str) -> None:
    core = Core()
    try:
        print(core.send("prepare", agent_apk=agent_apk))
        core.send("install", apk=demo_apk)
        core.send("start", app=DEMO)
        core.send("fill", target={"role": "field", "name": "Email"}, text="anna@test.com")
        core.send("fill", target={"role": "field", "name": "Password"}, text="secret")
        core.send("tap", target={"role": "button", "name": "Log in"})
        core.send("check", target={"role": "text", "name": "Hello, Anna"}, state="visible")
        core.send("stop", app=DEMO)
        print("login passed")
    finally:
        core.close()


if __name__ == "__main__":
    main(*sys.argv[1:])
