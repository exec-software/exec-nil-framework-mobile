# nil-mobile

Build a native Linux application, a Windows executable, or an Android APK
from the same [Ny or Matrix](https://github.com/exec-software/exec-nil-framework)
project. The `nilmobile` command compiles the program, bundles its assets and
runtime notices, and can launch it on the desktop or an Android device.

Use `nil.std.ui` for platform controls, menus, and dialogs. Use `nil.std.game`
for a custom canvas with drawing, sound, and pointer input. Console programs
can also display their output on Android.

[Support Execute Software on Ko-fi](https://ko-fi.com/execsoftware)

## Build and run

Start on Linux with Git, Bash, Python 3, and the
[NIL build dependencies](https://github.com/exec-software/exec-nil-framework/blob/7fe6044365561f1146af851e85b0020374c4dd31/docs/getting-started/index.md#prerequisites),
including LLVM for native code generation. The host-only build skips the
Android and Windows toolchains.

```sh
scripts/update-sdk.sh --host-only
./nilmobile run examples/hello-matrix --target desktop
```

The [Matrix example](examples/hello-matrix/src/main.matrix) prints the
following output. [The Ny version](examples/hello-ny/src/main.ny) uses
the same project layout.

```text
Hello from Matrix
3² + 4² = 25
```

The build script checks out the [pinned framework revision](framework-revision.txt)
under `.deps/` and builds the SDK in `sdk/`. To use a compatible existing
installation, set `NIL_SDK` to its root directory.

## Build for Android and Windows

For the full SDK build, install curl, JDK 17 or newer, LLVM with the AArch64 backend,
and an Android SDK with a platform, platform-tools, build-tools, and an NDK.
Set `ANDROID_HOME` if the SDK is outside `~/Android/Sdk`. To include Windows,
install MinGW-w64 before building the SDK. On Debian and Ubuntu the package
is `g++-mingw-w64-x86-64`.

```sh
scripts/update-sdk.sh
./nilmobile doctor
./nilmobile build examples/notes --target android
./nilmobile build examples/notes --target windows
```

Use `build` to produce the executable or APK without launching it. The command
prints the output path. Windowed desktop applications also get a Windows ZIP
or a Linux `.tar.gz` with a desktop menu installer.

To run on Android, connect a test phone with USB debugging enabled or start
an emulator. Replace `SERIAL` with its identifier from `adb devices`.
The Android command installs and starts the debug app. Running the Windows
target on Linux requires Wine.

```sh
./nilmobile run examples/lantern --target android --device SERIAL
./nilmobile run examples/notes --target windows
```

For Linux and Windows, pass program arguments after `--`. The program starts
in the directory containing the executable and its packaged assets. Android
starts an activity and does not accept command-line arguments.

## Explore the examples

| Example | What to try |
| --- | --- |
| [Gallery](examples/gallery) | Explore platform controls, dialogs, and menus. |
| [Notes](examples/notes) | Save a note and open it after a restart. |
| [Daypack](docs/packages.md#run-daypack) | Toggle a packing list by touch or keyboard. Resize the window to switch between one and two columns. |
| [Field Notes](docs/packages.md#run-field-notes) | Edit and select text, use the touch toolbar, and restore a draft. On Android, the field shows input-method composition. |
| [Lantern](examples/lantern) | Try a 2D game with sound and pointer input. |

## Source packages

Daypack and Field Notes both use [Displacer controls](https://github.com/exec-software/exec-nil-framework-displacer)
and include dependency locks. Run either with Git on your `PATH` and the
pinned SDK. Field Notes uses its clipboard and text composition APIs.

```sh
./nilmobile run examples/daypack --target desktop --locked
./nilmobile run examples/fieldnotes --target desktop --locked
./nilmobile run examples/fieldnotes --target android --locked --device SERIAL
```

For your own application, keep the entry point, imports, and dependencies
in `nil.project.nildata`. Add `nil.mobile.nildata` for the application ID,
display name, version, and icon. Keep source in `src/` and bundled files in
`assets/`. The optional icon must be a square, non-interlaced, 8-bit RGB or
RGBA PNG from 256 to 2048 pixels per side.
Set `iconBackground` for the area behind an Android adaptive icon.

Build once without `--locked` to generate `nil.lock.nildata` for dependencies.
Commit the lock and use `--locked` across targets. The
[package guide](docs/packages.md) covers manifest examples, local checkouts,
and deploying native providers separately.

Store user files under `NIL_DATA_DIRECTORY`. Save when `is-suspend` signals
that the window has left the screen. Android can end a background program
without sending another event.

## Platform support and tests

This is a pre-alpha toolchain. The [platform report](docs/platform-support.md)
records Linux x86-64 runs and Windows x86-64 runs under Wine. Native Windows
testing is still open. Android targets `arm64-v8a` and `x86_64` from Android 10
(API 29), with results from a phone and an emulator. There are no iOS or
macOS packaging targets. Gamepads and 3D rendering are outside the current API.

Run the CLI tests with Python 3. The package test also needs the host SDK.

```sh
python3 -B tests/test_nilmobile.py
python3 -B tests/test_packages.py
```

The [contributor guide](CONTRIBUTING.md) covers display, Wine, APK, and
device checks. For SDK maintenance, `scripts/update-sdk.sh --ref REF`
builds a specific revision without moving the pins. `--latest` updates both
the framework and SQLite pins to stable releases, which can predate features
used by the examples.

## License

Original project materials use the [MIT license](LICENSE). Packages include
`THIRD-PARTY-NOTICES.txt` for bundled components. The Android SDK, NDK, and
LLVM retain their own licenses.

[Architecture](docs/architecture.md) · [Roadmap](docs/roadmap.md) · [Contributors](contributors.md) · [Security](SECURITY.md)
