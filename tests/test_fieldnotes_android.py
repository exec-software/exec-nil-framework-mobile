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
import zipfile

from test_ui import ROOT, Device, Screen, nilmobile, wait


APP = "software.exec.nilmobile.fieldnotestest"
PROBE = "software.exec.nilmobile.inputtest"


def composition_test(device, tools, work):
    """Install the input-method fixture separately. The app has no test hooks."""
    classes, dex = work / "classes", work / "dex"
    classes.mkdir()
    dex.mkdir()
    jar = tools.platform / "android.jar"
    manifest = work / "AndroidManifest.xml"
    manifest.write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{PROBE}">
  <uses-sdk android:minSdkVersion="{tools.min_api}" android:targetSdkVersion="36"/>
  <application android:allowBackup="false"/>
  <instrumentation android:name=".FieldNotesComposition" android:targetPackage="{APP}"/>
</manifest>''')
    run = nilmobile.run
    run("javac", "--release", "17", "-classpath", jar, "-d", classes,
        ROOT / "tests/FieldNotesComposition.java")
    run(tools.build_tools / "d8", "--release", "--min-api", tools.min_api, "--lib", jar,
        "--output", dex, *sorted(classes.rglob("*.class")))
    raw, aligned, signed = work / "raw.apk", work / "aligned.apk", work / "probe.apk"
    run(tools.build_tools / "aapt2", "link", "--manifest", manifest, "-I", jar, "-o", raw)
    with zipfile.ZipFile(raw, "a") as apk:
        apk.write(dex / "classes.dex", "classes.dex", zipfile.ZIP_DEFLATED)
    run(tools.build_tools / "zipalign", "-f", "4", raw, aligned)
    run(tools.build_tools / "apksigner", "sign", "--ks", nilmobile.debug_keystore(),
        "--ks-pass", "pass:android", "--out", signed, aligned)
    with device.temporary_install(signed, PROBE):
        output = subprocess.check_output([*device.adb, "shell", "am", "instrument", "-w", "-r",
                                          PROBE + "/.FieldNotesComposition"], text=True, timeout=60)
        if "INSTRUMENTATION_RESULT: composition=passed" not in output or "INSTRUMENTATION_CODE: -1" not in output:
            raise AssertionError("input-method check failed: " + output[-600:])
        print("ok   Field Notes visible preedit, replacement, cancellation and exact UTF-8 commit")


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


def exercise(device, clipboard=False):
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

    if clipboard:
        # Only use a disposable test clipboard. Copy before the first paste
        # and check exactly what made it through the platform service.
        send("text North")
        expect("draft", "North")
        send("keycombination KEYCODE_CTRL_LEFT KEYCODE_A")
        send("keycombination KEYCODE_CTRL_LEFT KEYCODE_X")
        expect("draft", "")
        send("keycombination KEYCODE_CTRL_LEFT KEYCODE_V")
        expect("draft", "North")
        send("keycombination KEYCODE_SHIFT_LEFT KEYCODE_DPAD_LEFT")
        send("keycombination KEYCODE_CTRL_LEFT KEYCODE_C")
        send("keyevent KEYCODE_MOVE_HOME")
        send("keycombination KEYCODE_CTRL_LEFT KEYCODE_V")
        expect("draft", "hNorth")
        send("keycombination KEYCODE_CTRL_LEFT KEYCODE_A")
        send("keyevent KEYCODE_DEL")
        expect("draft", "")
        print("ok   Field Notes selection, Cut, Copy and Paste on Android")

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
    parser.add_argument("--clipboard", action="store_true",
                        help="replace the test device clipboard and test shortcuts using input keycombination")
    parser.add_argument("--composition", action="store_true",
                        help="use a temporary Android instrumentation APK to verify composition pixels and saved bytes")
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
            exercise(device, args.clipboard)
            if args.composition:
                composition_test(device, tools, Path(work))


if __name__ == "__main__":
    main()
