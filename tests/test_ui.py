#!/usr/bin/env python3
"""Check nil.std.ui on one Android device.

Runs the framework's own desktop suite, then drives the counter example with
real touch and keyboard input. Needs an unlocked screen and takes it over for
about a minute. Device settings are not changed.
"""
import argparse
import importlib.machinery
import importlib.util
import json
import re
import shutil
import sys
import tempfile
import time
import xml.etree.ElementTree as ElementTree
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
loader = importlib.machinery.SourceFileLoader("nilmobile", str(ROOT / "nilmobile"))
nilmobile = importlib.util.module_from_spec(importlib.util.spec_from_loader("nilmobile", loader))
loader.exec_module(nilmobile)

SUITE = ROOT / ".deps/framework/tests/ui/gtk_desktop.matrix"
ACTIVITY = "software.exec.nilmobile.HostActivity"


class Device:
    def __init__(self, tools, serial):
        self.adb = (tools.adb, "-s", serial)

    def shell(self, command):
        return nilmobile.run(*self.adb, "shell", command, capture=True)

    def install(self, package):
        nilmobile.run(*self.adb, "install", "-r", package, capture=True)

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

    def screen(self, identifier):
        """Maps each control's text to its attributes."""
        self.shell("uiautomator dump /sdcard/nil-mobile-ui.xml >/dev/null 2>&1; true")
        text = self.shell("cat /sdcard/nil-mobile-ui.xml; rm -f /sdcard/nil-mobile-ui.xml")
        tree = ElementTree.fromstring(text[text.index("<?xml"):].strip().encode())
        return {node.get("text"): node for node in tree.iter("node")
                if node.get("package") == identifier and node.get("text")}

    def tap(self, node):
        left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
        self.shell(f"input tap {(left + right) // 2} {(top + bottom) // 2}")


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


def framework_suite(tools, device, abis):
    failures = 0
    with tempfile.TemporaryDirectory(prefix="nil-mobile-ui-") as directory:
        root = Path(directory)
        (root / "src").mkdir()
        shutil.copy(SUITE, root / "src" / "main.matrix")
        config = (ROOT / "examples/hello-matrix/nil.project.nildata").read_text()
        (root / "nil.project.nildata").write_text(config.replace("hello-matrix", "ui-suite"))
        mobile = (ROOT / "examples/hello-matrix/nil.mobile.nildata").read_text()
        (root / "nil.mobile.nildata").write_text(mobile.replace("hellomatrix", "uisuite"))
        listed = nilmobile.run(tools.nil / "nilcompiler", "--test-list", "-I", tools.nil / "nilstd",
                               root / "src" / "main.matrix", capture=True)
        tests = [test for test in json.loads(listed)["tests"] if test["suite"].startswith("nil.std.ui.gtk")]
        assert tests, "the framework suite has no tests"
        project = nilmobile.Project(root, tools)
        device.install(nilmobile.build_android(project, abis, False, ("--test",)))
        identifier = "software.exec.nilmobile.uisuite"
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


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--device", required=True)
    parser.add_argument("--abi", action="append", choices=sorted(nilmobile.TRIPLES))
    args = parser.parse_args()
    tools = nilmobile.Toolchain()
    tools.android()
    device = Device(tools, nilmobile.pick_device(tools, args.device))
    abis = args.abi or list(nilmobile.TRIPLES)
    return 1 if framework_suite(tools, device, abis) + counter(tools, device, abis) else 0


if __name__ == "__main__":
    sys.exit(main())
