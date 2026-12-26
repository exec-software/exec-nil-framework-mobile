# Contributing to nil-mobile

Keep public behavior in Ny or Matrix where possible; native code implements
the platform boundary. Shared language, compiler and standard-library changes
belong in the NIL Framework.

Open a pull request against `master`. The `secrets` check must pass and all
review conversations must be resolved. New commits dismiss stale approvals.
Someone other than the person who pushed the latest changes must approve them.

Run the checks before submitting:

```sh
python3 -B tests/test_nilmobile.py
python3 -B tests/test_audit_paths.py
python3 -B scripts/audit-paths.py --root .
```

`tests/test_desktop.py` checks the Linux and Windows builds, the latter under
Wine. `--target` and `--part` select some of it.
With the [pinned SDK](readme.md#source-packages), run
`python3 -B tests/test_packages.py` to check a Matrix program that imports
a Matrix package and its Ny dependency. The test uses temporary local Git
repositories and a private cache. Add `--windows` to run the same program
under Wine, or `--android` to inspect both native libraries in a release APK.
The APK check does not install the app or require a device.

With [local package checkouts](docs/packages.md#local-development), run
`scripts/local-packages.py python3 -B tests/test_daypack.py --windows --android`.
Omit the launcher to fetch from GitHub. This test needs Xvfb, xdotool
and software OpenGL. The two optional flags add Wine and Android
build tools respectively. On private displays it checks loose NIL, the
bundled interpreter and native programs. The bundled check copies only
the executable into a fresh directory and runs it without the SDK, package
cache settings or any other programs on its search path. Cases cover click and keyboard
input, dragging out of a row, losing focus, resizing during capture,
switching between one and two columns, and restarting with saved selections.
It also inspects the unsigned APK without a device.

With the same desktop tools and `xmodmap`, run
`scripts/local-packages.py python3 -B tests/test_fieldnotes.py --windows`.
It checks the locked interpreter, bundled and native builds on private X
displays. Omit `--windows` to skip Wine. Tests compare note and draft files
after selection, keyboard and toolbar edits, focus changes, scrolling,
cancellation and restart. Add `--xsel` with `xsel` installed to test
external clipboard transfers and rejected pastes on the private display.
They also check that conflicting saves and unsupported drafts preserve
the original files. Linux uses fixed multibyte key mappings on a private
display. The Wine test types ASCII.

Run `python3 -B tests/test_wait_frame_windows.py` to check idle drawing,
repaints, resize during a press, minimize, restore and close under Wine.
It uses the framework probe from `scripts/update-sdk.sh`, the Windows SDK
runtime, MinGW-w64, Wine, Xvfb with `xvfb-run`, xauth, xdotool, GNU
`timeout` and software OpenGL. It creates its own temporary Wine prefix.

## Android package and touch checks

Choose an unlocked test phone or emulator from `adb devices`. These tests
use the selected screen, refuse to replace an installed test app and remove
their own debug app on completion. They leave display settings alone.

```sh
python3 -B tests/test_packages.py --android --device SERIAL
scripts/local-packages.py python3 -B tests/test_daypack_android.py --device SERIAL
scripts/local-packages.py python3 -B tests/test_fieldnotes_android.py --device SERIAL
```

The first test moves both Git repositories out of reach after the desktop
run. It checks the release APK and runs the debug build from the locked
cache, verifying the greeting and exit status. The second reads Daypack's
five portrait rows from the screen and compares them with the saved list.
It checks tapping, dragging between rows, Home and return, a forced stop,
relaunch and Back. Dismiss Android's first full-screen hint if it appears.

Run Field Notes in portrait with the on-screen keyboard available even
when a hardware keyboard is attached. On an x86_64 emulator you can add
`--abi x86_64` to build just that architecture. The test sends key events,
checks that Back hides the keyboard and a tap reopens it, then verifies
the saved notes and draft after a cold restart. To check the keyboard
itself, [run Field Notes](docs/packages.md#run-field-notes), tap the field,
type an accented word such as `café` with the on-screen keys and press Done.

On a disposable test emulator, run the extended editing checks with

```sh
scripts/local-packages.py python3 -B tests/test_fieldnotes_android.py --device SERIAL --abi x86_64 --clipboard --composition
```

`--clipboard` **replaces the test device's clipboard**. Use a disposable
device with clipboard sharing turned off. The test calls Android's
`input keycombination` command. The independent `--composition` option
installs a temporary instrumentation APK signed with the same debug key
as the app. It supplies composing text through the input connection,
checks the underline with PixelCopy, compares saved UTF-8 bytes and
removes the instrumentation package. It leaves the installed keyboard alone.

The launcher uses [local checkouts](docs/packages.md#local-development).
Omit it to fetch the locked packages from GitHub.

## Other Android checks

`tests/test_device.py --device SERIAL` builds, installs and runs the console examples
on a device or emulator and compares their output with the desktop build.
`tests/test_ui.py --device SERIAL` checks interface controls the same way. Say
which device, Android version and ABI you used. An emulator pass, or an ARM
build translated on an x86 emulator, is not evidence about a physical phone.

Do not commit credentials, signing keys, personal paths, SDKs or generated
binaries. The audit requires every tracked file to be readable text.

Report vulnerabilities through [SECURITY.md](SECURITY.md). Contributions use
the [MIT License](LICENSE).
