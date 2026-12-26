# Building with reusable NIL packages

The same Matrix package can serve a desktop application, an Android app and
another framework. Give each reusable library its own repository and test
it through the same public imports an application uses. Keep application
state, screen composition and platform packaging in the consumer.

## Packages in use

| Package | Source | What it provides |
| --- | --- | --- |
| `nillayout` | [exec-nil-framework-layout](https://github.com/exec-software/exec-nil-framework-layout) | Rectangles, insets, rows, columns and hit testing without a window |
| `nildisplacer` | [exec-nil-framework-displacer](https://github.com/exec-software/exec-nil-framework-displacer) | Clay theme, checkboxes, buttons, single-line fields, editing toolbar, scrolling and focus traversal. Depends on `nillayout`. |
| `nilwebview` | [exec-nil-framework-webview](https://github.com/exec-software/exec-nil-framework-webview/pull/2) | Matrix browser API, currently in review. Requires a separate native provider. |

## GitHub as the source host

Each library lives in an ordinary Git repository. Its root
`nil.package.nildata` describes the package. For example, this is enough
to expose `src/nillayout/package.matrix` as `nillayout`.

```text
nildata 1
object
  schema is "nil.package.v1"
  name is "nillayout"
  license is "MIT"
  importPaths is an array
    item is "src"
  end array
end object
```

The [Daypack project](../examples/daypack/nil.project.nildata) names a
GitHub HTTPS URL and a full commit. A tag also works. On first build
`nilbuild` fetches the dependency graph, records commits and file digests
in `nil.lock.nildata`, and compiles the imported sources with the application.
Commit the lock and use `--locked` for reproducible builds. A cold cache
still needs access to the pinned commits. The optional `fetch` command fills
the cache without compiling. Neither a registry nor a release upload is
required. Native providers are built separately.

## Local development

For a new development project, `git` in a dependency can be a local Git path
relative to `nil.project.nildata`. A dependency declared inside another
package must use a URL, such as an absolute `file://` URL, for local Git.
Keep machine-specific paths out of shared manifests.

For existing GitHub pins, put the relevant checkouts beside the mobile
repository. Daypack and Field Notes each need `exec-nil-framework-displacer` and
`exec-nil-framework-layout`. From the mobile root, run

```sh
scripts/local-packages.py ./nilmobile run examples/daypack --target desktop --locked
scripts/local-packages.py sdk/nilbuild build --project examples/daypack/nil.project.nildata --locked --target all
```

Use `scripts/local-packages.py --root DIR` before the command if the
checkouts have a different parent. The launcher maps matching
`https://github.com/exec-software/exec-nil-framework-*.git` URLs to local
repositories for that command only. Git can use only its file transport,
including for indirect dependencies. Fetch messages still show the declared
URLs. A missing commit on a cache miss fails locally. The default cache is
`.deps/local-packages` unless `NIL_PACKAGE_CACHE` is set.

Both routes use committed snapshots. Uncommitted library edits are excluded.
To try a new revision before pushing, commit it locally and change the pin
in a development project. Run `nilbuild fetch` through the launcher to
refresh that project's lock. Keep unpublished pins local.

## Run Daypack

[Daypack](../examples/daypack/src/main.matrix) is a packing list. Tap a row
or click its label, or move focus with Tab or the arrow keys and toggle with
Space. It saves each change in the application's data directory and restores
the list at startup. Escape closes the desktop window.

Daypack calls `open-canvas` and reads the current logical width and height
after each `wait-frame`. A narrow window shows a single column. A wide panel
with room for two labels uses two columns, with an unpaired final row spanning
both. Each checkbox is clipped to its bounds. No animation timer is needed.
Run `scripts/update-sdk.sh` if your SDK predates this API. Lantern keeps
its fixed-size `open-game` canvas and continuous `next-frame` loop.

The press selects a row and captures the finger or mouse that pressed it.
Only a release from that pointer inside the same row toggles the checkbox.
Dragging to another row, losing focus or changing layout during the gesture
cancels the activation. The next tap starts a new gesture.

With the [SDK and target tools](../readme.md#build-and-run) installed, run
these commands from the mobile repository.

```sh
sdk/nilbuild fetch --project examples/daypack/nil.project.nildata --locked
./nilmobile run examples/daypack --target desktop --locked
./nilmobile run examples/daypack --target windows --locked
./nilmobile build examples/daypack --target android --locked --release
```

The [application manifest](../examples/daypack/nil.project.nildata) requests
only `nildisplacer`. Its [package manifest](https://github.com/exec-software/exec-nil-framework-displacer/blob/6c159ee23730f6b04efd4c565d351a5e90dc5601/nil.package.nildata)
requests `nillayout`. The [application lock](../examples/daypack/nil.lock.nildata)
records both exact commits and file digests. The same source uses both modules.

```matrix
read everything from nildisplacer
read everything from nillayout
```

Daypack owns the responsive layout, pointer capture and saved selections.
It sends a completed tap or Space press to the Displacer checkbox. The
control uses the same layout bounds for hit testing and drawing. WebView
is optional and absent from this dependency graph.

## Run Field Notes

[Field Notes](../examples/fieldnotes/src/main.matrix) is a single-screen
notebook written in Matrix. Its [lock](../examples/fieldnotes/nil.lock.nildata)
selects the [Displacer editing controls](https://github.com/exec-software/exec-nil-framework-displacer/pull/4)
and `nillayout`. Daypack keeps its earlier lock. Rebuild the pinned SDK with
`scripts/update-sdk.sh` to get the matching canvas input events.

```sh
./nilmobile run examples/fieldnotes --target desktop --locked
./nilmobile run examples/fieldnotes --target windows --locked
./nilmobile run examples/fieldnotes --target android --locked --device SERIAL
```

Replace `SERIAL` with an entry from `adb devices`. Prefix any command above
with `scripts/local-packages.py` to use [sibling checkouts](#local-development).

- Tap the field or press Tab to start. Save with Enter, the Save button or
  Done on the Android keyboard. The newest note appears first.
- Select a row to edit it. Save updates that note in place. Cancel or
  Escape restores the draft you had before opening the row.
- Drag the list or use the wheel, Page Up or Page Down. Tab and Shift+Tab
  cycle through enabled controls. The [viewport](https://github.com/exec-software/exec-nil-framework-displacer/blob/812b72441fcd5f676dc0413bce63d19fd7a59919/docs/viewport.md)
  scrolls to reveal a newly focused row.
- The [field](https://github.com/exec-software/exec-nil-framework-displacer/blob/812b72441fcd5f676dc0413bce63d19fd7a59919/docs/field.md)
  holds one line of up to 1,024 UTF-8 bytes. Left, Right, Backspace and
  Delete work one Unicode scalar at a time. A letter and a separate combining
  mark take two steps. Home and End move to the limits of the line.
- Drag to select text. Shift+click, Shift+Left, Shift+Right, Shift+Home
  and Shift+End extend the selection. Use Ctrl+A, Ctrl+X, Ctrl+C and
  Ctrl+V to select all, cut, copy and paste. These actions also appear
  below the list while the field has focus and the canvas has room for
  the toolbar (at least 400 logical units high and 176 across the bar).
- Only Paste reads the clipboard. Empty, multiline or oversized text
  leaves the selection intact. Cut removes text only after a successful
  copy. Input-method previews are underlined and stay out of the draft
  until committed. Long rows show an ellipsis. Open a row to edit the
  full line.

Field Notes writes numbered plain text files starting at `note-1.txt` in
`NIL_DATA_DIRECTORY`. It saves the new-note draft to `draft.txt` as you type.
Edits to existing rows stay in memory until you save. If the process stops
during an edit, reopening restores the last saved version and the separate
new-note draft. A Linux bundle run without the launcher stores files in
`software.exec.nilmobile.fieldnotes` under `XDG_DATA_HOME`, or under
`~/.local/share` when available, with the home directory as a fallback.

Saves publish a complete file atomically. They refuse to overwrite a newly
occupied note number. Field Notes also checks for external changes before
replacing a note or draft. Keep one editor open per notebook because an
external write can still land between that check and the replacement.
If a draft contains multiple lines or exceeds the byte limit, autosave
switches off and leaves the original file intact. Repair the draft and
reopen the notebook to enable autosave again. Keep numbered notes in
sequence since loading stops at the first missing number.

## Add a library

1. Identify an API that another application could import on its own. Use
   `exec-nil-framework-<name>` for the repository. Use a
   compact lowercase `nil<name>` for the package and top-level Matrix book.
   Keep `nil.std` for the SDK standard library.
2. Put a [nil.package.v1 manifest](https://github.com/exec-software/exec-nil-framework/blob/874621388dc3ea280c11245ae317490b0163c202/docs/tools/packages.md)
   at the repository root in `nil.package.nildata`. Expose `src` and put public
   declarations in `src/<package>/package.matrix`. Use HTTPS dependencies with
   full commit pins. A released tag can also be resolved and locked.
3. Test a separate consumer from a fresh cache without direct paths into the
   library. Run the same contract through the VM and native compiler. Resolve
   the local Git dependency from a real application and verify its lock.
   Review license notices for the application archives.
4. For a public repository, include a license, contribution and security
   guidance, funding link, path and history scans, required CI checks and
   protected `master`. Keep provider builds explicit. Fetching a package
   should never require executing a package install script.

When upgrading a dependency, change the manifest pin, run `nilbuild fetch`
in the project directory and review the lock diff. All dependents must agree
on one revision per package. Preserve package names and manifests when a
registry becomes available so existing applications can keep their imports.

## WebView on Linux

The tested [WebView package revision](https://github.com/exec-software/exec-nil-framework-webview/commit/915db2859f2d659c674cfd6bb3f4d5d7e2d52aa4)
includes the changes from [provider PR #1](https://github.com/exec-software/exec-nil-framework-webview/pull/1).
It is a review commit. Check the merged revision before adopting it for release.
Use the [provider build instructions](https://github.com/exec-software/exec-nil-framework-webview/blob/915db2859f2d659c674cfd6bb3f4d5d7e2d52aa4/README.md#build-and-try-the-example)
with GTK4 and WebKitGTK 6.0 development files. Set `NILWEBVIEW_PROVIDER` to the
absolute path of the trusted library.

Copy the example's `src` and `assets` directories into a new `message-console`
project. Use this `nil.project.nildata` so the compiler cannot fall back to
the example's relative path to the library.

```text
nildata 1
object
  schema is "nil.project.v1"
  name is "nilwebview-message-console"
  entry is "src/main.matrix"
  dependencies is an array
    item is an object
      name is "nilwebview"
      git is "https://github.com/exec-software/exec-nil-framework-webview.git"
      commit is "915db2859f2d659c674cfd6bb3f4d5d7e2d52aa4"
    end object
  end array
end object
```

```sh
sdk/nilbuild fetch --project message-console/nil.project.nildata
./nilmobile run message-console --target desktop --locked -- \
  --provider "$NILWEBVIEW_PROVIDER" --html assets/index.html
```

The source package supplies the browser API. The native provider and system
browser engine remain platform dependencies. There is no Android provider yet.
