# nil-mobile

Write an application in [Ny or Matrix](https://github.com/exec-software/exec-nil-framework)
once and run it on Linux, Windows and Android. iOS is planned as experimental.

[Architecture](docs/architecture.md) · [Platform support](docs/platform-support.md) ·
[Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)

[![Support us on Ko-fi](https://img.shields.io/badge/Support_us-Ko--fi-FF5E5B?logo=kofi&logoColor=white)](https://ko-fi.com/execsoftware)

## Status

Pre-alpha. One project builds to a native Linux executable, a Windows
executable and an Android APK holding native code for `arm64-v8a` and `x86_64`.
Programs that use the framework's `nil.std.ui` get native Android controls:
`examples/counter` and `examples/notes` are the framework's desktop examples
with their source unchanged. Programs without windows show their printed
output. **There is no graphics, touch drawing or audio API yet**, so games are
not possible. See [platform support](docs/platform-support.md) for what has
been run and where.

## Build and run

You need the [framework's build dependencies](https://github.com/exec-software/exec-nil-framework/blob/v1.0.0/docs/getting-started/index.md),
an LLVM that includes the AArch64 backend, JDK 17 or later, and an Android SDK
with a platform, build-tools and an NDK. `ANDROID_HOME` defaults to
`~/Android/Sdk`. Windows programs need MinGW-w64, `g++-mingw-w64-x86-64` on
Debian and Ubuntu; install it before building the SDK.

```sh
scripts/update-sdk.sh     # build the pinned NIL release into sdk/
./nilmobile doctor        # show the tools and device that will be used
./nilmobile run examples/hello-matrix --target desktop
./nilmobile run examples/notes --target windows     # under Wine
./nilmobile run examples/counter --target android
```

The Android command needs a phone with USB debugging enabled, or an emulator.
`build` instead of `run` stops after writing the executable or APK. For Windows
it also writes a zip to copy to another computer.
`examples/hello-ny` is the same program in Ny.

## A project

A project is an ordinary `nilbuild` project plus one file for mobile packaging:

```text
nil.project.nildata   name, entry point, import paths, analyzer policy
nil.mobile.nildata    application identifier, label and version
src/                  Ny and Matrix sources
```

## Keeping the SDKs current

`scripts/update-sdk.sh --latest` moves the pins in `framework-revision.txt` and
`sqlite-release.txt` to the newest stable releases and builds them. `--ref master` tries unreleased
framework work without moving the pin. NIL releases are source releases, so
the script builds the SDK locally, together with an Android runtime per ABI.

Android tools are not pinned: `nilmobile` uses the newest platform,
build-tools and NDK installed. Update them with `sdkmanager --update`.

`patches/framework/` holds changes the framework does not have yet. The script
applies them to its private clone and skips any that a release already contains.

## License

Original project materials use the [MIT License](LICENSE). The Android SDK,
NDK and LLVM retain their own licenses.
