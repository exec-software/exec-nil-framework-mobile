#!/usr/bin/env python3
"""Drive Field Notes on an unlocked portrait Android test device.

Enable the on-screen keyboard even with a physical keyboard attached.
Dismiss the system's first full-screen hint if it appears. This test uses
a temporary app ID and does not change keyboard or display settings.
"""
import argparse
from itertools import groupby
from pathlib import Path
import shutil
import subprocess
import tempfile
import time

from test_ui import ROOT, Device, Screen, nilmobile, wait


APP = "software.exec.nilmobile.fieldnotestest"


def controls(screen):
    """Find the orange Save button and the neighboring input on a Clay canvas."""
    x = screen.width * 4 // 5
    top = 0
    for color, run in groupby(screen.rgb(x, y) for y in range(screen.height // 2)):
        bottom = top + sum(1 for _ in run)
        r, g, b = color
        if r > 90 and r > g * 1.8 and g > b * 1.5 and bottom - top > screen.height // 50:
            y = (top + bottom) // 2
            return f"{screen.width // 3} {y}", f"{x} {y}"
        top = bottom


def exercise(device):
    def shell(command):
        return subprocess.check_output([*device.adb, "shell", command], timeout=30, text=True)

    def focused():
        return f" {APP}/" in shell("dumpsys window | grep mCurrentFocus || true")

    def send(command):
        if not focused():
            raise RuntimeError("Field Notes lost focus before input")
        shell("input " + command)

    def keyboard(shown):
        status = "mInputShown=" + str(shown).lower()
        if not wait(lambda: focused() and status in shell("dumpsys input_method")):
            raise AssertionError("expected " + status + " with Field Notes in front")
        time.sleep(0.5)  # Let the surface follow the keyboard animation.

    def expect(name, content):
        def read():
            return shell(f"run-as {APP} cat files/data/{name}.txt 2>/dev/null || echo missing")

        if not wait(lambda: read() == content):
            raise AssertionError(f"{name}: expected {content!r}, got {read()!r}")

    def launch():
        device.start(APP)
        points = wait(lambda: focused() and controls(Screen(device)))
        if not points:
            raise AssertionError("could not find the Field Notes editor")
        send(f"tap {points[0]}")
        keyboard(True)
        return points

    field, _ = launch()
    send("text Trail%smapx")
    send("keyevent KEYCODE_DEL")
    expect("draft", "Trail map")
    send("keyevent KEYCODE_BACK")
    keyboard(False)
    send(f"tap {field}")
    keyboard(True)
    send("keyevent KEYCODE_ENTER")
    expect("note-1", "Trail map")
    expect("draft", "")
    print("ok   Field Notes keyboard dismissal, reopening, deletion and Enter")

    send("text Pack%swater")
    expect("draft", "Pack water")
    _, save = launch()  # Force a cold restart before resuming the draft.
    send("keyevent KEYCODE_MOVE_END")
    send("text %stoday")
    expect("draft", "Pack water today")
    send(f"tap {save}")
    expect("note-2", "Pack water today")
    expect("note-1", "Trail map")
    expect("draft", "")
    print("ok   Field Notes cold restart, draft recovery and touch Save")

    # Simulate another writer creating the next note after startup. A stale
    # editor must neither overwrite it nor discard the user's pending text.
    send("text Local")
    expect("draft", "Local")
    shell(f"run-as {APP} sh -c 'printf Remote > files/data/note-3.txt'")
    send("keyevent KEYCODE_ENTER")
    send("text x")
    expect("draft", "Localx")
    expect("note-3", "Remote")
    if ".ny-write-" in shell(f"run-as {APP} ls -a files/data"):
        raise AssertionError("unexpected staging file after publication")
    print("ok   Field Notes refuses to overwrite a concurrently added note")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--device", required=True)
    parser.add_argument("--abi", choices=sorted(nilmobile.TRIPLES), action="append")
    args = parser.parse_args()
    tools = nilmobile.Toolchain()
    tools.android()
    device = Device(tools, nilmobile.pick_device(tools, args.device))
    with tempfile.TemporaryDirectory() as work:
        root = shutil.copytree(ROOT / "examples/fieldnotes", Path(work) / "fieldnotes",
                               ignore=shutil.ignore_patterns("build"))
        config = root / "nil.mobile.nildata"
        config.write_text(config.read_text().replace("software.exec.nilmobile.fieldnotes", APP))
        if tools.read(config)["identifier"] != APP:
            raise RuntimeError("Field Notes test must use a separate application ID")
        project = nilmobile.Project(root, tools, locked=True)
        apk = nilmobile.build_android(project, args.abi or list(nilmobile.TRIPLES), False)
        with device.temporary_install(apk, APP):
            exercise(device)


if __name__ == "__main__":
    main()
