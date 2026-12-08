#!/usr/bin/env bash
# Publish a verified APK, then advance its package-specific channel.
set -euo pipefail

variant=$1
apk="tiktok-rv-$variant.apk"
metadata="update.json"
tag=$(jq -er .buildId "$metadata")
ref="refs/heads/updates/$variant"

parents=()
if git ls-remote --exit-code --heads origin "$ref" >/dev/null; then
    git fetch --no-tags origin "$ref"
    previous=$(git rev-parse FETCH_HEAD)
    previous_metadata=$(git show "$previous:update.json")
    if ! jq -e --slurpfile next "$metadata" '
        .packageName == $next[0].packageName and .signerSha256 == $next[0].signerSha256
    ' <<< "$previous_metadata" >/dev/null; then
        echo "::error::Package or signing certificate differs from the current $variant channel"
        exit 1
    fi
    if ! jq -e --slurpfile next "$metadata" '
        .versionCode < $next[0].versionCode
    ' <<< "$previous_metadata" >/dev/null; then
        echo "::error::Candidate versionCode must be greater than the current $variant channel"
        exit 1
    fi
    if ! jq -e --slurpfile next "$metadata" '
        .buildSequence <= $next[0].buildSequence
    ' <<< "$previous_metadata" >/dev/null; then
        echo "::error::Candidate was built by a run older than the current $variant channel"
        exit 1
    fi
    parents=(-p "$previous")
else
    status=$?
    if [[ "$status" != 2 ]]; then
        exit "$status"
    fi
fi

{
    echo "Automated build of tiktok-rv."
    echo
    jq -r '"- \(.variant): \(.packageName) v\(.upstreamVersionName)"' "$metadata"
    if [[ -s "failed-patches-$variant.txt" ]]; then
        echo
        echo "Patches that did not apply:"
        sed 's/^/- /' "failed-patches-$variant.txt"
    fi
} > release-notes.md

# Release tags are unique to a run attempt. Leave published APKs available at their original URL.
gh release create "$tag" "$apk" "$metadata" \
    --target "$GITHUB_SHA" --title "tiktok-rv $tag" --notes-file release-notes.md

# Use a single-file branch per package. A non-fast-forward push fails rather than
# overwriting an update made after we read the previous channel.
blob=$(git hash-object -w "$metadata")
tree=$(printf '100644 blob %s\tupdate.json\n' "$blob" | git mktree)
commit=$(git -c user.name='github-actions[bot]' \
    -c user.email='41898282+github-actions[bot]@users.noreply.github.com' \
    commit-tree "$tree" "${parents[@]}" -m "Publish $tag")
git push origin "$commit:$ref"
