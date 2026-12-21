#!/usr/bin/env python3
"""Check nil.std.ui on one Android device.

Runs the framework's own desktop suite, then drives the counter and notes
examples with real touch and keyboard input. Needs an unlocked screen and takes it over for
about a minute. Device settings are not changed.
"""
import argparse
from contextlib import contextmanager
import importlib.machinery
import importlib.util
import json
import re
import shutil
import subprocess
import struct
import sys
import tempfile
import time
import xml.etree.ElementTree as ElementTree
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
loader = importlib.machinery.SourceFileLoader("nilmobile", str(ROOT / "nilmobile"))
nilmobile = importlib.util.module_from_spec(importlib.util.spec_from_loader("nilmobile", loader))
loader.exec_module(nilmobile)

SUITES = [ROOT / ".deps/framework/tests/ui" / name for name in ("gtk_desktop.matrix", "desktop_controls.matrix")]
ACTIVITY = "software.exec.nilmobile.HostActivity"


class Device:
    def __init__(self, tools, serial):
        self.adb = (tools.adb, "-s", serial)

    def shell(self, command):
        return nilmobile.run(*self.adb, "shell", command, capture=True)

    def install(self, package):
        nilmobile.run(*self.adb, "install", "--user", "current", "-r", package, capture=True)

    @contextmanager
    def temporary_install(self, package, identifier):
        """Never replace a user's app. Remove only a successful fresh install."""
        if self.shell(f"pm list packages -u {identifier}").strip():
            raise RuntimeError(f"need an unused test application ID ({identifier})")
        subprocess.run([*self.adb, "install", "-R", "--user", "current", package],
                       check=True, timeout=90)
        try:
            yield
        finally:
            subprocess.run([*self.adb, "uninstall", identifier], check=True, timeout=45)

    def log(self, since):
        text = nilmobile.run(*self.adb, "logcat", "-d", "-v", "raw", "-T", since, "-s", "nilapp",
                             "AndroidRuntime:E", capture=True)
        # The emulator's graphics library logs under the application's tag.
        return "\n".join(line for line in text.splitlines() if not line.startswith("s_gl"))

    def clock(self):
        return self.shell("date '+%m-%d %H:%M:%S.000'").strip()

    def start(self, identifier, *arguments):
        self.shell(f"am force-stop {identifier}")
        extra = f" --esa nil.arguments {','.join(arguments)}" if arguments else ""
        self.shell(f"am start -W -n {identifier}/{ACTIVITY}{extra}")

    def running(self, identifier):
        return bool(self.shell(f"pidof {identifier} || true").strip())

    def nodes(self, identifier):
        self.shell("uiautomator dump /sdcard/nil-mobile-ui.xml >/dev/null 2>&1; true")
        text = self.shell("cat /sdcard/nil-mobile-ui.xml; rm -f /sdcard/nil-mobile-ui.xml")
        tree = ElementTree.fromstring(text[text.index("<?xml"):].strip().encode())
        return [node for node in tree.iter("node") if node.get("package") == identifier]

    def screen(self, identifier):
        """Maps each control's text to its attributes."""
        return {node.get("text"): node for node in self.nodes(identifier) if node.get("text")}

    def hide_keyboard(self):
        """Back closes an on-screen keyboard, but the window if there is none."""
        if "mInputShown=true" in self.shell("dumpsys input_method"):
            self.shell("input keyevent KEYCODE_BACK; sleep 0.5")

    def tap(self, node):
        left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
        self.shell(f"input tap {(left + right) // 2} {(top + bottom) // 2}")


class Screen:
    """Unscaled RGBA pixels from the selected display."""

    def __init__(self, device):
        raw = subprocess.run([*device.adb, "exec-out", "screencap"],
                             capture_output=True, check=True, timeout=30).stdout
        self.width, self.height, fmt = struct.unpack_from("<III", raw)
        size = self.width * self.height * 4
        if fmt not in (1, 2) or size == 0 or len(raw) < size + 12:
            raise ValueError("expected an RGBA or RGBX Android screenshot")
        self.pixels = memoryview(raw)[-size:]

    def rgb(self, across, down):
        at = (down * self.width + across) * 4
        return tuple(self.pixels[at:at + 3])


