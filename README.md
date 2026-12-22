# nil-mobile

Write an application in [Ny or Matrix](https://github.com/exec-software/exec-nil-framework)
once and run it on Linux, Windows and Android. iOS is planned as experimental.

[Architecture](docs/architecture.md) · [Platform support](docs/platform-support.md) · [Roadmap](docs/roadmap.md) ·
[Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)

[![Support us on Ko-fi](https://img.shields.io/badge/Support_us-Ko--fi-FF5E5B?logo=kofi&logoColor=white)](https://ko-fi.com/execsoftware)

## Status

Pre-alpha. One project builds to a native Linux executable, a Windows
executable and an Android APK holding native code for `arm64-v8a` and `x86_64`.
Programs that use the framework's `nil.std.ui` get each platform's native
controls, menus and dialogs: `examples/gallery` shows all of them,
`examples/notes` keeps its notes between runs, and `examples/counter` is the
framework's desktop example with its source unchanged. Programs without windows show their printed
output. Games use `nil.std.game` for drawing, input and sound, and run from one
source as well: `examples/lantern` is a small one. Gamepads and 3D are not
supported yet. See [platform support](docs/platform-support.md) for what has
been run and where.

## Build and run

You need the [framework's build dependencies](https://github.com/exec-software/exec-nil-framework/blob/v1.0.0/docs/getting-started/index.md),
an LLVM that includes the AArch64 backend, JDK 17 or later, and an Android SDK
with a platform, build-tools and an NDK. `ANDROID_HOME` defaults to
`~/Android/Sdk`. Windows programs need MinGW-w64, `g++-mingw-w64-x86-64` on
Debian and Ubuntu; install it before building the SDK.

```sh
scripts/update-sdk.sh     # build the pinned NIL revision into sdk/
./nilmobile doctor        # show the tools and device that will be used
./nilmobile run examples/hello-matrix --target desktop
./nilmobile run examples/notes --target windows     # under Wine
./nilmobile run examples/lantern --target android
```

The Android command needs a phone with USB debugging enabled, or an emulator.
`build` instead of `run` stops after writing the executable or APK. For a
program with windows it also writes an archive to hand out: a zip for Windows,
and for Linux a `.tar.gz` whose `install.sh` adds the program to the
applications menu.
`examples/hello-ny` is the same program in Ny.

For Linux and Windows runs, put application arguments after `--`. For
example, `./nilmobile run viewer --target desktop -- --html assets/index.html`
passes two arguments to the program. It runs from the directory containing
the executable and its packaged assets. Android launches an activity and
does not accept command-line arguments.

## A project

A project is an ordinary `nilbuild` project plus one file for mobile packaging:

```text
nil.project.nildata   name, entry point, import paths, analyzer policy
nil.mobile.nildata    application identifier, label, version and icon
src/                  Ny and Matrix sources
assets/               files the program reads, such as pictures
```

`icon` in `nil.mobile.nildata` names one square PNG of at least 256 pixels,
used on every platform. `iconBackground`, such as `"#22304A"`, is the color
behind it on Android, which crops icons to the device's own shape.

A program keeps its files in the directory named by the environment variable
`NIL_DATA_DIRECTORY`: `~/.local/share/IDENTIFIER` on Linux,
`%LOCALAPPDATA%\IDENTIFIER` on Windows, and private storage on Android. Save
when `is-suspend` reports that the window left the screen: Android may end a
program in the background without another event.

## Source packages

[Daypack](docs/packages.md#run-daypack) is a working example with a committed
lock. Its packing list uses a shared Displacer checkbox and Clay theme on the
NIL canvas. The list switches from one column to two when there is room.
It uses `open-canvas` for density-aware layout and `wait-frame` to sleep
between interactions. Press and release on the same row to check it, or
use Tab and Space. The same Matrix code handles every target.

[Field Notes](docs/packages.md#run-field-notes) is a notebook built with
Displacer. Type a note, press Enter or tap Save, then select a row to edit
it. Drag across text or hold Shift and use the arrow keys to select it.
Cut, copy and paste with the editing toolbar or keyboard shortcuts. On
Android, tap the field to open the system keyboard. Underlined text shows
what the keyboard is composing. Only committed text goes into the draft,
which survives a restart.

```sh
./nilmobile run examples/daypack --target desktop --locked
./nilmobile run examples/daypack --target android --locked --device SERIAL
./nilmobile run examples/fieldnotes --target desktop --locked
./nilmobile run examples/fieldnotes --target android --locked --device SERIAL
```

Replace `SERIAL` with the test phone or emulator from `adb devices`.
The [Android checks](CONTRIBUTING.md#android-package-and-touch-checks)
exercise the locked dependencies, touch input, keyboard and saved data.

GitHub hosts the source packages directly. To use sibling checkouts with
the same lock and no Git network access, see [local development](docs/packages.md#local-development).
The [package guide](docs/packages.md) also covers the manifest format,
dependency graph and Linux WebView setup.

Field Notes needs the pinned SDK's clipboard and text composition APIs. Run
`scripts/update-sdk.sh` if you built an earlier SDK. Git must be on your
`PATH`.

Add a `dependencies` array inside the project object in `nil.project.nildata`.
For example, a sibling Git repository named `greet` with a
[`nil.package.nildata` manifest](https://github.com/exec-software/exec-nil-framework/blob/874621388dc3ea280c11245ae317490b0163c202/docs/tools/packages.md)
and a `v1` tag can be imported with this entry.

```text
  dependencies is an array
    item is an object
      name is "greet"
      git is "../greet"
      tag is "v1"
    end object
  end array
```

Build once to generate `nil.lock.nildata` and commit it with the project.
Use `--locked` on subsequent builds or runs to refuse a missing or outdated
lock. The same lock works on every target.

```sh
./nilmobile build my-app --target desktop
./nilmobile run my-app --target desktop --locked
./nilmobile build my-app --target windows --locked
./nilmobile build my-app --target android --locked
```

To follow a moved tag deliberately, run
`sdk/nilbuild fetch --project my-app/nil.project.nildata --update` and review
the lock changes. Packages supply Ny and Matrix sources. Any native provider
still needs to be built and deployed for the target platform.

## Keeping the SDKs current

`scripts/update-sdk.sh --latest` moves the pins in `framework-revision.txt` and
`sqlite-release.txt` to the newest stable releases and builds them. A stable
release may predate features such as source packages in the pinned commit.
`--ref master` tries unreleased framework work without moving the pin. NIL releases are source releases, so
the script builds the SDK locally, together with an Android runtime per ABI.

Android tools are not pinned: `nilmobile` uses the newest platform,
build-tools and NDK installed. Update them with `sdkmanager --update`.

Everything this project needs from the framework is in the framework itself.
If a change is ever needed before a release has it, a patch in
`patches/framework/` is applied to the script's own clone, and skipped once a
release contains it.

## License

Original project materials use the [MIT License](LICENSE). The Android SDK,
NDK and LLVM retain their own licenses.

Every package `nilmobile` builds carries `THIRD-PARTY-NOTICES.txt`, with the
licenses of what is built into the program: the NIL Framework runtime, and for
games stb and the Noto Sans font.
