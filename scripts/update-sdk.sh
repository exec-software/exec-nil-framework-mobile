#!/usr/bin/env bash
# Build the NIL SDK this project uses, from a published framework release.
#
#   update-sdk.sh              build the release pinned in framework-revision.txt
#   update-sdk.sh --latest     move the pin to the newest stable release, then build
#   update-sdk.sh --ref REF    build a branch, tag or commit without moving the pin
#
# Options:
#   --framework-tests   also run the framework's own test suite (slower)
#   --host-only         skip the Android runtimes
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
latest=0 ref="" tests=OFF android=1 abis=(arm64-v8a x86_64) api=29

say() { printf '==> %s\n' "$*"; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }
while [ $# -gt 0 ]; do
  case "$1" in
    --latest) latest=1 ;;
    --ref) [ $# -ge 2 ] || die "--ref needs a value"; ref="$2"; shift ;;
    --framework-tests) tests=ON ;;
    --host-only) android=0 ;;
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
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake"
  cmake --build "$build/$1" --target nilruntime --parallel 4
}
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
  done
  # Private headers the Android nil.std.ui provider implements.
  for header in ui_runtime.hpp ui_runtime_shared.hpp ui_image.hpp ui_layout.hpp; do
    install -D -m 644 "$source_dir/nilcompiler/src/$header" "$staging/mobile/include/$header"
  done
  printf '%s\n' "$api" > "$staging/mobile/android/min-api.txt"
fi
"$staging/nilcompiler" --version
if [ -d "$root/sdk" ]; then mv "$root/sdk" "$root/sdk.old.$$"; fi
mv "$staging" "$root/sdk"; trap - EXIT
rm -rf "$root/sdk.old.$$"
[ "$latest" = 0 ] || printf '%s\n' "$ref" > "$root/framework-revision.txt"
say "sdk/ is NIL $ref (${commit:0:12})"
