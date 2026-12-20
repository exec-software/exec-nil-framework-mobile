#!/usr/bin/env bash
# Build the NIL SDK this project uses, from a published framework release.
#
#   update-sdk.sh              build the release pinned in framework-revision.txt
#   update-sdk.sh --latest     move both pins to the newest stable releases, then build
#   update-sdk.sh --ref REF    build a branch, tag or commit without moving the pin
#
# Options:
#   --framework-tests   also run the framework's own test suite (slower)
#   --host-only         skip the Android and Windows runtimes
#
# Environment:
#   NIL_FRAMEWORK_URL   framework repository
#   ANDROID_HOME        Android SDK (default: ~/Android/Sdk)
#
# The framework is cloned into .deps/, never taken from a sibling checkout, so
# work in progress there can neither be disturbed nor leak into this SDK.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
url="${NIL_FRAMEWORK_URL:-https://github.com/exec-software/exec-nil-framework.git}"
source_dir="$root/.deps/framework" build="$root/.deps/build"
latest=0 ref="" tests=OFF android=1 windows=1 abis=(arm64-v8a x86_64) api=29

say() { printf '==> %s\n' "$*"; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }
while [ $# -gt 0 ]; do
  case "$1" in
    --latest) latest=1 ;;
    --ref) [ $# -ge 2 ] || die "--ref needs a value"; ref="$2"; shift ;;
    --framework-tests) tests=ON ;;
    --host-only) android=0 windows=0 ;;
    -h|--help) sed -n '2,19p' "$0"; exit 0 ;;
    *) die "unknown option: $1" ;;
  esac
  shift
done
[ "$latest" = 0 ] || [ -z "$ref" ] || die "--latest and --ref cannot be combined"

if [ "$latest" = 1 ]; then
  ref="$(git ls-remote --tags --refs "$url" 'v*' | sed 's|.*refs/tags/||' \
    | grep -E '^v[0-9]+\.[0-9]+\.[0-9]+$' | sort -V | tail -1)"
  [ -n "$ref" ] || die "no stable framework release found"
fi
pinned="$(cat "$root/framework-revision.txt")"; ref="${ref:-$pinned}"

[ -d "$source_dir/.git" ] || git clone --quiet "$url" "$source_dir"
git -C "$source_dir" fetch --quiet --tags --prune origin
commit="$(git -C "$source_dir" rev-parse --verify --quiet "origin/$ref^{commit}" \
  || git -C "$source_dir" rev-parse --verify --quiet "$ref^{commit}")" || die "unknown framework ref: $ref"
say "Framework $ref (${commit:0:12})"
git -C "$source_dir" checkout --quiet --force --detach "$commit"

# Changes the framework does not have yet. Each one disappears from patches/
# once a release contains it.
for patch in "$root"/patches/framework/*.patch; do
  [ -e "$patch" ] || continue
  if git -C "$source_dir" apply --check --reverse "$patch" 2>/dev/null; then
    say "Already upstream: $(basename "$patch")"; continue
  fi
  git -C "$source_dir" apply --index "$patch" || die "$(basename "$patch") does not apply to $ref"
  git -C "$source_dir" -c user.name=nil-mobile -c user.email=nil-mobile@example.com \
    -c commit.gpgsign=false commit --quiet -m "nil-mobile: $(basename "$patch" .patch)"
  say "Applied $(basename "$patch")"
done

# SQLite for the platforms that do not offer it to applications. The second
# field of the pin is the SHA3-256 that sqlite.org publishes.
sqlite_pin="$(cat "$root/sqlite-release.txt")" sqlite="$root/.deps/sqlite"
if [ "$latest" = 1 ]; then
  sqlite_pin="$(curl -fsS https://www.sqlite.org/download.html \
    | sed -n 's|^PRODUCT,[0-9.]*,\([0-9]*/sqlite-amalgamation-[0-9]*\.zip\),[0-9]*,\([0-9a-f]\{64\}\).*|\1 \2|p' | head -1)"
  [ -n "$sqlite_pin" ] || die "no SQLite release found"
