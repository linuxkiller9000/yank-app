#!/usr/bin/env bash
# Build, verify, patch and publish a Yank release in one go.
#
#   tools/release.sh 0.5.3 snapshot
#   tools/release.sh 0.6.0 stable
#
# A delta patch is published next to every APK, for snapshots as well as stable
# builds: a patch is usually under a tenth of the APK and the phone's updater
# prefers it, falling back to the full download if the patch does not apply.
# The patch is proven here first by applying it to the previous APK and comparing
# sha256 with the new one, so a broken patch never reaches a release.
set -euo pipefail

VERSION="${1:?version, e.g. 0.5.3}"
CHANNEL="${2:-snapshot}"
REPO="linuxkiller9000/yank-app"
export JAVA_HOME=${JAVA_HOME:-/downloads/at/jdk-17.0.21.1+2}
export PATH="$JAVA_HOME/bin:$PATH"
export ANDROID_HOME=${ANDROID_HOME:-/downloads/at/sdk}
export YANK_KEYSTORE=${YANK_KEYSTORE:-/downloads/at/keys/yank-release.jks}
export YANK_STORE_PASS_FILE=${YANK_STORE_PASS_FILE:-/downloads/at/keys/store.pass}
TOKEN=$(cat /tmp/tok.txt)

cd "$(dirname "$0")/.."
# The version code and name live in gradle; bump them before calling this.
GRADLE_TASK=$([ "$CHANNEL" = stable ] && echo assembleRelease || echo assembleSnapshot)
OUT=$([ "$CHANNEL" = stable ] && echo release || echo snapshot)

./gradlew "$GRADLE_TASK" --offline --no-daemon

ARM64="app/build/outputs/apk/$OUT/app-arm64-v8a-$OUT.apk"
ARMV7="app/build/outputs/apk/$OUT/app-armeabi-v7a-$OUT.apk"
SUFFIX=$([ "$CHANNEL" = stable ] && echo "" || echo "-snapshot")
cp "$ARM64" "/downloads/yank-$VERSION$SUFFIX-arm64.apk"
cp "$ARMV7" "/downloads/yank-$VERSION$SUFFIX-armv7.apk"

# Signing cert must be the release one, or an update cannot install over the old app.
"$ANDROID_HOME/build-tools/34.0.0/apksigner" verify --print-certs "$ARM64" | grep -q 7af2e96d247f0b98800d92a0d954f6a05d2830046f11380959339877320624bd \
  || { echo "wrong signing certificate"; exit 1; }

TAG=$([ "$CHANNEL" = stable ] && echo "v$VERSION" || echo "snapshot-$VERSION")
PRERELEASE=$([ "$CHANNEL" = stable ] && echo false || echo true)
BODY=$([ "$CHANNEL" = stable ] && echo "Yank $VERSION." || echo "Snapshot $VERSION. Test build; installs beside the stable app.")

RELEASE=$(curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Accept: application/vnd.github+json" \
  "https://api.github.com/repos/$REPO/releases" \
  --data-binary "$(python3 - "$TAG" "$BODY" "$PRERELEASE" <<'PY'
import json, sys
print(json.dumps({"tag_name": sys.argv[1], "name": sys.argv[1],
                  "body": sys.argv[2], "draft": False,
                  "prerelease": sys.argv[3] == "true", "target_commitish": "main"}))
PY
)")
RID=$(echo "$RELEASE" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')

upload() {
  curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/octet-stream" \
    --data-binary @"$2" "https://uploads.github.com/repos/$REPO/releases/$RID/assets?name=$1" \
    -o /dev/null -w "  $1 %{http_code}\n"
}
upload "yank-$VERSION$SUFFIX-arm64.apk" "/downloads/yank-$VERSION$SUFFIX-arm64.apk"
upload "yank-$VERSION$SUFFIX-armv7.apk" "/downloads/yank-$VERSION$SUFFIX-armv7.apk"

# Patches from the recent APKs sitting in /downloads, one pair per ABI. Older builds
# are skipped: their patches are megabytes of dead weight nobody is upgrading from.
MIN_PATCH_FROM=${MIN_PATCH_FROM:-0.5.0}
for abi in arm64 armv7; do
  NEW="/downloads/yank-$VERSION$SUFFIX-$abi.apk"
  for OLD in /downloads/yank-*"$SUFFIX"-$abi.apk; do
    case "$OLD" in *"yank-$VERSION$SUFFIX-$abi.apk") continue;; esac
    FROM=$(basename "$OLD" | sed -E "s/^yank-(.+)$SUFFIX-$abi\.apk$/\1/")
    [ -f "$OLD" ] || continue
    # sort -V puts the older version first, so this is "FROM is at least MIN_PATCH_FROM".
    [ "$(printf '%s\n%s\n' "$MIN_PATCH_FROM" "$FROM" | sort -V | head -1)" = "$MIN_PATCH_FROM" ] \
      || { echo "  skipping patch from $FROM ($abi), older than $MIN_PATCH_FROM"; continue; }
    PATCH="/downloads/delta-$FROM-to-$VERSION$SUFFIX-$abi.patch"
    python3 /downloads/at/tools/mkpatch.py "$OLD" "$NEW" "$PATCH" >/dev/null
    python3 /downloads/at/tools/applypatch.py "$OLD" "$PATCH" /tmp/rebuilt.apk >/dev/null
    if [ "$(sha256sum < /tmp/rebuilt.apk)" != "$(sha256sum < "$NEW")" ]; then
      echo "patch $PATCH does not reproduce the APK - not publishing it"; rm -f "$PATCH"; continue
    fi
    # The phone keys patches by its installed versionName, which carries the suffix.
    NAME_FROM=$(python3 - "$FROM" "$SUFFIX" <<'PY'
import sys
print(sys.argv[1] + ("-snapshot.1" if sys.argv[2] else ""))
PY
)
    upload "delta-$NAME_FROM-to-$VERSION$SUFFIX.1-$abi.patch" "$PATCH"
    rm -f "$PATCH"
  done
done

echo "published $TAG (release $RID)"
