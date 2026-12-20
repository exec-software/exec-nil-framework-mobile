#!/usr/bin/env python3
"""Checks for nilmobile that need neither an SDK nor a device."""
import importlib.machinery
import importlib.util
import pathlib
import tempfile
import types
import unittest
import xml.etree.ElementTree as ElementTree
from unittest import mock

ROOT = pathlib.Path(__file__).resolve().parent.parent
loader = importlib.machinery.SourceFileLoader("nilmobile", str(ROOT / "nilmobile"))
nilmobile = importlib.util.module_from_spec(importlib.util.spec_from_loader("nilmobile", loader))
loader.exec_module(nilmobile)
NAME = "{http://schemas.android.com/apk/res/android}"


class Versions(unittest.TestCase):
    def test_newest_is_numeric_and_ignores_previews(self):
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            for name in ("android-9", "android-36.1", "android-36", "android-Baklava", "android-36-ext19"):
                (root / name).mkdir()
            self.assertEqual(nilmobile.newest(root, "android-*", "platform").name, "android-36.1")
            with self.assertRaises(nilmobile.Failure):
                nilmobile.newest(root / "android-9", "*", "NDK")


class Manifest(unittest.TestCase):
    def render(self, **changes):
        mobile = {"schema": "nil.mobile.v1", "identifier": "com.example.app",
                  "label": "App", "versionCode": 3, "versionName": "1.2", **changes}
        tools = types.SimpleNamespace(read=lambda path: mobile, min_api=29,
                                      platform=pathlib.Path("android-36.1"))
        return nilmobile.android_manifest(types.SimpleNamespace(root=pathlib.Path(".")), tools, False)

    def test_values_are_escaped(self):
        root = ElementTree.fromstring(self.render(label='A "quoted" <label> & more').split("\n", 1)[1])
        self.assertEqual(root.find("application").get(NAME + "label"), 'A "quoted" <label> & more')
        self.assertEqual(root.find("uses-sdk").get(NAME + "targetSdkVersion"), "36")
        self.assertEqual(root.find("application").get(NAME + "debuggable"), "false")

    def test_bad_manifests_are_refused(self):
        for changes in ({"identifier": "app"}, {"identifier": "com.Example.app"},
                        {"identifier": 'com.x"y'}, {"schema": "nil.mobile.v2"}):
            with self.subTest(changes), self.assertRaises(nilmobile.Failure):
                self.render(**changes)


class Windows(unittest.TestCase):
    def resources(self, **changes):
        mobile = {"label": "App", "versionName": "1.2", **changes}
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            (root / "nil.mobile.nildata").touch()
            tools = types.SimpleNamespace(read=lambda path: mobile)
            return nilmobile.windows_resources(types.SimpleNamespace(root=root, tools=tools, name="app"))

    def test_version_and_quoting(self):
        script = self.resources(label='A "b" \\ c', versionName="1.2.70000-beta")
        self.assertIn('VALUE "FileDescription", "A ""b"" \\\\ c"', script)
        self.assertIn("FILEVERSION 1,2,65535,0\n", script)

    def test_a_label_cannot_add_resources(self):
        with self.assertRaises(nilmobile.Failure):
            self.resources(label="App\n2 24 other.manifest")


class Devices(unittest.TestCase):
    def pick(self, listing, wanted=None):
        with mock.patch.object(nilmobile, "run", return_value="List of devices attached\n" + listing):
            return nilmobile.pick_device(types.SimpleNamespace(adb="adb"), wanted)

    def test_selection(self):
        self.assertEqual(self.pick("A\tdevice\nB\tunauthorized\n"), "A")
        self.assertEqual(self.pick("A\tdevice\nB\tdevice\n", "B"), "B")

    def test_refusals_explain_themselves(self):
        for listing, wanted, text in (("", None, "no device"), ("A\tunauthorized\n", None, "USB debugging prompt"),
                                      ("A\tdevice\nB\tdevice\n", None, "--device"), ("A\toffline\n", "A", "offline")):
            with self.subTest(listing), self.assertRaisesRegex(nilmobile.Failure, text):
                self.pick(listing, wanted)


if __name__ == "__main__":
    unittest.main()
