#!/usr/bin/env python3
"""Check the Linux and Windows builds. Windows programs run under Wine.

Four parts: the framework's recorded programs, its interface tests, the packaged
notes example started from an unrelated directory, and games. Parts with windows use
a private display when Xvfb is installed; otherwise windows appear on yours.
"""
from __future__ import annotations

import argparse
import concurrent.futures
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

import test_ui
from test_ui import ROOT, nilmobile

FRAMEWORK = ROOT / ".deps" / "framework"
WINE = {"WINEDEBUG": "-all", "WINEDLLOVERRIDES": "mscoree=;mshtml="}
BUILD = {"desktop": nilmobile.build_desktop, "windows": nilmobile.build_windows}
# Features the framework's native backend does not implement on any platform.
UNBUILDABLE = ("anything-functions", "checked-hex-nul-runtime", "core-behavior-runtime", "core-convert-runtime",
               "datetime-runtime", "diagnostics-runtime", "gc-array-growth", "gc-runtime", "markup-matrix",
               "pointer-interior-gc", "system-runtime", "text-runtime")
# These need arguments, a database server or the strict analyzer.
NEEDS_SETUP = ("array-bounds-strict", "database-postgresql-runtime", "native-system-arguments-runtime",
               "system-arguments-runtime")


def execute(target, program, *arguments, cwd, timeout=60):
    """Return (exit code, stdout, stderr). Wine starts slowly while others start too."""
    command = [*(["wine"] if target == "windows" else []), str(program), *arguments]
    try:
        done = subprocess.run(command, cwd=cwd, env={**os.environ, **WINE}, stdin=subprocess.DEVNULL,
                              capture_output=True, timeout=timeout)
        return done.returncode, done.stdout, done.stderr.decode(errors="replace")
    except subprocess.TimeoutExpired:
        return "timeout", b"", ""


def programs(tools, target):
    sources = [source for record in sorted((FRAMEWORK / "tests").rglob("*.stdout"))
               for source in (record.with_suffix(".ny"), record.with_suffix(".matrix")) if source.is_file() and source.stem not in NEEDS_SETUP]
    assert sources, "no recorded programs; run scripts/update-sdk.sh"

    def one(source, root):
        directory = root / f"{source.parent.name}-{source.name}"
        directory.mkdir()
        nil = directory / "program.nil"
        compiled = subprocess.run([tools.nil / "nilcompiler", "--no-bundle", "-I", tools.nil / "nilstd/src",
                                   "-I", source.parent, source, "-o", nil], capture_output=True, text=True)
        if compiled.returncode:
            return "needs other inputs", ""
        project = nilmobile.Project.__new__(nilmobile.Project)
        project.root, project.tools, project.name, project.build = directory, tools, "program", directory / "build"
        project.compile = lambda *_, output: shutil.copy(nil, output)
        try:
            program = BUILD[target](project)
        except nilmobile.Failure as reason:
            known = any(source.stem.startswith(name) for name in UNBUILDABLE) or "handle layout" in str(reason)
            return ("not native anywhere" if known else "FAIL"), str(reason)[-300:]
        code, output, error = execute(target, program, cwd=directory)
        if output == source.with_suffix(".stdout").read_bytes():
            return "same", ""
        return "FAIL", f"exit {code}, {output[-120:]!r} {error[-200:]}"

    with tempfile.TemporaryDirectory(prefix="nil-mobile-programs-") as directory, \
            concurrent.futures.ThreadPoolExecutor(min(12, os.cpu_count() or 2)) as pool:
        results = list(pool.map(lambda source: one(source, Path(directory)), sources))
    for source, (outcome, detail) in zip(sources, results):
        if outcome == "FAIL":
            print(f"FAIL {target} {source.relative_to(FRAMEWORK)}: {detail}")
    outcomes = [outcome for outcome, _ in results]
    print(f"     {target} programs: " + ", ".join(f"{outcomes.count(name)} {name}" for name in sorted(set(outcomes))))
    return outcomes.count("FAIL")


