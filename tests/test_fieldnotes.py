#!/usr/bin/env python3
"""Exercise locked Field Notes builds on a private software-rendered X server."""
import argparse
from contextlib import contextmanager
import os
from pathlib import Path
import select
import shutil
import subprocess
import tempfile
import time
from unittest.mock import patch

from test_ui import ROOT, nilmobile


def exercise(command, work, env, windows=False, bare=False):
    work.mkdir()
    cwd = work
    env = env.copy()
    if bare:
        for key in ("NIL_DATA_DIRECTORY", "NIL_SDK", "NIL_PACKAGE_CACHE"):
            env.pop(key, None)
        env["XDG_DATA_HOME"] = str(work)
        (cwd / "draft.txt").write_bytes(b"Unrelated file")
        work = work / "software.exec.nilmobile.fieldnotes"
    else:
        env["NIL_DATA_DIRECTORY"] = "Z:" + str(work).replace("/", "\\") if windows else str(work)
    xdotool = shutil.which("xdotool")
    if not xdotool:
        raise RuntimeError("Field Notes tests require xdotool")

    def x(*args):
        return subprocess.check_output([xdotool, *args], text=True, env=env,
                                       timeout=45 if args[0] == "search" else 10).strip()

    def key(*names):
        x("key", "--delay", "40", *names)

    def type_text(content):
        x("type", "--delay", "40", content)

    def click(window, across, down):
        x("mousemove", "--window", window, str(across), str(down), "click", "1")

    @contextmanager
    def launch():
        with subprocess.Popen(command, env=env, cwd=cwd) as app:
            try:
                window, = x("search", "--sync", "--onlyvisible", "--name", "^Field Notes$").splitlines()
                x("windowfocus", "--sync", window)
                yield window
                if app.poll() is not None:
                    raise AssertionError("Field Notes closed before Escape")
                key("Escape")
                if app.wait(timeout=10):
                    raise AssertionError("Field Notes exited with an error")
            finally:
                if app.poll() is None:
                    app.kill()

    notes = {}

    def expect(action):
        # Compare every file, including exact UTF-8 bytes and the absence of a
        # trailing newline. Updating an existing note must never append a copy.
        deadline = time.monotonic() + 5
        while True:
            actual = {p.name: p.read_bytes() for p in work.glob("note-*.txt")}
            if actual == notes:
                return
            if time.monotonic() >= deadline:
                raise AssertionError(f"{action}: expected {notes!r}, got {actual!r}")
            time.sleep(0.05)

    with launch() as window:
        click(window, 130, 118)
        type_text("cXfz!")
        key("Home", "Right", "Delete", "a", "End", "Left", "BackSpace")
        # Wine's X11 keyboard mapping cannot reliably type arbitrary Unicode.
        if windows:
            type_text("eZ")
        else:
            key("202", "203")  # é and 中 on the private test keymap
        key("BackSpace", "Return")
        notes["note-1.txt"] = ("cafe!" if windows else "café!").encode()
        expect("caret navigation and Enter")

        click(window, 130, 118)
        type_text("Second note")
        key("Tab", "space")
        notes["note-2.txt"] = b"Second note"
        expect("Tab then Space on Save")

        # Saving gives focus back to the field without another pointer press.
        type_text("Third note")
        click(window, 410, 118)
        notes["note-3.txt"] = b"Third note"
        expect("pointer activation of Save")
        click(window, 150, 215)
        key("End")
        type_text(" updated")
        key("Return")
        notes["note-3.txt"] += b" updated"
        expect("update latest row")
        click(window, 150, 215)
        key("End")
        type_text(" discard")
        key("Escape")
        time.sleep(0.2)
        expect("cancel edit")
        type_text("Draft")

    # Appending after reopening proves the editor restored the draft, even
    # if the file itself survived without being read. Clear it via the UI.
    draft = work / "draft.txt"
    if draft.read_bytes() != b"Draft":
        raise AssertionError("closing did not preserve the draft")
    with launch() as window:
        click(window, 130, 118)
        key("End")
        type_text("!")
    if draft.read_bytes() != b"Draft!":
        raise AssertionError("reopening did not restore the editable draft")
    with launch() as window:
        click(window, 130, 118)
        key("Home", *(["Delete"] * 6))
    if draft.exists() and draft.read_bytes():
        raise AssertionError("deleting the last draft character did not clear the saved draft")
    expect("draft edits left the saved notes alone")

    # Populate more rows than can fit. Restart separately for keyboard and
    # pointer input so neither path can rely on the other's scroll position.
    for index in range(4, 13):
        name = f"note-{index}.txt"
        notes[name] = f"Seed {index}".encode()
        (work / name).write_bytes(notes[name])
    with launch() as window:
        click(window, 130, 118)
        key("shift+Tab", "Return", "End")
        type_text(" keyboard")
        key("Return")
        notes["note-1.txt"] += b" keyboard"
        expect("reverse focus traversal to oldest row")

    with launch() as window:
        x("mousemove", "--window", window, "100", "220", "click", "--repeat", "24", "--delay", "25", "5")
        click(window, 150, 518)
        key("End")
        type_text(" wheel")
        key("Return")
        notes["note-1.txt"] += b" wheel"
        expect("wheel to oldest row")

    with launch() as window:
        x("mousemove", "--window", window, "150", "490", "mousedown", "1",
          "mousemove", "--window", window, "150", "220", "mouseup", "1")
        # If the drag opened a row, these keys would edit it.
        type_text("unexpected")
        key("Return")
        time.sleep(0.25)
        expect("drag across rows")

    # Replacing a row in another program must leave the newer text intact.
    with launch() as window:
        click(window, 150, 215)
        type_text(" edited")
        notes["note-12.txt"] = b"Newer copy"
        (work / "note-12.txt").write_bytes(notes["note-12.txt"])
        key("Return", "Escape")  # The conflict keeps the edit open until Escape.
    expect("conflicting edit")

    with launch() as window:
        click(window, 130, 118)
        type_text("Another draft")
        notes["note-13.txt"] = b"Another writer"
        (work / "note-13.txt").write_bytes(notes["note-13.txt"])
        key("Return")
        type_text("!")
    expect("conflicting new note")
    if draft.read_bytes() != b"Another draft!" or list(work.glob(".ny-write-*")):
        raise AssertionError("conflicting Save lost the draft or left staging files")

    for original in (b"two\nlines", b"x" * 1025):
        draft.write_bytes(original)
        with launch() as window:
            click(window, 130, 118)
            type_text("Temporary")
        if draft.read_bytes() != original:
            raise AssertionError("autosave replaced an unsupported draft")
    if bare and (cwd / "draft.txt").read_bytes() != b"Unrelated file":
        raise AssertionError("bare bundle wrote into the working directory")