class Canvas(Screen):
    """What is on the screen, read at positions of Lantern's 960 by 540 canvas."""

    def __init__(self, device):
        super().__init__(device)
        self.scale = self.height / 540

    def place(self, x, y):
        return round(self.width / 2 + (x - 480) * self.scale), round(y * self.scale)

    def color(self, x, y):
        return self.rgb(*self.place(x, y))

    def near(self, x, y, wanted):
        return all(abs(one - two) <= 6 for one, two in zip(self.color(x, y), wanted))

    def title(self):
        """The large name which is shown between games."""
        return sum(self.near(x, 190, (255, 214, 120)) for x in range(360, 600)) > 5


def wait(condition, seconds=15):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        try:
            value = condition()
        except (ValueError, ElementTree.ParseError):
            value = None # The screen changed during the dump.
        if value:
            return value
        time.sleep(0.2)
    return None


def suite_projects(tools, root):
    """One project for each of the framework's own interface suites, with its tests."""
    return [suite_project(tools, root / suite.stem, suite) for suite in SUITES]


def suite_project(tools, root, suite):
    (root / "src").mkdir(parents=True)
    shutil.copy(suite, root / "src" / "main.matrix")
    for name in ("nil.project.nildata", "nil.mobile.nildata"):
        config = (ROOT / "examples/hello-matrix" / name).read_text()
        (root / name).write_text(config.replace("hello-matrix", "ui-suite").replace("hellomatrix", "uisuite"))
    listed = nilmobile.run(tools.nil / "nilcompiler", "--test-list", "-I", tools.nil / "nilstd",
                           root / "src" / "main.matrix", capture=True)
    tests = [test for test in json.loads(listed)["tests"] if test["suite"].startswith(("nil.std.ui.gtk", "nil.std.ui.desktop"))]
    assert tests, "the framework suite has no tests"
    return nilmobile.Project(root, tools), tests


def framework_suite(tools, device, abis):
    failures = 0
    with tempfile.TemporaryDirectory(prefix="nil-mobile-ui-") as directory:
        identifier = "software.exec.nilmobile.uisuite"
        for project, tests in suite_projects(tools, Path(directory)):
            device.install(nilmobile.build_android(project, abis, False, ("--test",)))
            for test in tests:
                since = device.clock()
                device.start(identifier, test["id"])
                log = wait(lambda: (text := device.log(since)) and "[exited with" in text and text, 30) or device.log(since)
                passed = "[exited with 77]" in log  # niltest's code for a completed test
                failures += not passed
                print(f"{'ok  ' if passed else 'FAIL'} suite: {test['name']}" + ("" if passed else f"\n{log[-1500:]}"))
        nilmobile.run(*device.adb, "uninstall", identifier, capture=True)
    return failures


