#!/usr/bin/env bash
# Publish the current code as an update: build it and put the APK and update.json in the app's
# public GitHub release (ExpertLizard56/app-updates, tag "tv" or "music"; the app's files only), which
# every device checks (shared/hubclient/.../update/Updater.kt).
# The commit it was built from is tagged here as tv-<version> or music-<version>, so its exact code can be found.
# The boxes' update page (ExpertLizard56/streambox-updates) gets a copy of the APK, for StreamBox Keeper to install.
# There is one build for everyone: no hub is built in, so each device pairs with a hub of its own (shared
# HubSettings) or has one saved already.
# The build is signed with the permanent key; publish only committed code, since the version comes from the commit count.
#
# Usage: scripts/publish-update.sh [music]   (the TV app unless "music")
# Needs the GitHub CLI signed in (gh auth status).
REPO=ExpertLizard56/app-updates
BOXES="$(cd "$(dirname "$0")/../../.." && pwd)/TV Boxes/StreamBox Updates/scripts/publish.sh"
[ -f "$BOXES" ] || { echo "Missing $BOXES: not publishing." >&2; exit 1; }
# Devices on this build look only there for updates: publishing before it exists would leave them with none.
gh repo view "$REPO" >/dev/null 2>&1 || { echo "GitHub repo $REPO doesn't exist (or gh isn't signed in): not publishing." >&2; exit 1; }
set -euo pipefail
cd "$(dirname "$0")/.."

MODULE=tv NAME_PREFIX=tv
if [ "${1:-}" = music ]; then
    MODULE=music NAME_PREFIX=music
fi
if [ -n "$(git status --porcelain -- "$MODULE" shared gradle "*.gradle.kts" gradle.properties)" ]; then
    echo "Uncommitted changes in $MODULE/, shared/ or the build files: commit first, so the version number means one build." >&2
    exit 1
fi
# Only code that's on GitHub goes out (the TV app has GPL code in it).
git fetch -q origin
if ! git merge-base --is-ancestor HEAD origin/main; then
    echo "This code isn't on GitHub yet: push it first." >&2
    exit 1
fi
./gradlew --console=plain -q ":$MODULE:assembleRelease"
APK=$MODULE/build/outputs/apk/release/$MODULE-release.apk
BUILD_TOOLS=$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/build-tools/* | tail -1)
BADGING=$("$BUILD_TOOLS/aapt2" dump badging "$APK" | head -1)
CODE=$(sed -E "s/.*versionCode='([0-9]+)'.*/\1/" <<<"$BADGING")
NAME=$(sed -E "s/.*versionName='([^']+)'.*/\1/" <<<"$BADGING")
# No build has a hub in it any more; this is a safety net for one leaking in (the key stays out of git).
KEY=$(sed -n 's/^hub\.key=//p' local.properties 2>/dev/null || true)
# (Python's zipfile, not unzip: this PC has no unzip, and the check then passed without looking.)
if [ -n "$KEY" ] && python -c "import sys,zipfile; z=zipfile.ZipFile(sys.argv[1]); [sys.stdout.buffer.write(z.read(n)) for n in z.namelist() if n.startswith('classes') and n.endswith('.dex')]" "$APK" | grep -aqF "$KEY"; then
    echo "The build still has the hub key in it: not publishing." >&2
    exit 1
fi
SHA=$(sha256sum "$APK" | cut -d' ' -f1)
# The tag goes up before the app does, and never moves: a version means one commit.
TAG="$NAME_PREFIX-$CODE"
if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null; then
    [ "$(git rev-parse "$TAG^{commit}")" = "$(git rev-parse HEAD)" ] || { echo "$TAG already names another commit: not publishing." >&2; exit 1; }
else
    git tag "$TAG"
fi
git push -q origin "refs/tags/$TAG"
# The APK first, update.json last, so a device never reads an update.json whose APK isn't there yet.
# Each app has one release whose files are replaced; the last three APKs stay.
OUT=$(mktemp -d)
cp "$APK" "$OUT/$NAME_PREFIX-$CODE.apk"
printf '{"versionCode": %s, "versionName": "%s", "apk": "%s-%s.apk", "sha256": "%s"}\n' "$CODE" "$NAME" "$NAME_PREFIX" "$CODE" "$SHA" > "$OUT/update.json"
gh release view "$NAME_PREFIX" --repo "$REPO" >/dev/null 2>&1 ||
    gh release create "$NAME_PREFIX" --repo "$REPO" --title "${MODULE^} app" --notes "The ${MODULE^} app's newest version. The app updates itself from here. Its code: https://github.com/ExpertLizard56/media-hub, tagged $NAME_PREFIX-<version>"
gh release upload "$NAME_PREFIX" "$OUT/$NAME_PREFIX-$CODE.apk" --repo "$REPO" --clobber
gh release upload "$NAME_PREFIX" "$OUT/update.json" --repo "$REPO" --clobber
gh release view "$NAME_PREFIX" --repo "$REPO" --json assets -q '.assets[].name' | grep -E "^$NAME_PREFIX-[0-9]+\.apk$" |
    sort -t- -k2 -n | head -n -3 | while read -r old; do gh release delete-asset "$NAME_PREFIX" "$old" --repo "$REPO" --yes; done
rm -rf "$OUT"
echo "Published $NAME_PREFIX $NAME (versionCode $CODE) to GitHub ($REPO, release $NAME_PREFIX)"
bash "$BOXES" "$MODULE" "$APK"
