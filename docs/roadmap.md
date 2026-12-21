# Roadmap and where work stands

Last updated 2026-12-21. This note is the hand-off point between machines:
read it before continuing.

## Direction

nil-mobile is becoming a native application framework in the spirit of Qt: one
Ny or Matrix codebase, every platform, without the application caring about UI
details. That means more than wrapping each platform's own controls:

- `nil.std.ui` stays as the "native look" toolkit (GTK4, Win32, Android views).
- A second toolkit, drawn by NIL itself on the GPU canvas the games layer
  already provides, will carry the [Displacer](https://github.com/exec-software/exec-displacer)
  controls and themes, so applications look identical everywhere and can be
  themed. Web components in a webview were considered and rejected: the goal is
  a native framework.
- Libraries such as the webview are distributed as `nilbuild` packages.

## Order of work

1. **Packages in `nilbuild`** — in review. The [mobile preview](../README.md#source-packages-preview)
   builds projects with source dependencies on all three targets.
2. **An application canvas in the framework**: generalize the games layer into
   what a toolkit needs. Windows that redraw only when something changes, text
   input including the Android on-screen keyboard and input methods, cursors,
   clipboard and density scaling.
3. **Displacer for NIL**, written in Matrix on that canvas: theme tokens from
   Displacer's `spec/`, layout, the core widgets, then the rest of Displacer's
   porting matrix (`PORTING.md` in that repository). Only drawing primitives
   are native, so each widget exists once for every platform.

## Where things stand

### Framework: source packages (pull request #53, branch `source-packages`)

`nilbuild` resolves Ny and Matrix packages from git. A project lists
`dependencies` (name, git location, tag or commit), and the lock file
`nil.lock.nildata` records each commit and a digest of its files. The design is
NIL-0032; the guide is `docs/tools/packages.md` in the framework. The new
`nilbuild.package-contract` test passes, covering 28 cases. The full Linux
CTest passes apart from `nil.darwin-heap-accounting`, which also fails on
master. Check [the PR](https://github.com/exec-software/exec-nil-framework/pull/53)
for current CI and review status.

The mobile preview was tested with `58e1b41`. Previously `nilbuild check`
resolved package imports but `nilmobile` dropped them when it called the
compiler. It now uses the resolved project description for every target.
`tests/test_packages.py --windows --android` ran one Matrix project using
a Matrix package and a transitive Ny package on Linux and under Wine.
The same lock produced an unsigned Android APK with arm64-v8a and x86_64
libraries. The package test has not yet run on an Android device.

Next steps for packages:

- Once #53 has passed review and merged, move this repository's
  `framework-revision.txt` to the merge commit and retest the default SDK.
- Native artifacts. The proposal is prebuilt libraries attached to each GitHub
  release, with checksums in `nil.package.nildata`. Installing then never runs
  a package's build scripts and needs no compiler. This is not decided yet.

### Webview as the first package

- The message-console example builds from a local `nilwebview` package for
  the VM and natively. The Linux provider now runs the native example
  through `nilmobile run`, as described below.
- The webview repository has an open pull request #1, "Qualify native WebView
  providers and correct navigation and teardown", which passes real-browser
  checks on Linux, Windows and both macOS architectures in CI. It has not been
  merged; that is the owner's decision.
- After #1: add `nil.package.nildata` to the webview repository (schema
  `nil.package.v1`, name `nilwebview`, import path `src`, licence MIT), a
  README section on using it as a package, and a `v1` tag once the owner
  agrees.
- The webview has no Android provider. Its Windows provider needs MSVC and the
  WebView2 SDK, while this project's Windows builds use MinGW.

### Running the webview on Linux

The Linux provider from WebView PR #1 (`63d3e49`) passed the real browser
and synthetic checks with framework `58e1b41`. The message-console example
also built with `nilmobile` from a local Git package, with the example's
direct path to the WebView source removed. A real WebKitGTK window under
Xvfb passed the page script check, Unicode and empty messages, navigation
refusal and clean shutdown. GTK 4.14.5 and WebKitGTK 2.52.6 were used.
The local package manifest has not been published.

Build the separate provider with `-DNILWEBVIEW_BUILD_PROVIDER=ON` and the
`libgtk-4-dev` and `libwebkitgtk-6.0-dev` development files. For a project
with the example's assets, run
`./nilmobile run message-console --target desktop --locked -- --provider "$NILWEBVIEW_PROVIDER" --html assets/index.html`.
Set `NILWEBVIEW_PROVIDER` to the absolute path of the built provider.

### Platform parity (done)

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
3. **Theming:** none until the Displacer toolkit exists.
