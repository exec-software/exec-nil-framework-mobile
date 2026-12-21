#!/usr/bin/env python3
"""Fetch both locked packages, then exercise Daypack on a private X server."""
import argparse
import os
from pathlib import Path
import select
import shutil
import subprocess
import tempfile
import time
import zipfile
from unittest.mock import patch

from test_ui import ROOT, nilmobile


def exercise(command, work, env):
    """Two launches check that a fresh process sees the previous selections."""
    saved = work / "daypack.txt"
    xdotool = shutil.which("xdotool")
    if not xdotool:
        raise RuntimeError("Daypack input tests require xdotool")

    def x(*args):
        timeout = 45 if args[0] == "search" else 10
        return subprocess.check_output([xdotool, *args], env=env, timeout=timeout, text=True).strip()

    def expect(state):
        end = time.monotonic() + 5
        while time.monotonic() < end:
            if saved.exists() and saved.read_text() == str(state):
                return
            time.sleep(0.05)
        actual = saved.read_text() if saved.exists() else "missing"
        raise AssertionError(f"expected saved selection {state}, got {actual}")

    def unchanged(state, action):
        # Wait for the input to be dispatched before asserting a negative.
        time.sleep(0.25)
        if saved.read_text() != str(state):
            raise AssertionError(f"{action} changed the selection to {saved.read_text()}")

    for first in (True, False):
        with subprocess.Popen(command, env=env, cwd=work) as app:
            try:
                window, = x("search", "--sync", "--onlyvisible", "--name", "^Daypack$").splitlines()
                x("windowfocus", "--sync", window)
                x("key", "space")
                if first:
                    expect(1)
                    x("key", "Tab", "space")
                    expect(3)
                    # A press captures the fourth row. Dragging into the
                    # fifth and releasing there must toggle neither row.
                    x("mousemove", "--window", window, "190", "370", "mousedown", "1")
                    unchanged(3, "press before release")
                    x("mousemove", "--window", window, "190", "447", "mouseup", "1")
                    unchanged(3, "drag to another row")

                    # X11's None focus target sends FocusOut without opening
                    # another window. Releasing after refocus must do nothing.
                    x("mousemove", "--window", window, "190", "370", "mousedown", "1")
                    x("windowfocus", "0")
                    time.sleep(0.15)
                    x("windowfocus", "--sync", window)
                    x("mouseup", "1")
                    unchanged(3, "focus loss during capture")

                    # The label of the fourth row, away from the checkbox mark.
                    x("mousemove", "--window", window, "190", "370", "click", "1")
                    expect(11)

                    # The fourth item moves to the right-hand column.
                    # A resize must cancel the gesture even if it ends
                    # over that item's new bounds.
                    x("mousedown", "1")
                    unchanged(11, "second press before release")
                    x("windowsize", "--sync", window, "760", "420")
                    time.sleep(0.6)
                    x("mousemove", "--window", window, "610", "220", "mouseup", "1")
                    unchanged(11, "resize during capture")

                    # These points lie beyond the old letterboxed canvas.
                    # The second item is now on the right of the first row.
                    x("mousemove", "--window", window, "610", "126", "click", "1")
                    expect(9)
                    x("mousemove", "--window", window, "610", "313", "click", "1")
                    expect(25)
                    # Return to one column on a phone-sized canvas.
                    x("windowsize", "--sync", window, "320", "480")
                    x("mousemove", "--window", window, "184", "246", "click", "1")
                    expect(29)
                else:
                    expect(28)
                x("key", "Escape")
                if app.wait(timeout=6):
                    raise AssertionError("Daypack exited with an error")
            finally:
                if app.poll() is None:
                    app.kill()
    saved.unlink()


