#!/usr/bin/env python3
"""Exercise Daypack on one unlocked Android test phone in portrait orientation.

Uses the selected display for touch input. Dismiss Android's first full-screen
hint if it appears. A separate debug application keeps existing lists intact.
"""
import argparse
from itertools import groupby
from pathlib import Path
import shutil
import subprocess
import tempfile
import time

from test_ui import ACTIVITY, ROOT, Device, Screen, nilmobile, wait


APP = "software.exec.nilmobile.daypacktest"


def rows(screen):
    """Find Clay row interiors away from text, ignoring borders and progress."""
    x = screen.width * 4 // 5
    fills = {(26, 26, 26): 0, (34, 34, 34): 1}
    colors = (screen.rgb(x, y) for y in range(screen.height))
    result = []
    top = 0
    for color, run in groupby(colors):
        bottom = top + sum(1 for _ in run)
        if color in fills and bottom - top > screen.height // 30:
            result.append((x, (top + bottom) // 2, fills[color]))
        top = bottom
    return result


def exercise(device):
    def shell(command):
        return subprocess.check_output([*device.adb, "shell", command], timeout=30, text=True).strip()

    def focused():
        return f" {APP}/" in shell("dumpsys window | grep mCurrentFocus || true")

    def send(command):
        if not focused():
            raise RuntimeError("Daypack lost focus before input")
        shell("input " + command)

    def expect(mask):
        def drawn():
            if not focused():
                return None
            found = rows(Screen(device))
            if len(found) == 5 and sum(bit << i for i, (_, _, bit) in enumerate(found)) == mask:
                return [f"{x} {y}" for x, y, _ in found]

        points = wait(drawn)
        if not points:
            raise AssertionError(f"expected five visible Daypack rows with selection {mask:05b}")
        if mask and shell(f"run-as {APP} cat files/data/daypack.txt") != str(mask):
            raise AssertionError("saved list differs from the screen")
        return points

    start = f"am start -W -n {APP}/{ACTIVITY}"
    shell(start)
    points = expect(0)
    send(f"tap {points[0]}")
    points = expect(1)
    send(f"swipe {points[1]} {points[3]} 500")
    time.sleep(0.3)
    points = expect(1)
    send(f"tap {points[3]}")
    expect(9)
    print("ok   Daypack tap, drag across rows and saved selections")

    pid = shell(f"pidof {APP}")
    send("keyevent KEYCODE_HOME")
    if not wait(lambda: not focused()):
        raise AssertionError("Daypack did not go into the background")
    shell(start)
    expect(9)
    if shell(f"pidof {APP}") != pid:
        raise AssertionError("Daypack restarted during resume")
    print("ok   Daypack resume in the same process")

    shell(f"am force-stop {APP}")
    if not wait(lambda: not shell(f"pidof {APP} || true")):
        raise AssertionError("the old process did not stop")
    shell(start)
    points = expect(9)
    send(f"tap {points[4]}")
    expect(25)
    send("keyevent KEYCODE_BACK")
    if not wait(lambda: not shell(f"pidof {APP} || true")):
        raise AssertionError("Back did not close Daypack")
    print("ok   Daypack cold restart, further input and Back")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--device", required=True)
    parser.add_argument("--abi", choices=sorted(nilmobile.TRIPLES), action="append")
    args = parser.parse_args()
    tools = nilmobile.Toolchain()
    tools.android()
    device = Device(tools, nilmobile.pick_device(tools, args.device))
    with tempfile.TemporaryDirectory() as work:
        root = shutil.copytree(ROOT / "examples/daypack", Path(work) / "daypack",
                               ignore=shutil.ignore_patterns("build"))
        config = root / "nil.mobile.nildata"
        config.write_text(config.read_text().replace("software.exec.nilmobile.daypack", APP))
        if tools.read(config)["identifier"] != APP:
            raise RuntimeError("Daypack test must use a separate application ID")
        project = nilmobile.Project(root, tools, locked=True)
        apk = nilmobile.build_android(project, args.abi or list(nilmobile.TRIPLES), False)
        with device.temporary_install(apk, APP):
            exercise(device)


if __name__ == "__main__":
    main()