def counter(tools, device, abis):
    failures = 0
    project = nilmobile.Project(ROOT / "examples/counter", tools)
    identifier = tools.read(project.root / "nil.mobile.nildata")["identifier"]
    device.install(nilmobile.build_android(project, abis, False))

    def check(name, condition):
        nonlocal failures
        passed = bool(wait(condition))
        failures += not passed
        print(f"{'ok  ' if passed else 'FAIL'} counter: {name}")

    def shows(text):
        return lambda: text in device.screen(identifier)

    device.start(identifier)
    check("opens", shows("Hello, Matrix. Count: 0"))
    check("reset starts disabled", lambda: device.screen(identifier)["Reset"].get("enabled") == "false")
    device.tap(device.screen(identifier)["Add 1"])
    check("a tap counts", shows("Hello, Matrix. Count: 1"))
    device.tap(device.screen(identifier)["Count in steps of ten"])
    check("the checkbox renames the button", shows("Add 10"))
    device.tap(device.screen(identifier)["Add 10"])
    check("the new step applies", shows("Hello, Matrix. Count: 11"))
    device.tap(device.screen(identifier)["Matrix"])
    device.shell("input keyevent KEYCODE_MOVE_END; input text Ny")
    check("typing reaches the program", shows("Hello, MatrixNy. Count: 11"))
    device.shell("input keyevent KEYCODE_BACK")  # Closes the keyboard, if one opened.
    time.sleep(1)
    if device.running(identifier):
        device.shell("input keyevent KEYCODE_BACK")
    check("back closes the window and ends the program", lambda: not device.running(identifier))
    device.start(identifier)
    check("it starts again fresh", shows("Hello, Matrix. Count: 0"))
    device.tap(device.screen(identifier)["Close"])
    check("its own Close button ends it", lambda: not device.running(identifier))
    return failures


def notes(tools, device, abis):
    """Uses an identifier of its own, so it never touches notes someone has written."""
    with tempfile.TemporaryDirectory(prefix="nil-mobile-notes-") as directory:
        root = Path(directory) / "notes"
        shutil.copytree(ROOT / "examples/notes", root, ignore=shutil.ignore_patterns("build"))
        config = root / "nil.mobile.nildata"
        config.write_text(config.read_text().replace("nilmobile.notes", "nilmobile.notestest"))
        try:
            return notes_checks(tools, device, abis, nilmobile.Project(root, tools))
        finally:
            nilmobile.run(*device.adb, "uninstall", "software.exec.nilmobile.notestest", capture=True)


def notes_checks(tools, device, abis, project):
    failures = 0
    identifier = tools.read(project.root / "nil.mobile.nildata")["identifier"]
    device.install(nilmobile.build_android(project, abis, False))

    def check(name, condition):
        nonlocal failures
        passed = bool(wait(condition))
        failures += not passed
        print(f"{'ok  ' if passed else 'FAIL'} notes: {name}")

    def described(text):
        return [node for node in device.nodes(identifier) if node.get("content-desc") == text]

    def editor():
        found = wait(lambda: [node for node in device.nodes(identifier) if node.get("class") == "android.widget.EditText"])
        assert found, "the editor is not on the screen"
        return found[0]

    device.start(identifier)
    check("the packaged picture is shown", lambda: described("A notebook"))
    device.hide_keyboard()
    check("an empty draft cannot be saved", lambda: device.screen(identifier)["Save note"].get("enabled") == "false")
    # A screen dump takes seconds, and these controls do not move.
    draft, save = editor(), device.screen(identifier)["Save note"]
    for number in range(1, 11):  # Enough to scroll on a tall phone.
        device.tap(draft)
        device.shell(f"input text milk{number}; sleep 0.3; input keyevent KEYCODE_ENTER; sleep 0.3; input text bread")
        time.sleep(0.3)
        device.hide_keyboard()
        device.tap(save)
        time.sleep(0.5)
    check("the newest note is shown with both lines", lambda: "milk10\nbread" in device.screen(identifier))
    check("saving empties the editor", lambda: editor().get("text") == "")
    check("older notes have scrolled away", lambda: "Note 1" not in device.screen(identifier))
    device.hide_keyboard()
    area = next(node for node in device.nodes(identifier)
                if node.get("class") == "android.widget.ScrollView" and node.get("scrollable") == "true")
    left, top, right, bottom = map(int, re.findall(r"\d+", area.get("bounds")))
    middle = (left + right) // 2
    for _ in range(6):
        device.shell(f"input swipe {middle} {top + 20} {middle} {bottom - 20} 200")
    check("dragging the list returns to the first note", lambda: "Note 1" in device.screen(identifier))
    # Leaving the program lets it keep the draft, even if Android then ends it.
    device.tap(editor())
    device.shell("input text unfinished; sleep 0.3; input keyevent KEYCODE_HOME")
    # Android refuses while it still counts the program as recently used.
    check("Android ends it in the background",
          lambda: device.shell(f"am kill {identifier}") is not None and not device.running(identifier))
    device.shell(f"am start -W -n {identifier}/{ACTIVITY}")
    check("the draft returns after that", lambda: editor().get("text") == "unfinished")
    check("so do the notes", lambda: "Note 1" in device.screen(identifier))
    device.hide_keyboard()
    device.tap(device.screen(identifier)["Close"])
    check("its Close button ends it", lambda: not device.running(identifier))
    return failures


