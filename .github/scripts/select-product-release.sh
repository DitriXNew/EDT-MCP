#!/usr/bin/env bash
# GitHub emits one JSON array per page. Select the highest stable product
# version, only after all pages have been fetched successfully.
set -euo pipefail
pages=$(gh api --paginate "repos/$GITHUB_REPOSITORY/releases?per_page=100") || {
    echo "Failed to fetch all GitHub release pages" >&2
    exit 1
}
# Match UpdateChecker's canonical numeric components (no leading zeros).
# Compare each component by length then digits, avoiding jq number rounding.
TAG=$(jq -rs '
    def version_key: sub("^v\\.?"; "") | split(".") | map([length, .]);
    [.[][] | select(.draft == false and .prerelease == false
        and (.tag_name | type == "string" and test("\\Av\\.?(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\z")))
        | .tag_name]
    | reduce .[] as $tag (null;
        if . == null or ($tag | version_key) > (. | version_key) then $tag else . end)
    // empty' <<< "$pages")
test -n "$TAG" || { echo "No published EDT-MCP product release found" >&2; exit 1; }
printf '%s\n' "$TAG"
