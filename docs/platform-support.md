# Platform support

A platform is listed as working only where it was run, with what was run.

| Platform | State | Evidence |
| --- | --- | --- |
| Linux x86_64 | Both examples run natively | Ubuntu, 2026-12-19 |
| Android x86_64 | Both examples run from an installed APK; output equals desktop | Android 16 emulator, 2026-12-19 |
| Android arm64-v8a | Same result, **under the emulator's ARM translation** | Android 16 x86_64 emulator, 2026-12-19. Not yet run on a physical phone |
| iOS | Not supported | The compiler emits arm64 device and simulator objects; nothing has been linked or run |
| Windows, macOS | Not tested here | The NIL Framework supports both as development hosts |

The minimum Android version is 10 (API 29).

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

- No graphical interface, touch, graphics, audio, sensors or permissions.
- NIL 1.0.0 supports sockets and secure random bytes only in its virtual
  machine, so native Android applications do not have them yet.
- A program runs once per process. Android may end a process in the background;
  there is no lifecycle notification or saved state yet.
- If the runtime aborts on an unrecoverable error, its last message may not
  reach the console view before the process ends.
- Release APKs are unsigned, and App Bundles are not produced.