def gallery(tools, device, abis):
    return gallery_part(tools, device, abis)


def dialogs(tools, device, abis):
    return gallery_part(tools, device, abis, gallery_dialogs)


def files(tools, device, abis):
    return gallery_part(tools, device, abis, gallery_files)


def gallery_part(tools, device, abis, steps=None):
    failures = 0
    project = nilmobile.Project(ROOT / "examples/gallery", tools)
    identifier = tools.read(project.root / "nil.mobile.nildata")["identifier"]
    device.install(nilmobile.build_android(project, abis, False))

    def check(name, condition):
        nonlocal failures
        passed = bool(wait(condition))
        failures += not passed
        print(f"{'ok  ' if passed else 'FAIL'} gallery: {name}")

    def anywhere():
        """Menus, dialogs and the file picker are separate windows, some of other programs."""
        device.shell("uiautomator dump /sdcard/nil-mobile-ui.xml >/dev/null 2>&1; true")
        text = device.shell("cat /sdcard/nil-mobile-ui.xml; rm -f /sdcard/nil-mobile-ui.xml")
        found = {}
        for node in ElementTree.fromstring(text[text.index("<?xml"):].strip().encode()).iter("node"):
            for name in (node.get("text"), node.get("content-desc")):
                if name:
                    found.setdefault(name, node)
        return found

    def press(*names):
        for name in names:
            found = wait(lambda: [node for text, node in anywhere().items() if text.casefold() == name.casefold()])
            if not found:
                print(f"     gallery: nothing to press called {name}")
                return
            device.tap(found[0])
            time.sleep(0.4)

    def shows(text):
        return lambda: text in anywhere()

    device.start(identifier)
    check("opens", shows("Ready"))
    if steps:
        steps(device, identifier, check, press, shows)
        return failures
    start = anywhere()
    check("the password field hides its text",
          lambda: any(node.get("password") == "true" for node in device.nodes(identifier)))
    device.tap(start["Large"])
    check("a radio button reports", shows("Size: large"))
    check("and clears the other", lambda: anywhere()["Small"].get("checked") == "false")
    device.tap(start["Volume"])
    check("the slider reports", shows("Volume 10"))
    device.tap(start["Dublin"])
    check("the list reports", shows("Place 3"))
    press("Red", "Blue & white")
    check("the drop-down reports", shows("Colour 2"))
    press("More options", "Edit", "Controls enabled")
    check("a checkable menu item reports", shows("Controls enabled: no"))
    check("and disables the controls", lambda: anywhere()["Large"].get("enabled") == "false")
    device.shell("input keycombination KEYCODE_CTRL_LEFT KEYCODE_SHIFT_LEFT KEYCODE_C")
    check("a keyboard shortcut works", shows("Copied"))
    press("More options", "Edit", "Show clipboard")
    check("the clipboard returns the copied text", shows("Clipboard: Controls enabled: no"))
    return failures


def gallery_dialogs(device, identifier, check, press, shows):
    press("Reset…")
    check("a question appears", shows("The volume returns to zero."))
    press("Cancel")
    check("cancel declines", shows("Accepted: no"))
    press("Reset…", "OK")
    check("OK accepts", shows("Accepted: yes"))
    press("About")
    device.shell("input keyevent KEYCODE_BACK")
    check("Back dismisses a message", shows("Accepted: no"))
    press("More options", "File", "Quit")
    check("Quit ends it", lambda: not device.running(identifier))


