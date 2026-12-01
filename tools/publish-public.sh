#!/usr/bin/env bash
# Copies release build-N from the private repo to the public releases repo (when CI has no TVREMOTE_RELEASES_TOKEN).
# Usage: tools/publish-public.sh <N>     (needs gh logged in with write access to both repos)
set -euo pipefail
n="$1"; src=apex2060/ed22-tv-remote; dst=apex2060/ed22-tv-remote-releases
dir=$(mktemp -d); trap 'rm -rf "$dir"' EXIT
gh release download "build-$n" -R "$src" -D "$dir"
(cd "$dir" && sha256sum -c "ed22-tv-remote-$n.apk.sha256" && sha256sum -c ed22-tv-remote.apk.sha256)
name=$(gh release view "build-$n" -R "$src" --json name -q .name)
gh release create "build-$n" -R "$dst" --title "$name" --latest --notes "TV Remote: sets up an Ed22 TV over Wi-Fi. Install: https://github.com/$dst/releases/latest/download/ed22-tv-remote.apk" "$dir"/*
