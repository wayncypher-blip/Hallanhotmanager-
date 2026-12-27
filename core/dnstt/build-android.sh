#!/usr/bin/env bash
set -euo pipefail

REPO=https://www.bamsoftware.com/git/dnstt.git
REF=refs/tags/v1.20260501.0
COMMIT=0c5c52a57d899c05428c116898941761a2ed83c2
PKG=./dnstt-client
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
src="${SRC_DIR:-${TMPDIR:-/tmp}/dnstt-$COMMIT}"
ndk="${ANDROID_NDK_ROOT:-${ANDROID_NDK_HOME:-${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}/ndk/26.1.10909125}}"
host_tag="$(uname -s | tr '[:upper:]' '[:lower:]')-x86_64"

if [[ ! -d "$src/.git" ]]; then
  git init -q "$src"
  git -C "$src" fetch -q "$REPO" "$REF"
  git -C "$src" checkout -q FETCH_HEAD
fi
test "$(git -C "$src" rev-parse HEAD)" = "$COMMIT" || { echo "dnstt: $REF is not $COMMIT" >&2; exit 1; }

build_one() {
  local abi="$1" goarch="$2" goarm="$3" clang="$4"
  local out="$root/app/src/main/jniLibs/$abi/libdnstt.so"
  mkdir -p "$(dirname "$out")"
  (
    cd "$src"
    if [[ "$abi" == "armeabi-v7a" || "$abi" == "x86_64" ]]; then
      local cc="$ndk/toolchains/llvm/prebuilt/$host_tag/bin/$clang"
      [[ -x "$cc" ]] || { echo "NDK clang not found: $cc" >&2; exit 1; }
      GOTOOLCHAIN=auto GOOS=android GOARCH="$goarch" GOARM="$goarm" CGO_ENABLED=1 CC="$cc" \
        go build -trimpath -buildvcs=false -ldflags="-s -w -buildid=" -o "$out" "$PKG"
    else
      GOTOOLCHAIN=auto GOOS=android GOARCH="$goarch" GOARM="$goarm" CGO_ENABLED=0 \
        go build -trimpath -buildvcs=false -ldflags="-s -w -buildid=" -o "$out" "$PKG"
    fi
  )
  file "$out"
  sha256sum "$out"
}

for abi in "${@:-arm64-v8a armeabi-v7a x86_64}"; do
  case "$abi" in
    arm64-v8a) build_one arm64-v8a arm64 "" "" ;;
    armeabi-v7a) build_one armeabi-v7a arm 7 armv7a-linux-androideabi24-clang ;;
    x86_64) build_one x86_64 amd64 "" x86_64-linux-android24-clang ;;
    *) echo "Unsupported ABI: $abi" >&2; exit 2 ;;
  esac
done
