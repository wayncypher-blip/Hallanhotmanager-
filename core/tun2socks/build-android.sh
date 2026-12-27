#!/usr/bin/env bash
set -euo pipefail

REF=v2.7.0
COMMIT=8dda19e8e4613e014f0b12f3e624fdff5e5f23b3
REPO=https://github.com/xjasonlyu/tun2socks.git
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
src="${SRC_DIR:-${TMPDIR:-/tmp}/tun2socks-$COMMIT}"

if [[ ! -d "$src/.git" ]]; then
  git init -q "$src"
  git -C "$src" fetch -q "$REPO" "refs/tags/$REF"
  git -C "$src" checkout -q FETCH_HEAD
fi
test "$(git -C "$src" rev-parse HEAD)" = "$COMMIT" || { echo "tun2socks: $REF is not $COMMIT" >&2; exit 1; }

build_one() {
  local abi="$1" goarch="$2"
  local out="$root/app/src/main/jniLibs/$abi/libtun2socks.so"
  mkdir -p "$(dirname "$out")"
  (
    cd "$src"
    GOTOOLCHAIN=auto GOOS=android GOARCH="$goarch" CGO_ENABLED=0 \
      go build -trimpath -buildvcs=false -ldflags="-s -w -buildid=" -o "$out" .
  )
  file "$out"
  sha256sum "$out"
}

for abi in "${@:-arm64-v8a armeabi-v7a x86_64}"; do
  case "$abi" in
    arm64-v8a) build_one arm64-v8a arm64 ;;
    armeabi-v7a) build_one armeabi-v7a arm ;;
    x86_64) build_one x86_64 amd64 ;;
    *) echo "Unsupported ABI: $abi" >&2; exit 2 ;;
  esac
done
