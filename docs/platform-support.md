# Platform support

A platform is listed as working only where it was run, with what was run.

| Platform | State | Evidence |
| --- | --- | --- |
| Linux x86_64 | Console, interface and database programs run natively; checks below pass | Ubuntu, 2026-12-20 |
| Windows x86_64 | Same checks and results, **under Wine** | Cross-compiled on Linux, 2026-12-20. Not yet run on Windows |
| Android x86_64 | Console examples equal desktop output; interface checks below pass | Android 16 emulator, 2026-12-20 |
| Android arm64-v8a | Same results, **under the emulator's ARM translation** | Android 16 x86_64 emulator, 2026-12-20. Not yet run on a physical phone |
| iOS | Not supported | The compiler emits arm64 device and simulator objects; nothing has been linked or run |
| macOS | On hold | The NIL Framework supports it as a development host |

The minimum Android version is 10 (API 29).

## Interface

`tests/test_ui.py` passes on both ABIs. It runs the framework's three desktop
interface tests, then drives the counter example with touch, typing, the back
gesture and its Close button. Rotation, activity destruction and return, dark
appearance and the on-screen keyboard were checked by hand on the emulator.
Screen readers, right-to-left layout, tablets and Android versions other than
16 have not been tested.

## Linux and Windows

`tests/test_desktop.py` passes for both. It builds 190 programs from the
framework's tests whose output is recorded. On each platform 170 print exactly
that output, 14 use features the framework's native backend does not implement
anywhere, and 6 need other inputs to compile. Four more need arguments, a
database server or the strict analyzer, and are left out. The test also runs the
framework's interface tests and starts the notes example from an unrelated
directory.

The notes example was also driven with real key presses on both. Screen readers,
high-density screens and Windows on ARM have not been tested.

## Framework programs on Android

Sixty programs from the framework's tests and examples were run as command-line
binaries on the same emulator and compared with the desktop virtual machine.
One needed extra build inputs and did not compile in this harness. Of the other
59, the results were the same on both ABIs:

| Route | Identical | Different | Not built |
| --- | --- | --- | --- |
| Virtual machine | 58 | 1 | 0 |
| Native code | 51 | 1 | 7 |

- The difference was SQLite, which Android does not offer to applications.
  Applications now carry it, and `tests/test_device.py` checks it on both ABIs.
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
- Windows programs are not signed, so Windows may warn before running a
  downloaded one. Programs have no icon of their own on any platform.
- Release APKs are unsigned, and App Bundles are not produced.
