#!/usr/bin/env bash
# Allocate a versionCode before signing, using the last published channel entry.
set -euo pipefail

variant=$1
upstream_code=$2
ref="refs/heads/updates/$variant"

if [[ ! "$upstream_code" =~ ^[1-9][0-9]{0,9}$ ]] || (( upstream_code > 2147483647 )); then
    echo "::error::Invalid upstream APK versionCode" >&2
    exit 1
fi

version_code=$upstream_code
if git ls-remote --exit-code --heads origin "$ref" >/dev/null; then
    git fetch --no-tags origin "$ref" >&2
    metadata=$(git show FETCH_HEAD:update.json)
    # Existing channel files issued before this feature used the upstream code in versionCode.
    previous=$(jq -er '.versionCode | select(type == "number" and . == floor and . > 0 and . <= 2147483647)' <<< "$metadata")
    previous_upstream=$(jq -er '(.upstreamVersionCode // .versionCode) | select(type == "number" and . == floor and . > 0 and . <= 2147483647)' <<< "$metadata")
    if (( upstream_code < previous_upstream )); then
        echo "::error::Source APK versionCode $upstream_code is below the current upstream versionCode $previous_upstream" >&2
        exit 1
    fi
    if (( version_code <= previous )); then
        version_code=$((previous + 1))
    fi
else
    status=$?
    if [[ "$status" != 2 ]]; then
        exit "$status"
    fi
fi

if (( version_code > 2147483647 )); then
    echo "::error::No larger Android versionCode is available" >&2
    exit 1
fi
printf 'version_code=%s\n' "$version_code"
