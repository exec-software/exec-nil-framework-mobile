# Architecture

## What runs on the device

Programs compile ahead of time. Nothing is interpreted on the phone by default.

```text
Ny / Matrix ── nilcompiler ──> NIL ─┬─ nilassembler ─────────────────> object
                                    │    + launch.cpp + libnil.a ────> Linux executable
                                    ├─ nilassembler --target TRIPLE ─> object
                                    │    + launch.cpp + libnil.a (MinGW-w64) ─> Windows executable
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

## Project resolution

`nilmobile` asks `nilbuild describe --format json` for the entry point,
output directory and ordered import paths. With source packages enabled,
these paths include dependencies of dependencies. Package downloads and
digest checks belong to `nilbuild`. The first resolution may create the lock
unless `--locked` was requested. Once packages are resolved, the analyzer
checks the project with the lock held fixed.

All three targets compile from the project directory with the same SDK and
import order as the analyzer. This matters because the compiler checks its
working directory first. Running the build from an unrelated directory must
never cause a module there to replace a checked package.

## What belongs where

| Change | Home |
| --- | --- |
| Code generation for another target | NIL Framework |
| Runtime behavior of the shared standard library | NIL Framework |
| Packaging, lifecycle, permissions, touch, sensors | this repository |

The first framework change was `nilassembler --target`. The backend had assumed
the machine it ran on in exactly one place. It, the controls added for parity,
and the games module are now part of the framework itself.

## Packaging without Gradle

`nilmobile` calls `aapt2`, `javac`, `d8`, `zipalign` and `apksigner` directly.
The Android host is a few small Java classes with no library dependencies, so
Gradle would add a daemon, a plugin version to track and a network dependency
without doing work we need. Publishing to Google Play needs an App Bundle;
that step, or an exported Gradle project, is future work.

## Desktop programs

Windows programs are cross-compiled on Linux with MinGW-w64, the way Android
programs are with the NDK. The C++ runtime is linked in, so a program is one
`.exe` plus its assets. The framework itself supports Windows through MSVC; the
MinGW runtime here is our own build of the same sources.

`platform/desktop/launch.cpp` runs before every desktop program's `main`:

- If an `assets` directory is beside the executable, that directory becomes the
  working directory. The program then finds its files however it was started.
- A Windows program that uses `nil.std.ui` has no console. Its output goes to
  the terminal it was started from. Without one, an error that ends the program
  appears in a message box.

- A program that reads `NIL_DATA_DIRECTORY` finds its own data directory there,
  created if necessary. The build enables this only for programs that mention
  the variable, so others leave nothing in the user's home.

`nilmobile` scales the project's icon itself, so it needs no image tools.

`platform/windows/app.manifest` selects the current Windows controls, UTF-8, and
Windows' own scaling on high-density screens.

## SQLite

Linux distributions provide SQLite. Windows and Android do not offer it to
applications, so `scripts/update-sdk.sh` builds the release pinned in
`sqlite-release.txt`, after checking its hash. Only a program that uses
`nil.std.db` carries it.

## Interface controls

`platform/android/native/ui_provider.cpp` implements the framework's private
`ui.v1` contract, as its GTK, Win32 and AppKit providers do. It is linked ahead
of `libnil.a` and defines every symbol of the archive's own provider, so the
linker never loads that one. No framework change is needed. If the contract
grows, the link fails with a duplicate or missing symbol instead of mixing two
providers.

- **Threads.** The program keeps its own thread. Each widget operation runs on
  Android's main thread while the program waits. Events queue until the program
  polls. The main thread never waits for the program.
- **Windows.** A window fills the screen; its requested size is ignored. The
  most recently shown window is on top. The back gesture sends
  `CloseRequested`, and the program decides what to do.
- **Layout.** Rows, columns and grids use the framework's shared algorithm.
  Two things differ from the desktop: content wider than the screen shrinks,
  widest part first, so that text wraps; and tall content scrolls. Sizes are
  density-independent units. Widgets nest at most 64 deep.
- **Scroll areas.** A window scrolls as a whole, and a scroll area inside it
  keeps a drag for itself only while it has something to scroll.
- **Menus.** The title bar's menu holds the program's menus. Shortcuts work with
  an attached keyboard.
- **Dialogs.** They belong to an activity, so open ones are kept and shown
  again when Android replaces it.
- **Chosen files.** Programs work with paths, but Android hands out documents.
  A document opened through the file picker is copied to a private file. A
  document chosen for saving gets a private file too, copied to the document
  each time the program has written and closed it, and once more before the
  program ends. These files are deleted at the next start.
- **Images.** The framework's shared code reads and bounds the file. Pictures
  over 4096 pixels on a side are decoded at a reduced size, because Android
  refuses to draw very large bitmaps; the reported size is the file's own.
- **Files.** A project's `assets` directory is packaged and copied to the
  program's working directory once per installed version, so
  `assets/picture.png` works on both platforms. Updating replaces these files.
- **Lifetime.** Views belong to the process, not the activity, so rotation and
  activity recreation keep the program's state. Light or dark appearance is
  therefore chosen at launch and kept until the program ends. `Suspended` and
  `Resumed` events follow the activity's `onStop` and `onStart`.

## Games and application canvases

Games use `nil.std.game`, a framework module of its own. Its shared C++ core
draws, loads pictures, sounds and fonts, mixes sound and reports errors, so
these are the same everywhere. A platform supplies a window, input, a sound
output and OpenGL (ES 3.0 here) through `game_platform.hpp`. The framework has
Linux and Windows; `platform/android/native/game_platform.cpp` and `Game.java`
add Android:

- **Surface.** A `SurfaceView` fills the area inside the display cutout with
  the system bars hidden. The initial size selects portrait or landscape.
  `open-game` scales a fixed canvas to fit with black margins. `open-canvas`
  uses all available space, dividing pixels by Android's display density.
  The adapter reports a new density even if the pixel dimensions stay fixed.
- **Threads.** The program draws on its own thread and waits for the display
  there. Android's main thread passes on input and surface changes.
- **Pointer input.** The adapter preserves touch IDs and press and release
  edges. It can discard excess motion while the program is busy. Focus loss,
  a cancelled touch or suspension abandons the current gesture. Daypack
  remembers which row and pointer began the press and checks both on release.
- **Ordered events.** Field Notes walks the [canvas input events](https://github.com/exec-software/exec-nil-framework/blob/7fe6044365561f1146af851e85b0020374c4dd31/docs/standard-library/game.md#text-navigation-and-scrolling)
  in arrival order. A tap can change focus before text arrives in the
  same frame. Modifier flags reflect Shift, Control and Alt when each event
  occurred. The app routes vertical wheel motion to
  the viewport under the pointer.
- **Text entry.** The Matrix field owns its line, selection and caret. A call to
  `set-text-input` enables the Android canvas's `InputConnection` on focus
  or a fresh tap, and disables it when focus leaves. Each `input-preedit`
  replaces the underlined preview. An empty preview clears it. When the
  keyboard commits text, `input-text` inserts it into the line. Tapping a new
  target or using a hardware key first finishes pending text. Done sends Enter.
  A physical keyboard uses its own layout and modifiers. On Android 11 and
  later, keyboard insets shrink the surface on the affected edge while
  cutout padding stays symmetric. Field Notes lays out the list again
  using the new canvas dimensions.
- **Clipboard.** Keyboard shortcuts and toolbar actions share a command
  handler. Only Paste requests clipboard text. The canvas limits transfers
  to 16 KiB of UTF-8. The Android provider requires a foreground window and
  reads text directly, without opening a URI. Cut deletes the selection
  only after the clipboard accepts it. An unavailable clipboard or a
  rejected paste leaves the line and selection intact.
- **Frame scheduling.** Games use `next-frame` for continuous animation.
  Daypack uses `wait-frame` to sleep between interactions. The Android
  adapter queues a repaint when the surface changes and lets the screen
  time out while the application waits. Continuous drawing requests that
  the display stay on.
- **Leaving.** When the surface goes away, the program gets one last frame in
  which to save, then sleeps, and sound stops. The same process continues when
  the player returns, with its pictures still loaded.
- **Back.** Android can consume Back to hide its keyboard. When Back reaches
  the application, it requests that the window close.
- **Sound.** AAudio plays what the shared mixer produces.

A program uses either `nil.std.ui` or `nil.std.game` for its window, not both.

## iOS

`nilassembler --target arm64-apple-ios17.0` already emits valid objects.
Linking needs Apple's SDK, and therefore macOS. Hosted macOS runners can build
and run the iOS Simulator without our owning a device. The framework runtime
also needs an iOS build, because its Apple configuration currently assumes
AppKit. Until someone runs it on a physical device, iOS will be labeled
experimental.
