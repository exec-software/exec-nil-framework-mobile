#!/usr/bin/env python3
"""Check the Win32 wait-frame loop under Wine on a private Xvfb display."""
import os
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

from test_ui import ROOT, nilmobile

PROBE = ROOT / ".deps/framework/tests/game/wait_frame.matrix"


def build(root):
    for name in ("nil.project.nildata", "nil.mobile.nildata"):
        shutil.copy(ROOT / "examples/hello-matrix" / name, root)
    (root / "src").mkdir()
    shutil.copy(PROBE, root / "src/main.matrix")
    tools = nilmobile.Toolchain()
    program = nilmobile.build_windows(nilmobile.Project(root, tools, locked=True))
    subprocess.run([tools.mingw, "-std=c++17", "-static", "-s", ROOT / "tests/wait_frame_windows.cpp",
                    "-o", root / "control.exe", "-luser32"], check=True, timeout=60)
    return program


def drive(root):
    if (os.environ.get("WINEPREFIX") != str(root / "prefix") or
            os.environ.get("XAUTHORITY") != str(root / "Xauthority") or
            not os.environ.get("DISPLAY", "").startswith(":") or os.environ.get("WAYLAND_DISPLAY")):
        raise RuntimeError("Expected a private Wine prefix and Xvfb display")
    program = build(root)
    trace = root / "frames.log"

    def call(*args):
        return subprocess.check_output(args, stderr=errors, text=True, timeout=8).strip()

    def frames():
        return trace.read_text().splitlines()

    def expect(marker, start, timeout=5):
        end = time.monotonic() + timeout
        while app.poll() is None and time.monotonic() < end:
            if marker in frames()[start:]:
                return
            time.sleep(0.05)
        raise AssertionError(f"expected {marker}, saw {frames()[start:start+10]}, exit={app.poll()}")

    def idle():
        # Drain any extra paint messages, then require a full second of silence.
        time.sleep(0.25)
        start = len(frames())
        time.sleep(1)
        if app.poll() is not None or len(frames()) != start:
            raise AssertionError(f"expected idle, saw {frames()[start:start+10]}, exit={app.poll()}")
        return start

    with trace.open("wb") as output, (root / "wine.log").open("wb") as errors:
        app = subprocess.Popen(["wine", program], stdin=subprocess.DEVNULL, stdout=output, stderr=errors)
        try:
            expect("visible", 0, timeout=45)
            window, = call("xdotool", "search", "--onlyvisible", "--name", "^NIL wait-frame probe$").splitlines()
            pid = call("wine", "control.exe", "pid")
            call("xdotool", "windowfocus", "--sync", window)
            start = idle()
            call("xdotool", "keydown", "space")
            expect("key-down", start)
            start = len(frames())
            call("xdotool", "keyup", "space")
            expect("key-up", start)

            for command, marker in (("small", "visible"), ("paint", "visible"), ("down", "pointer-down"),
                                    ("large", "rescaled"), ("up", "pointer-up"), ("hide", "hidden"),
                                    ("restore", "resumed")):
                start = idle()
                call("wine", "control.exe", command, pid)
                expect(marker, start)
            start = idle()
            call("wine", "control.exe", "close", pid)
            if app.wait(timeout=8) != 0 or frames()[start:] != ["closed"]:
                raise AssertionError(f"unexpected close: {frames()[-10:]}, exit={app.returncode}")
            print("ok  Win32 wait-frame:", " ".join(frames()))
        finally:
            if app.poll() is None:
                app.kill()
                app.wait(timeout=5)


def main():
    if not PROBE.is_file():
        raise SystemExit(f"Missing {PROBE}. Run scripts/update-sdk.sh first.")
    with tempfile.TemporaryDirectory(prefix="nil-wait-windows-") as directory:
        root = Path(directory).resolve()
        auth = root / "Xauthority"
        auth.touch(mode=0o600)
        env = dict(os.environ, WINEPREFIX=str(root / "prefix"), WINEDEBUG="-all", WINEDLLOVERRIDES="mscoree=;mshtml=",
                   LIBGL_ALWAYS_SOFTWARE="1", ALSA_CONFIG_PATH=os.devnull)
        for key in ("DISPLAY", "WAYLAND_DISPLAY", "DBUS_SESSION_BUS_ADDRESS", "XAUTHORITY"):
            env.pop(key, None)
        try:
            # Put the deadline inside xvfb-run so it still cleans up a timed-out test.
            subprocess.run(["xvfb-run", "-a", "-f", auth, "-s", "-screen 0 1280x900x24",
                            "timeout", "-k", "5", "180", sys.executable, "-B", "-O", Path(__file__).resolve(),
                            "--drive"], cwd=root, env=env, check=True)
        except subprocess.CalledProcessError:
            if (root / "wine.log").exists():
                print((root / "wine.log").read_text(errors="replace")[-1200:], file=sys.stderr)
            raise
        finally:
            if (root / "prefix").is_dir():
                for option in ("-k", "-w"):
                    subprocess.run(["wineserver", option], env=env, timeout=10, check=False)


if __name__ == "__main__":
    if sys.argv[1:] == ["--drive"]:
        drive(Path.cwd())
    else:
        main()