def gallery_files(device, identifier, check, press, shows):
    device.shell("rm -f /sdcard/Download/status*.txt")
    press("More options", "File", "Save as…", "Save")
    check("a file is saved where the user chose", shows("Saved"))
    check("with the program's content", lambda: "Ready" in device.shell("cat /sdcard/Download/status.txt 2>/dev/null; true"))
    press("More options", "File", "Open text…", "status.txt")
    check("a chosen file can be read", shows("Read: Ready"))
    device.shell("rm -f /sdcard/Download/status*.txt")


def lantern(tools, device, abis):
    """The game example: drawing, touch, leaving and returning, and Back."""
    identifier, failures = "software.exec.nilmobile.lantern", 0
    floor, night = (24, 34, 60), (16, 22, 43)

    def check(name, condition):
        nonlocal failures
        passed = bool(wait(condition))
        failures += not passed
        print(("ok   " if passed else "FAIL ") + "lantern: " + name)

    def drag(start, end):
        canvas = Canvas(device)
        (x1, y1), (x2, y2) = canvas.place(start, 250), canvas.place(end, 250)
        device.shell(f"input swipe {x1} {y1} {x2} {y2} 1200")

    def glows_at(x):
        return lambda: not Canvas(device).near(x, 388, night) and Canvas(device).near(960 - x, 388, night)

    device.install(nilmobile.build_android(nilmobile.Project(ROOT / "examples/lantern", tools), abis, False))
    since = device.clock()
    device.start(identifier)
    time.sleep(2)
    # Android explains full screen once per device, over the game.
    device.shell("uiautomator dump /sdcard/nil-mobile-ui.xml >/dev/null 2>&1; true")
    hint = re.search(r'text="Got it"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', device.shell("cat /sdcard/nil-mobile-ui.xml; rm -f /sdcard/nil-mobile-ui.xml"))
    if hint:
        left, top, right, bottom = map(int, hint.groups())
        device.shell(f"input tap {(left + right) // 2} {(top + bottom) // 2}; sleep 1")
    check("opens sideways", lambda: Canvas(device).width > Canvas(device).height)
    check("draws its canvas in the middle", lambda: Canvas(device).near(8, 525, floor) and Canvas(device).near(952, 525, floor))
    check("draws text", lambda: Canvas(device).title())
    drag(480, 200)
    check("a touch starts it", lambda: not Canvas(device).title())
    check("the lantern follows a finger", glows_at(200))
    before = device.shell(f"pidof {identifier}")
    device.shell("input keyevent KEYCODE_HOME; sleep 2")
    device.shell(f"am start -W -n {identifier}/{ACTIVITY}")
    check("it continues after leaving the screen", lambda: glows_at(200)() and not Canvas(device).title())
    check("in the same process", lambda: device.shell(f"pidof {identifier}") == before)
    device.shell("input keyevent KEYCODE_BACK")
    check("Back ends it", lambda: not device.running(identifier))
    log = device.log(since)
    check("without an error", lambda: "[exited with 0]" in log and "FATAL" not in log)
    return failures


PARTS = {"suite": framework_suite, "counter": counter, "notes": notes, "gallery": gallery, "dialogs": dialogs, "files": files,
         "lantern": lantern}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--device", required=True)
    parser.add_argument("--abi", action="append", choices=sorted(nilmobile.TRIPLES))
    parser.add_argument("--part", action="append", choices=PARTS, help="run only this part; may be repeated")
    args = parser.parse_args()
    tools = nilmobile.Toolchain()
    tools.android()
    device = Device(tools, nilmobile.pick_device(tools, args.device))
    abis = args.abi or list(nilmobile.TRIPLES)
    return 1 if sum(PARTS[part](tools, device, abis) for part in args.part or PARTS) else 0


if __name__ == "__main__":
    sys.exit(main())