fi
if [ "$android$windows" != 00 ] && [ "$(cat "$sqlite/pin.txt" 2>/dev/null)" != "$sqlite_pin" ]; then
  rm -rf "$sqlite"; mkdir -p "$sqlite"
  curl -fsSo "$sqlite/source.zip" "https://www.sqlite.org/${sqlite_pin% *}"
  python3 -I - "$sqlite" "${sqlite_pin#* }" <<'PYTHON' || die "SQLite download is not the pinned release"
import hashlib, pathlib, sys, zipfile
directory = pathlib.Path(sys.argv[1])
archive = directory / "source.zip"
if hashlib.sha3_256(archive.read_bytes()).hexdigest() != sys.argv[2]:
    sys.exit(1)
with zipfile.ZipFile(archive) as files:
    for name in files.namelist():
        if name.endswith(("/sqlite3.c", "/sqlite3.h")):
            (directory / name.rsplit("/", 1)[1]).write_bytes(files.read(name))
PYTHON
  printf '%s\n' "$sqlite_pin" > "$sqlite/pin.txt"
fi

staging="$root/sdk.staging.$$"; trap 'rm -rf "$staging"' EXIT
mkdir -p "$build" "$staging"
host() {
  NIL_RUN_TESTS=$tests NIL_BUILD_DIR="$build/host" NIL_SDK_DIR="$build/sdk" \
    CMAKE_BUILD_PARALLEL_LEVEL="${CMAKE_BUILD_PARALLEL_LEVEL:-8}" \
    CTEST_PARALLEL_LEVEL="${CTEST_PARALLEL_LEVEL:-8}" "$source_dir/scripts/build-sdk.sh"
}
runtime() {
  cmake -S "$source_dir" -B "$build/$1" -DCMAKE_BUILD_TYPE=Release -DBUILD_TESTING=OFF \
    -DNIL_ENABLE_LLVM=OFF -DNIL_BUILD_EXPERIMENTAL_TOOLS=OFF -DANDROID_ABI="$1" \
    -DANDROID_PLATFORM="android-$api" -DANDROID_STL=c++_static \
    -DNILCOMPILER_SQLITE_INCLUDE_DIR="$sqlite" \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake"
  cmake --build "$build/$1" --target nilruntime --parallel 4
  case "$1" in arm64-v8a) triple=aarch64 ;; *) triple=x86_64 ;; esac
  "$ndk"/toolchains/llvm/prebuilt/*/bin/clang --target="$triple-linux-android$api" -O2 -fPIC -shared -s \
    -Wl,-soname,libsqlite3.so -Wl,-z,max-page-size=16384 "$sqlite/sqlite3.c" -lm -o "$build/$1/libsqlite3.so"
}
mingw=x86_64-w64-mingw32
windows_runtime() {
  cmake -S "$source_dir" -B "$build/windows" -DCMAKE_BUILD_TYPE=Release -DBUILD_TESTING=OFF \
    -DNIL_ENABLE_LLVM=OFF -DNIL_BUILD_EXPERIMENTAL_TOOLS=OFF -DCMAKE_SYSTEM_NAME=Windows \
    -DCMAKE_SYSTEM_PROCESSOR=x86_64 -DCMAKE_C_COMPILER="$mingw-gcc$threads" \
    -DCMAKE_CXX_COMPILER="$mingw-g++$threads" -DCMAKE_RC_COMPILER="$mingw-windres" \
    -DCMAKE_CXX_FLAGS="-D_WIN32_WINNT=0x0A00 -DWINVER=0x0A00" \
    -DNILCOMPILER_SQLITE_INCLUDE_DIR="$sqlite" \
    -DCMAKE_FIND_ROOT_PATH="/usr/$mingw" -DCMAKE_FIND_ROOT_PATH_MODE_PROGRAM=NEVER \
    -DCMAKE_FIND_ROOT_PATH_MODE_LIBRARY=ONLY -DCMAKE_FIND_ROOT_PATH_MODE_INCLUDE=ONLY
  cmake --build "$build/windows" --target nilruntime --parallel 4
  "$mingw-gcc$threads" -O2 -shared -static -s '-DSQLITE_API=__declspec(dllexport)' \
    "$sqlite/sqlite3.c" -o "$build/windows/sqlite3.dll"
}
if [ "$windows" = 1 ]; then
  # Debian offers two thread models under separate names; others have one.
  if command -v "$mingw-g++-posix" >/dev/null; then threads=-posix
  elif command -v "$mingw-g++" >/dev/null; then threads=
  else windows=0; say "No MinGW-w64 compiler, so no Windows runtime (install g++-mingw-w64-x86-64)"; fi
fi
names=(host) pids=()
host >"$build/host.log" 2>&1 & pids+=($!)
if [ "$android" = 1 ]; then
  sdk_home="${ANDROID_HOME:-$HOME/Android/Sdk}"
  ndk="$(find "$sdk_home/ndk" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -1)"
  if [ -z "$ndk" ]; then kill "${pids[0]}" 2>/dev/null || true; die "no NDK in $sdk_home/ndk; install one with sdkmanager"; fi
  for abi in "${abis[@]}"; do
    runtime "$abi" >"$build/$abi.log" 2>&1 & pids+=($!); names+=("$abi")
  done
fi
if [ "$windows" = 1 ]; then
  windows_runtime >"$build/windows.log" 2>&1 & pids+=($!); names+=(windows)
fi
say "Building ${names[*]}"
failed=0
for index in "${!pids[@]}"; do
  if wait "${pids[$index]}"; then say "Built ${names[$index]}"
  else failed=1; printf 'error: %s failed; see .deps/build/%s.log\n' "${names[$index]}" "${names[$index]}" >&2
       tail -15 "$build/${names[$index]}.log" >&2; fi
done
[ "$failed" = 0 ] || exit 1

cp -a "$(readlink -f "$build/sdk")/." "$staging/"
chmod u+w "$staging"
if [ "$android" = 1 ]; then
  for abi in "${abis[@]}"; do
    install -D -m 644 "$build/$abi/lib/libnil.a" "$staging/mobile/android/$abi/libnil.a"
    install -m 644 "$build/$abi/libsqlite3.so" "$staging/mobile/android/$abi/libsqlite3.so"
  done
  # Private headers the Android nil.std.ui provider implements.
  for header in ui_runtime.hpp ui_runtime_shared.hpp ui_image.hpp ui_layout.hpp ui_controls.hpp game_platform.hpp; do
    install -D -m 644 "$source_dir/nilcompiler/src/$header" "$staging/mobile/include/$header"
  done
  printf '%s\n' "$api" > "$staging/mobile/android/min-api.txt"
fi
if [ "$windows" = 1 ]; then
  install -D -m 644 "$build/windows/lib/libnil.a" "$staging/mobile/windows/x86_64/libnil.a"
  install -m 644 "$build/windows/sqlite3.dll" "$staging/mobile/windows/x86_64/sqlite3.dll"
fi
# License texts of what the runtime builds into programs, for their packages.
for notice in stb/LICENSE:stb.txt noto/OFL.txt:noto-sans.txt; do
  if [ -f "$source_dir/nilcompiler/third_party/${notice%%:*}" ]; then
    install -D -m 644 "$source_dir/nilcompiler/third_party/${notice%%:*}" "$staging/notices/${notice##*:}"
  fi
done
"$staging/nilcompiler" --version
if [ -d "$root/sdk" ]; then mv "$root/sdk" "$root/sdk.old.$$"; fi
mv "$staging" "$root/sdk"; trap - EXIT
rm -rf "$root/sdk.old.$$"
if [ "$latest" = 1 ]; then
  printf '%s\n' "$ref" > "$root/framework-revision.txt"
  printf '%s\n' "$sqlite_pin" > "$root/sqlite-release.txt"
fi
say "sdk/ is NIL $ref (${commit:0:12})"
