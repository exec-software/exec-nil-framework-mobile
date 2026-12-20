#!/usr/bin/env python3
"""Run each console example, and a database program, on the desktop and on one Android device and compare."""
import argparse
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ADB = Path(os.environ.get("ANDROID_HOME", Path.home() / "Android" / "Sdk")) / "platform-tools" / "adb"


def call(*command, timeout=120):
    return subprocess.run([str(part) for part in command], capture_output=True, text=True, timeout=timeout)


def database_project(root: Path) -> Path:
    (root / "src").mkdir()
    shutil.copy(ROOT / ".deps/framework/tests/language/database-sqlite-runtime.ny", root / "src" / "main.ny")
    for name in ("nil.project.nildata", "nil.mobile.nildata"):
        config = (ROOT / "examples/hello-ny" / name).read_text()
        (root / name).write_text(config.replace("hello-ny", "database").replace("hellony", "database"))
    return root


def compare(project: Path, adb, device: str, abi) -> bool:
    """Print the outcome and return whether it failed."""
    built = call(ROOT / "nilmobile", "build", project, "--target", "desktop")
    assert built.returncode == 0, built.stderr
    desktop = call(built.stdout.splitlines()[-1])
    expected = desktop.stdout.splitlines()

    identifier = re.search(r'identifier is "(.+)"', (project / "nil.mobile.nildata").read_text()).group(1)
    started = call(ROOT / "nilmobile", "run", project, "--target", "android", "--device", device, *abi)
    assert started.returncode == 0, started.stderr
    seen, pid = [], call(*adb, "shell", "pidof", identifier).stdout.strip()
    deadline = time.monotonic() + 20
    while pid and time.monotonic() < deadline and len(seen) < len(expected):
        time.sleep(0.3)
        seen = call(*adb, "logcat", "-d", "-v", "raw", "-s", "nilapp", f"--pid={pid}").stdout.splitlines()
        seen = [line for line in seen if line and not line.startswith(("---------", "[exited with", "s_gl"))]
    passed = bool(expected) and seen == expected
    print(f"{'ok  ' if passed else 'FAIL'} {project.name}: {seen}" + ("" if passed else f" expected {expected}"))
    return not passed


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--device", required=True)
    parser.add_argument("--abi", choices=("arm64-v8a", "x86_64"))
    args = parser.parse_args()
    adb = (ADB, "-s", args.device)
    abi = ("--abi", args.abi) if args.abi else ()
    with tempfile.TemporaryDirectory(prefix="nil-mobile-db-") as directory:
        return 1 if sum([compare(project, adb, args.device, abi) for project in
                         (*sorted((ROOT / "examples").glob("hello-*")), database_project(Path(directory)))]) else 0


if __name__ == "__main__":
    sys.exit(main())
