# Architecture

## What runs on the device

Programs compile ahead of time. Nothing is interpreted on the phone by default.

```text
Ny / Matrix ── nilcompiler ──> NIL ─┬─ nilcompiler --native ─────────> desktop executable
                                    └─ nilassembler --target TRIPLE ─> object
                                         + host.cpp + libnil.a (NDK) ─> libnilapp.so ─> APK
```

The generated object defines C `main`. An Android library has no process
entry, so the build renames it to `nil_mobile_main` and `platform/android`
calls it from a JNI host on its own thread. Android keeps its main thread.

Ahead-of-time code is the default because iOS does not let ordinary
applications create executable code at run time, and one model for every
platform is easier to reason about. The NIL virtual machine also builds and
runs on Android. It can serve development later, such as replacing a program
without reinstalling it.

## What belongs where

| Change | Home |
| --- | --- |
| Code generation for another target | NIL Framework |
| Runtime behavior of the shared standard library | NIL Framework |
| Packaging, lifecycle, permissions, touch, sensors | this repository |

The first framework change is `nilassembler --target`, carried in
`patches/framework/`. The backend previously assumed the machine it ran on in
exactly one place.

## Packaging without Gradle

`nilmobile` calls `aapt2`, `javac`, `d8`, `zipalign` and `apksigner` directly.
The Android host is one small Java class with no library dependencies, so
Gradle would add a daemon, a plugin version to track and a network dependency
without doing work we need. Publishing to Google Play needs an App Bundle;
that step, or an exported Gradle project, is future work.

## Open decision: the interface layer

Two models are possible, and they serve different programs.

- **Platform controls.** Implement an Android provider for the framework's
  existing `nil.std.ui`, which already has GTK, Win32 and AppKit providers.
  Existing desktop programs would gain Android, with each platform's own look,
  text input and accessibility.
- **A drawn surface.** Provide a window, a GPU surface, touch and frame timing,
  and draw everything ourselves. Games need this. Applications would look the
  same everywhere, but text input and accessibility become our work.

The proposal is both, in that order, as separate modules: controls for
applications, a surface for games, and no attempt to build one from the other.

## iOS

`nilassembler --target arm64-apple-ios17.0` already emits valid objects.
Linking needs Apple's SDK, and therefore macOS. Hosted macOS runners can build
and run the iOS Simulator without our owning a device. The framework runtime
also needs an iOS build, because its Apple configuration currently assumes
AppKit. Until someone runs it on a physical device, iOS will be labeled
experimental.
