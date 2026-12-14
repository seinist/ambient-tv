#!/usr/bin/env bash
# Removes draft core releases that a failed publish left behind. Signed assets only become
# visible when a draft is published, so a leftover draft is never used by the app; it only
# clutters the release list. Never touches published releases.
#
#   core_release_drafts.sh <repo> <profile> orphans          drafts of finished runs
#   core_release_drafts.sh <repo> <profile> run <id> <attempt>  this run's own draft
set -euo pipefail

repo="${1:?repo}" profile="${2:?profile}" mode="${3:?mode}"
case "$profile" in
    baseline) pattern='^cores-[0-9]{8}-([0-9]+)-([0-9]+)$' ;;
    optimized|optimized-a57) pattern="^core-experiments-$profile--[0-9]{8}-([0-9]+)-([0-9]+)\$" ;;
    *) echo "core_release_drafts: unsupported profile $profile" >&2; exit 2 ;;
esac
case "$mode" in
    orphans) ;;
    run) run_id="${4:?run id}" run_attempt="${5:?run attempt}" ;;
    *) echo "core_release_drafts: unknown mode $mode" >&2; exit 2 ;;
esac

drafts="$(gh api --paginate "repos/$repo/releases?per_page=100" \
    --jq '.[] | select(.draft == true) | [.id, .tag_name] | @tsv')"
while IFS=$'\t' read -r id tag; do
    [[ -n "$id" && "$tag" =~ $pattern ]] || continue
    owner="${BASH_REMATCH[1]}" attempt="${BASH_REMATCH[2]}"
    if [[ "$mode" == run ]]; then
        [[ "$owner" == "$run_id" && "$attempt" == "$run_attempt" ]] || continue
    else
        # A run still in progress (another push of the same channel) owns its draft.
        status="$(gh api "repos/$repo/actions/runs/$owner" --jq .status 2>/dev/null || echo unknown)"
        [[ "$status" == completed ]] || { echo "Keeping draft $tag (run $owner: $status)"; continue; }
    fi
    echo "Removing unpublished draft $tag"
    # Cleanup must never block a publication.
    gh api -X DELETE "repos/$repo/releases/$id" >/dev/null || echo "::warning::Could not remove draft $tag"
done <<< "$drafts"
