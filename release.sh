#!/usr/bin/env bash
# Builds the release APK and publishes it as a GitHub release of this repository, with the manifest.json the
# ManaForge server reads (GET /api/mobile/manifest) to offer the update to every phone.
#
# Usage: ./release.sh "<release notes>"
# Raise app.versionCode and app.versionName in gradle.properties first: phones only update to a higher version code.
# Needs the ManaForge checkout beside this one with its web app built (npm run build), its catalog completed
# (node tools/fill-catalog.mjs), and gh signed in.
# The workflow .github/workflows/release.yml does all of that on GitHub, with the signing key kept in the Secrets and
# the notes in RELEASE_NOTES.md. Sign every release there: another key would make every player uninstall the app.
set -euo pipefail
cd "$(dirname "$0")"

notes="${1:?Give the release notes as the first argument}"
code=$(sed -n 's/^app.versionCode=//p' gradle.properties | tr -d '\r')
name=$(sed -n 's/^app.versionName=//p' gradle.properties | tr -d '\r')
min=$(sed -n 's/^app.minVersionCode=//p' gradle.properties | tr -d '\r')
tag="v$name"

if gh release view "$tag" >/dev/null 2>&1; then
    echo "Release $tag already exists: raise app.versionCode and app.versionName first." >&2
    exit 1
fi

./gradlew :core:test :app:assembleRelease --console=plain

out="build/release"
rm -rf "$out"
mkdir -p "$out"
apk="$out/manaforge-$name.apk"
cp app/build/outputs/apk/release/app-release.apk "$apk"
sha=$(sha256sum "$apk" | cut -d' ' -f1)
printf '{"version_code":%s,"version_name":"%s","sha256":"%s","min_version_code":%s}\n' \
    "$code" "$name" "$sha" "${min:-0}" > "$out/manifest.json"

gh release create "$tag" "$apk" "$out/manifest.json" --title "ManaForge $name" --notes "$notes"
echo "Published $tag: version code $code, sha256 $sha"
