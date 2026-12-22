# Platform support

A platform is listed as working only where it was run, with what was run.

| Platform | State | Evidence |
| --- | --- | --- |
| Linux x86_64 | Console, interface, database and canvas programs | Ubuntu, 2026-12-20 and 2026-12-21 |
| Windows x86_64 | Console, interface, database and canvas programs **under Wine** | Cross-compiled on Linux, 2026-12-20 and 2026-12-21. Not yet run on Windows |
| Android x86_64 | Console, interface, locked packages, Daypack and Field Notes | Android 16 emulator, 2026-12-20 and 2026-12-21 |
| Android arm64-v8a | Console, native controls and Lantern on a physical phone | Samsung phone with Android 17, 2026-12-20. Also the Android 16 emulator's ARM translation |
| iOS | Not supported | The compiler emits arm64 device and simulator objects; nothing has been linked or run |
| macOS | On hold | The NIL Framework supports it as a development host |

The minimum Android version is 10 (API 29).

## Interface

`tests/test_ui.py` passes on both ABIs. It runs the framework's six desktop
interface tests, then drives the counter, notes and gallery examples with touch,
typing, the back gesture, keyboard shortcuts, menus, dialogs and the system's
file picker. It also has Android end the notes example in the background, and
checks that its draft and notes return. Rotation, activity destruction and return, dark
appearance and the on-screen keyboard were checked by hand on the emulator.
All parts also pass on the physical phone.
Screen readers, right-to-left layout, tablets and Android versions other than
16 and 17 have not been tested.

## Linux and Windows

`tests/test_desktop.py` passes for both. It builds 191 programs from the
framework's tests whose output is recorded. On each platform 173 print exactly
that output, 12 use features the framework's native backend does not implement
anywhere, and 6 need other inputs to compile. Four more need arguments, a
database server or the strict analyzer, and are left out. The test also runs the
framework's interface tests and starts the notes example from an unrelated
directory.

The framework's interface tests also pass on a real KDE Plasma Wayland desktop,
where GTK draws natively instead of through X11. The notes and gallery examples
were also driven with real key presses and clicks on both. Screen readers,
high-density screens and Windows on ARM have not been tested.

## Application canvas

[Daypack](packages.md#run-daypack) draws Displacer controls on the same
canvas as games. Its `wait-frame` loop wakes on input and repaint requests.
On Android, a changed surface wakes the renderer even if no touch arrives.
The adapter requests one automatic retry after losing its EGL context.
Further failures wait for input or another surface change.

The Daypack regression exercised loose NIL, a bundled executable, native
Linux and Windows under Wine with software rendering. It verified keyboard
and pointer input, capture cancellation, saved selections and restart.
It switches from 440 × 568 to 760 × 420 and back to a 320 × 480 layout.
An additional Linux run at 150% scaling checked logical hit testing before
and after a resize. The framework tests also change density while running.
The [Win32 test](../tests/test_wait_frame_windows.py) checks that an idle
window produces no frames and covers repaint, a resize during a press,
minimize, restore and close under Wine.

Both Android architectures built and passed APK inspection. On 2026-12-21,
the [Android regression](../tests/test_daypack_android.py) ran on an Android
16 x86_64 emulator with software rendering. It compared the visible rows
with the saved list after taps, a drag between rows, Home and return, a
forced stop and relaunch. Back closed the app. A separate check changed
density from 420 to 320 dpi and back while Daypack was running. The layout
changed and touches still reached the correct rows. The screen timed out
while idle and input worked after wake in the same process.

[Field Notes](packages.md#run-field-notes) ran on 2026-12-21 through the
Linux interpreter, a bundled executable, native Linux and Windows under
Wine. The [desktop test](../tests/test_fieldnotes.py) checked selection
with Shift and dragging, clipboard shortcuts and toolbar actions, saving
and cancelling edits, focus traversal, scrolling and restoring a draft.
Linux typed multibyte text. Wine used ASCII input. On a private X11 display
Field Notes exchanged UTF-8 text with `xsel` and preserved the selection
after missing, empty, multiline and oversized pastes.

On the Android 16 x86_64 emulator (API 36), tapping the Field Notes editor
opened the on-screen keyboard and resized the canvas. The keyboard entered
`café` with a long press, and Done saved a note. Back hid the keyboard and
another tap reopened it. Dragging to the oldest row, cancelling and then
saving an edit preserved the separate draft. The [device test](../tests/test_fieldnotes_android.py)
also checked a cold restart, a conflicting new note, selection and clipboard
commands. A separate [instrumentation test](../tests/FieldNotesComposition.java)
sent composing text directly to Android's input connection. It checked
the underline in a captured frame, verified that replacing and cancelling
the preview left the draft intact, and confirmed that committing `café`
and an emoji saved each exactly once. Live input-method testing in other
languages remains open. The Android runtime
uses an atomic no-replace rename here because hard links failed in the app's
data directory. See the [device checks](../CONTRIBUTING.md#android-package-and-touch-checks).

The [package test](../tests/test_packages.py) also ran a Matrix consumer
with a transitive Ny dependency on that emulator. It produced the expected
greeting and exited successfully with both Git repositories unavailable.
Physical Android hardware and actual EGL context loss remain unverified
for the responsive canvas.

## Games

`tests/test_desktop.py` runs the framework's game contract as a native program
on Linux and under Wine, where it prints the same lines as in the virtual
machine, and starts the Lantern example from an unrelated directory.
`tests/test_ui.py` plays Lantern on the Android emulator and the physical phone
and reads the screen: orientation, canvas, text, dragging, leaving and
returning, and Back. On the phone, 126 frames of its title screen were 8.3 ms
apart, the display's 120 Hz, and no sound dropouts were counted. Lantern was
also played with a mouse and keys on both desktops, with drawing in software.
On a KDE Plasma Wayland desktop with an AMD Radeon, games drew through the
card's own driver (radeonsi, by XWayland), the framework's 93 exact-color game
checks passed, and frames followed the display's 60 Hz; sound reaches PipeWire
through ALSA. Games have not been run on Windows itself, and nobody has
reported on the sound by ear.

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

- No sensors or permissions.
- Games have no gamepads, 3D, custom shaders or streamed music. Fixed game
  canvases scale to fit. Responsive canvases use the full available area.
- Screen reader support for individual Displacer controls and a separate
  caret within a composition preview remain open. The single-line field moves by Unicode
  scalar, so a visible character can take more than one keystroke to delete.
- Interface controls are those of `nil.std.ui`: labels, buttons, single-line
  and password entries, text areas, checkboxes, radio buttons, drop-downs,
  lists, sliders, progress bars, separators, images, rows, columns, grids and
  scroll areas, with menus, message and file dialogs, and the clipboard. No
  tabs, tables, nested menus, date pickers, horizontal scrolling or drawing.
- `framework-revision.txt` pins a development commit for the canvas API.
- Programs using `nil.std.ui` poll for events and keep polling in the
  background until Android suspends them.
- NIL 1.0.0 supports sockets and secure random bytes only in its virtual
  machine, so native Android applications do not have them yet.
- A program runs once per process. Android may end a process in the background.
  The program is told when its window leaves the screen, and has to save and
  restore its own state.
- On Linux, whether a program hears that its window is hidden depends on the
  desktop, and needs GTK 4.12.
- Android lets only the program in front read the clipboard.
- When a program with windows ends on a runtime error, its message is only in
  the log (`adb logcat -s nilapp`). Programs without windows also show it.
- Windows programs are not signed, so Windows may warn before running a
  downloaded one.
- Release APKs are unsigned, and App Bundles are not produced.
