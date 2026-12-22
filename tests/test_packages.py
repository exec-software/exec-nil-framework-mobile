#!/usr/bin/env python3
"""Exercise the source-package path with a package-aware NIL SDK and local git."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parent.parent
APP = "software.exec.nilmobile.packagetest"


def git(folder, *arguments):
    return subprocess.run(["git", "-c", "user.name=Example", "-c", "user.email=test@example.com",
                           "-c", "commit.gpgsign=false", "-c", "tag.gpgsign=false", *arguments],
                          cwd=folder, check=True, capture_output=True, text=True).stdout.strip()


def dependency(name, location):
    return f"""  dependencies is an array
    item is an object
      name is "{name}"
      git is "{location}"
      tag is "v1"
    end object
  end array
"""


def package(folder, name, source, body, dependencies=""):
    (folder / "lib").mkdir(parents=True)
    (folder / "lib" / source).write_text(body)
    (folder / "nil.package.nildata").write_text(f"""nildata 1
object
  schema is "nil.package.v1"
  name is "{name}"
  importPaths is an array
    item is "lib"
  end array
{dependencies}end object
""")
    git(folder, "init", "-q")
    git(folder, "add", "lib", "nil.package.nildata")
    git(folder, "commit", "-qm", "Local package")
    git(folder, "tag", "v1")
    return git(folder, "rev-parse", "HEAD")


def check_android(serial, apk):
    from test_ui import Device, nilmobile, wait

    tools = nilmobile.Toolchain()
    tools.android()
    device = Device(tools, nilmobile.pick_device(tools, serial))
    with device.temporary_install(apk, APP):
        device.start(APP)
        pid = device.shell(f"pidof {APP}").strip()
        if not pid.isdecimal():
            raise AssertionError("the package consumer did not start")

        def output():
            log = subprocess.check_output([*device.adb, "logcat", "-d", "-v", "raw",
                                           f"--pid={pid}", "-s", "nilapp"], text=True, timeout=20)
            if "[exited with " not in log:
                return None
            return [line for line in log.splitlines()
                    if line and not line.startswith(("---------", "s_gl"))]

        lines = wait(output)
        if lines != ["Hello, packages", "[exited with 0]"]:
            raise AssertionError(f"unexpected Android package output: {lines}")
        print("ok   Android ran the locked Matrix and Ny dependencies offline")


def exercise(root, windows, android, device=None):
    app, caller, cache = root / "app", root / "caller", root / "cache"
    app.mkdir()
    caller.mkdir()
    words = 'module words\n\npub fn noun() -> text\n    return "packages"\nend fn\n'
    first = package(root / "words", "words", "words.ny", words)
    second = package(root / "greet", "greet", "greet.matrix", """book greet
read everything from words

public greeting returns text begin paragraph
    give "Hello, " plus (noun with nothing)
end paragraph
""", dependency("words", (root / "words").as_uri()))
    # The compiler searches its working directory first. A caller's unrelated
    # module must never replace a dependency that passed project analysis.
    (caller / "words.ny").write_text(words.replace("packages", "wrong directory"))
    manifest = app / "nil.project.nildata"
    manifest.write_text('''nildata 1
object
  schema is "nil.project.v1"
  name is "consumer"
  entry is "main.matrix"
  outputDirectory is "app build"
''' + dependency("greet", "../greet") + "end object\n")
    (app / "nil.mobile.nildata").write_text(f'''nildata 1
object
  schema is "nil.mobile.v1"
  identifier is "{APP}"
  label is "Package test"
  versionCode is 1
  versionName is "0.1.0"
end object
''')
    (app / "main.matrix").write_text("""book consumer
read everything from greet
read arg_count, arg from nil.std.system

main returns override integer begin paragraph
    say greeting with nothing
    when (arg_count with nothing) equals 2 then
        say arg with 0
        say arg with 1
    end when
    give 0
end paragraph
""")
    environment = dict(os.environ, NIL_PACKAGE_CACHE=str(cache))
    if "NIL_SDK" in environment:
        environment["NIL_SDK"] = str(Path(environment["NIL_SDK"]).resolve())

    def mobile(command, *flags, target="desktop", error=None):
        result = subprocess.run([ROOT / "nilmobile", command, app, "--target", target, *flags],
                                cwd=caller, env=environment, capture_output=True, text=True, timeout=180)
        if error:
            assert result.returncode and error in result.stderr, result
        else:
            assert result.returncode == 0, result
        return result

    lock = app / "nil.lock.nildata"
    mobile("build", "--locked", error="does not lock greet")
    assert not lock.exists()
    first_run = mobile("run", "--", "--locked", "a b")
    assert first_run.stdout.endswith("Hello, packages\n--locked\na b\n"), first_run
    assert "fetching greet" in first_run.stderr and "fetching words" in first_run.stderr
    saved = lock.read_text()
    assert first in saved and second in saved and saved.count("sha256:") == 2
    # No repository is available on subsequent runs. All targets must use the
    # exact same cached packages, independent of their own output directories.
    (root / "greet").rename(root / "greet-away")
    (root / "words").rename(root / "words-away")
    assert mobile("run", "--locked").stdout.endswith("Hello, packages\n")
    print("ok   desktop package run, transitive import, lock reuse and argument forwarding")
    if windows:
        result = mobile("run", "--locked", "--", "--locked", "a b", target="windows")
        assert result.stdout.endswith("Hello, packages\n--locked\na b\n"), result
        print("ok   Windows package run under Wine")
    if android:
        mobile("build", "--release", "--locked", target="android")
        with zipfile.ZipFile(app / "app build/android/consumer-release-unsigned.apk") as apk:
            assert apk.testzip() is None
            for abi, machine in (("arm64-v8a", 183), ("x86_64", 62)):
                with apk.open(f"lib/{abi}/libnilapp.so") as library:
                    header = library.read(20)
                    assert header[:6] == b"\x7fELF\x02\x01" and int.from_bytes(header[18:20], "little") == machine
        print("ok   Android release APK has both native libraries")
    if device:
        built = mobile("build", "--locked", target="android")
        check_android(device, Path(built.stdout.splitlines()[-1]))
    # Project-local modules still take precedence over packages.
    (app / "words.ny").write_text(words.replace("packages", "project"))
    assert mobile("run", "--locked").stdout.endswith("Hello, project\n")
    (app / "words.ny").unlink()
    (cache / "git" / first / "lib/words.ny").write_text(words.replace("packages", "changed"))
    mobile("run", "--locked", error="does not match the digest")
    manifest.write_text(manifest.read_text().replace('"v1"', '"v2"'))
    mobile("build", "--locked", error="does not lock greet")
    assert lock.read_text() == saved
    print("ok   project precedence, modified cache refusal and stale lock refusal")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--windows", action="store_true", help="also run through Wine")
    parser.add_argument("--android", action="store_true", help="also check both ABIs in a release APK")
    parser.add_argument("--device", help="also run a separate debug app on this Android serial")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="nil mobile packages ") as folder:
        exercise(Path(folder), args.windows, args.android, args.device)
