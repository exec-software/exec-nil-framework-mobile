#!/usr/bin/env python3
"""Run each console example on the desktop and on one Android device and compare."""
import argparse
import os
import re
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ADB = Path(os.environ.get("ANDROID_HOME", Path.home() / "Android" / "Sdk")) / "platform-tools" / "adb"


def call(*command, timeout=120):
    return subprocess.run([str(part) for part in command], capture_output=True, text=True, timeout=timeout)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--device", required=True)
    parser.add_argument("--abi", choices=("arm64-v8a", "x86_64"))
    args = parser.parse_args()
    adb = (ADB, "-s", args.device)
    abi = ("--abi", args.abi) if args.abi else ()
    failures = 0
    for project in sorted((ROOT / "examples").glob("hello-*")):
        built = call(ROOT / "nilmobile", "build", project, "--target", "desktop")
        assert built.returncode == 0, built.stderr
        desktop = call(built.stdout.splitlines()[-1])
        expected = desktop.stdout.splitlines()

        identifier = re.search(r'identifier is "(.+)"', (project / "nil.mobile.nildata").read_text()).group(1)
        started = call(ROOT / "nilmobile", "run", project, "--target", "android", "--device", args.device, *abi)
        assert started.returncode == 0, started.stderr
        seen, pid = [], call(*adb, "shell", "pidof", identifier).stdout.strip()
        deadline = time.monotonic() + 20
        while pid and time.monotonic() < deadline and len(seen) < len(expected):
            time.sleep(0.3)
            seen = call(*adb, "logcat", "-d", "-v", "raw", "-s", "nilapp", f"--pid={pid}").stdout.splitlines()
            seen = [line for line in seen if line and not line.startswith(("---------", "[exited with", "s_gl"))]
        passed = bool(expected) and seen == expected
        failures += not passed
        print(f"{'ok  ' if passed else 'FAIL'} {project.name}: {seen}" + ("" if passed else f" expected {expected}"))
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
