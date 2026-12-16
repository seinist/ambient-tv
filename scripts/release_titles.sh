#!/usr/bin/env bash
# Display metadata only: never change tags, assets or signed manifests.
set -euo pipefail

tag="${1:?release tag required}"
if [[ "$tag" =~ ^cores-([0-9]{4})([0-9]{2})([0-9]{2})-[0-9]+(-[0-9]+)?$ ]]; then
    printf 'Ambient TV Retro Cores – %s-%s-%s\n' "${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}" "${BASH_REMATCH[3]}"
elif [[ "$tag" =~ ^core-experiments-(optimized|optimized-a57|o3|thinlto|o3-thinlto|tune-a57|picodrive-sh2|snes9x2010-threaded|core-hotpaths|citra-arm64-jit|yabause-arm64-jit)--([0-9]{4})([0-9]{2})([0-9]{2})-[0-9]+-[0-9]+$ ]]; then
    printf 'Ambient TV Retro Cores – %s – %s-%s-%s\n' "${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}" "${BASH_REMATCH[3]}" "${BASH_REMATCH[4]}"
elif [[ "$tag" =~ ^modules-([0-9]{4})([0-9]{2})([0-9]{2})-[1-9][0-9]{0,17}$ ]]; then
    printf 'Ambient TV Engines – %s-%s-%s\n' "${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}" "${BASH_REMATCH[3]}"
elif [[ "$tag" =~ ^shader-packs-[a-zA-Z0-9._-]{1,70}$ ]]; then
    stamp="${2:?shader release UTC date required}"
    [[ "$stamp" =~ ^([0-9]{4}-[0-9]{2}-[0-9]{2})(T[0-9]{2}:[0-9]{2}:[0-9]{2}Z)?$ ]] || exit 2
    printf 'Optional game shaders – %s\n' "${BASH_REMATCH[1]}"
elif [[ "$tag" =~ ^lang-packs-([0-9a-f]{12})$ ]]; then
    stamp="${2:?language pack release UTC date required}"
    [[ "$stamp" =~ ^([0-9]{4}-[0-9]{2}-[0-9]{2})(T[0-9]{2}:[0-9]{2}:[0-9]{2}Z)?$ ]] || exit 2
    printf 'Language packs – %s\n' "${BASH_REMATCH[1]}"
else
    # Ignore unrelated releases, e.g. Android APKs.
    exit 1
fi
