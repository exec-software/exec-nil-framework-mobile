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

1. **Packages in `nilbuild`** — in review.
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
master. When this was written, CI had passed on Linux and the VS Code
extension, and the macOS and one LLVM job were still running.

Next steps for packages:

- Merge #53 after CI. Then move this repository's `framework-revision.txt` to
  the merge commit.
- Native artifacts. The proposal is prebuilt libraries attached to each GitHub
  release, with checksums in `nil.package.nildata`. Installing then never runs
  a package's build scripts and needs no compiler. This is not decided yet.

### Webview as the first package

- Tested locally: with a `nil.package.nildata` added to
  `exec-nil-framework-webview` (on a throwaway local clone, not pushed), its
  message-console example builds through a `dependencies` entry for the VM and
  natively, and runs up to asking for the browser library.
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

The machine used so far now has `libgtk-4-dev` and `libwebkitgtk-6.0-dev`
(GTK 4.22.4, WebKitGTK 2.52.6). The next step there was to build the Linux
provider (`-DNILWEBVIEW_BUILD_PROVIDER=ON`) and run the message-console example
in a real window. On a new Ubuntu machine, install the same two packages first.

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
