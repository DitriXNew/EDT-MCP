#!/usr/bin/env bash
# GitHub emits one JSON array per page. Select the first published product
# in API order, only after all pages have been fetched successfully.
set -euo pipefail
pages=$(gh api --paginate "repos/$GITHUB_REPOSITORY/releases?per_page=100")
TAG=$(jq -rs '[.[][] | select(.draft == false and (.tag_name | startswith("v"))) | .tag_name][0] // empty' <<< "$pages")
test -n "$TAG" || { echo "No published EDT-MCP product release found" >&2; exit 1; }
printf '%s\n' "$TAG"