def check(root, windows):
    project = shutil.copytree(ROOT / "examples/fieldnotes", root / "Field Notes project",
                              ignore=shutil.ignore_patterns("build"))
    lock = project / "nil.lock.nildata"
    saved = lock.read_bytes()
    sdk = Path(os.environ.get("NIL_SDK", ROOT / "sdk")).resolve()
    env = dict(os.environ, NIL_PACKAGE_CACHE=str(root / "cache"), NIL_SDK=str(sdk),
               LIBGL_ALWAYS_SOFTWARE="1", ALSA_CONFIG_PATH=str(root / "no-sound.conf"))
    env.pop("DISPLAY", None)
    env.pop("WAYLAND_DISPLAY", None)
    with patch.dict(os.environ, env, clear=True):
        consumer = nilmobile.Project(project, nilmobile.Toolchain(), locked=True)
        consumer.check()
        native = nilmobile.build_desktop(consumer)
        bundled = root / "Standalone" / "fieldnotes"
        consumer.compile(output=bundled)
        if windows:
            win = nilmobile.build_windows(consumer)
    if lock.read_bytes() != saved:
        raise AssertionError("locked build changed the package lock")

    # No host display or device receives input. Xvfb picks a free display.
    server = subprocess.Popen(["Xvfb", "-displayfd", "1", "-noreset", "-screen", "0", "1280x900x24",
                               "-nolisten", "tcp"], env=env, stdout=subprocess.PIPE)
    try:
        if not select.select([server.stdout], [], [], 10)[0]:
            raise TimeoutError("Xvfb did not provide a display number")
        env["DISPLAY"] = f":{int(server.stdout.readline())}"
        # xdotool type maps otherwise absent symbols temporarily. A renderer
        # can drain the queued events after that mapping has disappeared.
        subprocess.run(["xmodmap", "-e", "keycode 202 = eacute", "-e", "keycode 203 = U4E2D"],
                       env=env, timeout=10, check=True)
        loose = [sdk / "nilinterpreter", "--no-ai", consumer.build / "desktop/fieldnotes.nil"]
        for name, command in (("interpreter", loose), ("bundled", [bundled]), ("native", [native])):
            exercise(command, root / name, env, bare=name == "bundled")
            print(f"ok   Field Notes {name} editing, focus traversal, scrolling and restart")
        if windows:
            env.update(WINEPREFIX=str(root / "wine"), WINEDEBUG="-all", WINEDLLOVERRIDES="mscoree=;mshtml=")
            try:
                exercise(["wine", win], root / "windows", env, windows=True)
                print("ok   Field Notes Windows editing, focus traversal, scrolling and restart under Wine")
            finally:
                subprocess.run(["wineserver", "-k"], env=env, timeout=10, check=False)
                subprocess.run(["wineserver", "-w"], env=env, timeout=10, check=False)
    finally:
        server.terminate()
        server.wait(timeout=10)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--windows", action="store_true", help="also run in an isolated Wine prefix")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="nil-fieldnotes-") as folder:
        check(Path(folder), args.windows)
