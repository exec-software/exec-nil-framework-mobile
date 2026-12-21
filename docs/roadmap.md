# Roadmap and where work stands

Last updated 2026-12-21. This note is the hand-off point between machines:
read it before continuing.

## Direction

The goal is a Qt-style framework where one Ny or Matrix application runs on
each platform. A checkbox should have a single implementation and appearance
wherever the app runs. Keep `nil.std.ui` available for applications that want
platform controls. Build the shared Displacer controls directly on NIL's GPU
canvas. WebView remains a separate, optional browser surface.

## Package strategy

Develop reusable pieces in `exec-nil-framework-*` repositories with
consistent `nil<name>` imports, a root `nil.package.nildata` and consumer
tests. Use those packages in applications as the framework grows. Keep
platform adapters and application-specific behavior in their respective
projects. Use [local Git checkouts](packages.md#local-development) during
development. GitHub already hosts the existing source packages in the same
format. Defer release distribution, binary hosting and registry work.

## Order of work

1. **Source packages and a first control.** [Daypack](packages.md#run-daypack)
   uses `nildisplacer` and its transitive dependency `nillayout`. The shared
   checkbox and Clay theme draw on the shared `nil.std.game` canvas.
2. **Application canvas.** Daypack uses `open-canvas` and `wait-frame` for
   responsive bounds, display scaling and on-demand drawing. Nested clips
   keep each control inside its row. Ordered events carry pointer gestures,
   wheel motion, modifiers, keyboard previews and committed text. Apps can
   read or write plain text on explicit clipboard commands. Pointer cursors
   and per-control accessibility integration remain open.
3. **Displacer controls.** Daypack uses the shared checkbox. [Field Notes](packages.md#run-field-notes)
   uses buttons, scrolling, focus traversal, a single-line field with selection
   and composition previews, and a touch editing toolbar. Next steps include
   grapheme navigation and a caret within composing text. Check controls against the
   [design specifications](https://github.com/exec-software/exec-displacer/tree/master/spec)
   and [porting matrix](https://github.com/exec-software/exec-displacer/blob/master/PORTING.md).
4. **Styling extensions.** Keep theme roles independent from geometry and
   input. A future optional CSS-style package can translate supported rules
   into these values, so controls can be themed without a browser.

## Where things stand

### Framework source packages

`nilbuild` resolves Ny and Matrix packages from git. A project lists
`dependencies` (name, git location, tag or commit), and the lock file
`nil.lock.nildata` records each commit and a digest of its files. The design is
NIL-0032. The framework guide is `docs/tools/packages.md`.
[Framework PR #53](https://github.com/exec-software/exec-nil-framework/pull/53)
merged at `8746213`. The framework's `nilbuild.package-contract` covers 28
cases. This branch builds on [mobile PR #3](https://github.com/exec-software/exec-nil-framework-mobile/pull/3)
and pins `7fe6044` from [framework PR #56](https://github.com/exec-software/exec-nil-framework/pull/56),
including the ordered input from [PR #55](https://github.com/exec-software/exec-nil-framework/pull/55)
and the canvas from [PR #54](https://github.com/exec-software/exec-nil-framework/pull/54).
After review, move the pin to the merged revision and rebuild the SDK.

`nilmobile` uses the resolved project description for every target.
`tests/test_packages.py --windows --android` ran one Matrix project using
a Matrix package and a transitive Ny package on Linux and under Wine.
The same lock produced an unsigned Android APK with arm64-v8a and x86_64
libraries. With `--device SERIAL`, the debug build also ran on the Android 16
x86_64 emulator using only the locked cache. Both Git repositories had
already been moved out of reach.

The remaining design question is how to distribute native libraries. One
proposal is to attach prebuilt libraries to each GitHub release and include
checksums in `nil.package.nildata`. This would let applications install the
libraries without a compiler or running build scripts from a package.

### Packaged applications

Daypack resolved identical package trees from GitHub and from local sibling
checkouts using separate empty caches and the same committed lock. Both
routes built VM and native targets. [The regression test](../tests/test_daypack.py)
checks keyboard activation, drag and focus cancellation, resize during
capture, wide and narrow layouts, saved selections and restart
for loose NIL, bundled and native Linux builds and Windows under Wine.
It inspects an unsigned Android APK for both architectures. The
[Android test](../tests/test_daypack_android.py) passed taps, drag cancellation,
resume, process restart and Back on an Android 16 x86_64 emulator. Live
density changes and screen timeout followed by wake also passed there.
Physical Android hardware, native Windows and hardware graphics checks
remain open for this application.

Field Notes pins `812b724` from [Displacer PR #4](https://github.com/exec-software/exec-nil-framework-displacer/pull/4).
With an empty package cache, `nilbuild fetch --locked` retrieved Displacer
and its layout dependency from GitHub over HTTPS. A clean build for both
targets succeeded with Git transports disabled and left the lock unchanged.
The locked Displacer consumer passed 148 checks and rendering tests in the
interpreter and native Linux builds.

The [desktop test](../tests/test_fieldnotes.py) passed for loose NIL, the
bundled interpreter and native Linux, and for Windows under Wine. Android
16 x86_64 emulator checks covered the on-screen keyboard, canvas resize,
selection and clipboard commands. An [instrumentation test](../tests/FieldNotesComposition.java)
compared composition previews with the saved draft before and after commit.
See [platform support](platform-support.md#application-canvas).
After review, pin the merged Displacer revision in Field Notes, regenerate
its lock and repeat the [desktop and Android checks](../CONTRIBUTING.md).

### Displacer buttons

The [button guide](https://github.com/exec-software/exec-nil-framework-displacer/blob/634b50c9d7f3570333f8f2f2214f9f98dda96440/docs/button.md)
describes the six text variants, four sizes, focus ring, loading indicator
and release behavior. The locked package consumer and software-rendered
pixel tests passed in the interpreter and native Linux builds. The display
fixture also compiled for Windows and both Android architectures. An
isolated Daypack copy passed the same interaction checks with the new
package. Its committed lock still selects the original checkbox package.

Field Notes exercises Save and Cancel. Daypack can adopt the merged
Displacer revision separately after review.

### WebView

[Provider PR #1](https://github.com/exec-software/exec-nil-framework-webview/pull/1)
precedes [package PR #2](https://github.com/exec-software/exec-nil-framework-webview/pull/2).
The latter includes the former on its feature branch. Its `nilwebview` package
at `915db28` was fetched over HTTPS with framework `8746213`. An isolated copy
of the message console built for VM and native without direct source paths.
The [Linux run](packages.md#webview-on-linux) through `nilmobile` passed the
page script check, Unicode and empty messages, navigation refusal and clean
shutdown using WebKitGTK under Xvfb.

After review, validate the merged revision against a local consumer. Native
provider deployment is still separate. There is no Android provider. Windows
uses MSVC and WebView2 for the provider while mobile uses MinGW for the app.

### Platform coverage

Interfaces, games and packaging work on Linux, Windows and Android. See
[platform support](platform-support.md). Still open:

- Real Windows hardware; only Wine has been used so far.
- Desktop multi-touch.
- Gamepads, 3D, macOS and experimental iOS.

## Gaps that real applications will hit

These are listed roughly by importance:

1. **Native compilation:** the clock and dates, function values (callbacks)
   and some nested collections don't compile natively on any platform. On
   Android, sockets and secure random numbers are also missing natively.
2. **Controls:** missing controls include tabs, tables and trees, date pickers,
   spin boxes, toolbars, status bars, splitters, nested menus, horizontal
   scrolling, drawing inside a window, drag and drop, and notifications. Most
   are meant to come from the Displacer toolkit.
3. **Theming.** The checkbox supports custom color roles. Shared typography,
   additional palettes and stylesheet parsing are still open.