def interface(tools, target):
    failures = 0
    with tempfile.TemporaryDirectory(prefix="nil-mobile-ui-") as directory:
        for project, tests in test_ui.suite_projects(tools, Path(directory)):
            program = BUILD[target](project, ("--test",))
            for test in tests:
                code, output, error = execute(target, program, test["id"], cwd=program.parent)
                passed = code == 77  # niltest's code for a completed test
                failures += not passed
                print(f"{'ok  ' if passed else 'FAIL'} {target} suite: {test['name']}"
                      + ("" if passed else f"\nexit {code} {output[-600:]!r} {error[-600:]}"))
    return failures


def games(tools, target):
    """The framework's game must print its recorded lines in the native build too."""
    sys.path.insert(0, str(FRAMEWORK / "tests/tools"))
    import game_display_contract as contract
    with tempfile.TemporaryDirectory(prefix="nil-mobile-game-") as directory:
        root = Path(directory)
        for name in ("nil.project.nildata", "nil.mobile.nildata"):
            shutil.copy(ROOT / "examples/hello-matrix" / name, root)
        (root / "src").mkdir()
        shutil.copy(FRAMEWORK / "tests/game/contract.matrix", root / "src/main.matrix")
        program = BUILD[target](nilmobile.Project(root, tools))
        (root / "picture.png").write_bytes(contract.png(4, 3))
        code, output, error = execute(target, program, cwd=root)
    passed = code == 0 and output.decode().replace("\r\n", "\n") == contract.EXPECTED
    print(f"{'ok  ' if passed else 'FAIL'} {target} games: the framework's game"
          + ("" if passed else f"\nexit {code} {output!r} {error[-600:]}"))
    return (not passed) + package(tools, target, "lantern")


def package(tools, target, example="notes"):
    """These examples end at once with an error when they cannot find their files."""
    program = BUILD[target](nilmobile.Project(ROOT / "examples" / example, tools))
    with tempfile.TemporaryDirectory(prefix="nil-mobile-elsewhere-") as elsewhere:
        os.environ["XDG_DATA_HOME"] = elsewhere  # Not the user's own notes.
        code, output, error = execute(target, program, cwd=elsewhere, timeout=10)
        if target == "desktop" and not (Path(elsewhere) / f"software.exec.nilmobile.{example}").is_dir():
            code, error = "no data directory", error
    passed = code == "timeout"
    print(f"{'ok  ' if passed else 'FAIL'} {target} {example}: finds its assets from another directory"
          + ("" if passed else f"\nexit {code} {output!r} {error[-600:]}"))
    return not passed


PARTS = {"programs": programs, "interface": interface, "package": package, "games": games}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--target", action="append", choices=BUILD)
    parser.add_argument("--part", action="append", choices=PARTS)
    args = parser.parse_args()
    tools = nilmobile.Toolchain()
    server = None
    if shutil.which("Xvfb"):
        reading, writing = os.pipe()
        server = subprocess.Popen(["Xvfb", "-displayfd", str(writing), "-screen", "0", "1280x900x24", "-nolisten", "tcp"],
                                  pass_fds=(writing,), stderr=subprocess.DEVNULL)
        os.close(writing)
        with os.fdopen(reading) as number:
            os.environ["DISPLAY"] = f":{number.readline().strip()}"
        os.environ["GDK_BACKEND"] = "x11"
        # Nothing reaches the desktop this runs on: no bus, portal or settings.
        os.environ.update(GSETTINGS_BACKEND="memory", GIO_USE_VFS="local", GTK_A11Y="none", GTK_USE_PORTAL="0",
                          DBUS_SESSION_BUS_ADDRESS="unix:path=/nonexistent")
        os.environ.pop("WAYLAND_DISPLAY", None)
    try:
        return 1 if sum(PARTS[part](tools, target) for target in args.target or BUILD
                        for part in args.part or PARTS) else 0
    finally:
        if server:
            server.terminate()
            server.wait()


if __name__ == "__main__":
    sys.exit(main())
