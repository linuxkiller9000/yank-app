#!/bin/sh
# Places the engine packs where the build expects them, as libenginepack.so for
# each ABI. They are not stored in git: they are the published engine pack
# assets, so a clone stays small and the packs stay single-sourced.
set -e
root=$(cd "$(dirname "$0")/.." && pwd)
base=https://github.com/linuxkiller9000/yank-app/releases/download/engine-1
fetch() {
  url="$1"; dest="$2"
  if [ -s "$dest" ]; then echo "have $dest"; return; fi
  echo "fetching $url"
  curl -sSL -o "$dest" "$url"
}
fetch "$base/engine-arm64-1.zip" "$root/app/src/main/jniLibs/arm64-v8a/libenginepack.so"
fetch "$base/engine-armv7-1.zip" "$root/app/src/main/jniLibs/armeabi-v7a/libenginepack.so"
echo "engine packs in place"
