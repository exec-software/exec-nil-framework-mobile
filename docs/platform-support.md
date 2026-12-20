# Platform support

A platform is listed as working only where it was run, with what was run.

| Platform | State | Evidence |
| --- | --- | --- |
| Linux x86_64 | Console examples run natively. The counter has not been exercised here | Ubuntu, 2026-12-19 |
| Android x86_64 | Console examples equal desktop output; interface checks below pass | Android 16 emulator, 2026-12-20 |
| Android arm64-v8a | Same results, **under the emulator's ARM translation** | Android 16 x86_64 emulator, 2026-12-20. Not yet run on a physical phone |
| iOS | Not supported | The compiler emits arm64 device and simulator objects; nothing has been linked or run |
| Windows, macOS | Not tested here | The NIL Framework supports both as development hosts |

The minimum Android version is 10 (API 29).

## Interface

`tests/test_ui.py` passes on both ABIs. It runs the framework's three desktop
interface tests, then drives the counter example with touch, typing, the back
gesture and its Close button. Rotation, activity destruction and return, dark
appearance and the on-screen keyboard were checked by hand on the emulator.
Screen readers, right-to-left layout, tablets and Android versions other than
16 have not been tested.

## Framework programs on Android

Sixty programs from the framework's tests and examples were run as command-line
binaries on the same emulator and compared with the desktop virtual machine.
One needed extra build inputs and did not compile in this harness. Of the other
59, the results were the same on both ABIs:

| Route | Identical | Different | Not built |
| --- | --- | --- | --- |
| Virtual machine | 58 | 1 | 0 |
| Native code | 51 | 1 | 7 |

- The difference is SQLite. The runtime loads a system SQLite library, and
  Android does not offer one to applications. It will need to be bundled.
- The seven use features the framework's native backend does not implement on
  any platform, such as function values, some nested collections and the clock.

This sample selects programs with recorded output. It is not the framework's
full test suite.

## Known gaps

- No graphics, raw touch, audio, sensors or permissions.
- Interface controls are those of `nil.std.ui`: labels, buttons, single-line
  entries, text areas, checkboxes, images, rows, columns, grids and scroll
  areas. No menus or dialogs. Every row of a long list is a real control, so
  lists of thousands of rows will be slow.
- Text areas, scroll areas and images come from a framework change that is not
  in a release yet; `patches/framework/` carries it.
- Programs poll for events, and keep polling in the background until Android
  suspends them.
- NIL 1.0.0 supports sockets and secure random bytes only in its virtual
  machine, so native Android applications do not have them yet.
- A program runs once per process. Android may end a process in the background;
  there is no lifecycle notification or saved state yet.
- When a program with windows ends on a runtime error, its message is only in
  the log (`adb logcat -s nilapp`). Programs without windows also show it.
- Release APKs are unsigned, and App Bundles are not produced.