def check(root, windows, android):
    project = root / "Daypack project"
    shutil.copytree(ROOT / "examples/daypack", project, ignore=shutil.ignore_patterns("build"))
    lock = project / "nil.lock.nildata"
    original = lock.read_bytes()
    env = dict(os.environ, NIL_PACKAGE_CACHE=str(root / "cache"), LIBGL_ALWAYS_SOFTWARE="1",
               NIL_DATA_DIRECTORY=str(root), ALSA_CONFIG_PATH=str(root / "no-sound.conf"))
    env.pop("WAYLAND_DISPLAY", None)
    sdk = Path(env.get("NIL_SDK", ROOT / "sdk")).resolve()
    env["NIL_SDK"] = str(sdk)

    def build(target, *flags):
        subprocess.run([ROOT / "nilmobile", "build", project, "--target", target, "--locked", *flags],
                       cwd=root, env=env, check=True, timeout=180)

    build("desktop")
    # Exercise the compiler's default embedded interpreter with the same
    # locked import graph. No loose NIL or SDK lives beside the executable.
    bundled = root / "standalone" / "daypack"
    with patch.dict(os.environ, env):
        nilmobile.Project(project, nilmobile.Toolchain(), locked=True).compile(output=bundled)
    build_dir = project / "build"
    program = build_dir / "desktop/daypack/daypack"
    windows_program = build_dir / "windows/daypack/daypack.exe"
    if windows:
        build("windows")
    if android:
        build("android", "--release")
        with zipfile.ZipFile(build_dir / "android/daypack-release-unsigned.apk") as apk:
            if apk.testzip() or "assets/package-licenses.txt" not in apk.namelist():
                raise AssertionError("bad APK or missing package notices")
            for abi, machine in (("arm64-v8a", 183), ("x86_64", 62)):
                with apk.open(f"lib/{abi}/libnilapp.so") as library:
                    header = library.read(20)
                    if header[:6] != b"\x7fELF\x02\x01" or int.from_bytes(header[18:20], "little") != machine:
                        raise AssertionError(f"wrong Android library for {abi}")
        print("ok   Daypack APK contains both ABIs and notices")
    if lock.read_bytes() != original:
        raise AssertionError("locked build changed the package lock")

    # Only send input on the Xvfb instance created here. Never use the host display.
    reading, writing = os.pipe()
    server = subprocess.Popen(["Xvfb", "-displayfd", str(writing), "-screen", "0", "1280x900x24",
                               "-nolisten", "tcp"], pass_fds=(writing,))
    os.close(writing)
    try:
        with os.fdopen(reading) as pipe:
            if not select.select([pipe], [], [], 10)[0]:
                raise TimeoutError("Xvfb did not provide a display number")
            env["DISPLAY"] = f":{int(pipe.readline())}"
        exercise([sdk / "nilinterpreter", "--no-ai", build_dir / "desktop/daypack.nil"], root, env)
        print("ok   Daypack interpreter keyboard, capture, resize and restart")
        # Copy only the executable. Neither the application nor a child can
        # discover NIL tools on PATH or use the build's SDK and cache settings.
        clean = root / "Standalone app"
        clean.mkdir()
        isolated = {key: env[key] for key in ("DISPLAY", "LIBGL_ALWAYS_SOFTWARE", "ALSA_CONFIG_PATH")}
        isolated.update(HOME=str(clean), PATH=str(clean))
        exercise([shutil.copy2(bundled, clean)], clean, isolated)
        print("ok   Daypack bundled keyboard, capture, resize and restart without an SDK on PATH")
        exercise([program], root, env)
        print("ok   Daypack Linux keyboard, capture, resize and restart")
        if windows:
            env.update(WINEPREFIX=str(root / "wine"), WINEDEBUG="-all", WINEDLLOVERRIDES="mscoree=;mshtml=",
                       NIL_DATA_DIRECTORY="Z:" + str(root).replace("/", "\\"))
            try:
                exercise(["wine", windows_program], root, env)
                print("ok   Daypack Windows keyboard, capture, resize and restart under Wine")
            finally:
                subprocess.run(["wineserver", "-k"], env=env, timeout=10, check=False)
                subprocess.run(["wineserver", "-w"], env=env, timeout=10, check=False)
    finally:
        server.terminate()
        server.wait(timeout=10)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--windows", action="store_true", help="also run in an isolated Wine prefix")
    parser.add_argument("--android", action="store_true", help="also verify the release APK without installing it")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="nil-daypack-") as folder:
        check(Path(folder), args.windows, args.android)
