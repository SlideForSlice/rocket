import os
import platform
import shutil
import sys
import sysconfig
import zlib
from pathlib import Path

from setuptools import setup
from setuptools.command.bdist_wheel import bdist_wheel
from setuptools.command.build_py import build_py

ROOT = Path(__file__).resolve().parent.parent
CORE = ROOT / "core/target/release" / ("rocket-core.exe" if os.name == "nt" else "rocket-core")
AGENT = ROOT / "apk/rocket-agent.apk"
VERSION = "0.1.0"


class PackPrograms(build_py):
    def run(self) -> None:
        super().run()
        if self.editable_mode:
            return
        folder = Path(self.build_lib) / "rocket/bin"
        folder.mkdir(parents=True, exist_ok=True)
        for program in (CORE, AGENT):
            if not program.is_file():
                raise SystemExit(f"There is no {program}. Build the package with ./build-wheel.sh")
            shutil.copy2(program, folder)


class PlatformWheel(bdist_wheel):
    def finalize_options(self) -> None:
        super().finalize_options()
        self.root_is_pure = False

    def get_tag(self) -> tuple[str, str, str]:
        system = f"macosx-11.0-{platform.machine()}" if sys.platform == "darwin" else sysconfig.get_platform()
        return "py3", "none", system.replace("-", "_").replace(".", "_")


def version() -> str:
    if os.environ.get("ROCKET_RELEASE"):
        return VERSION
    parts = [CORE, AGENT, *sorted((ROOT / "python/rocket").glob("*.*"))]
    return f"{VERSION}+{zlib.crc32(b''.join(part.read_bytes() for part in parts if part.is_file())):08x}"


setup(
    version=version(),
    long_description=(ROOT / "README.md").read_text(encoding="utf-8"),
    long_description_content_type="text/markdown",
    cmdclass={"build_py": PackPrograms, "bdist_wheel": PlatformWheel},
    options={"build": {"build_base": str(ROOT / "build/python")}},
)
