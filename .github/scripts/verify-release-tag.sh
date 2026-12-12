#!/usr/bin/env bash
# Run after a full checkout. Resolve annotated and lightweight tags to the exact build commit.
set -euo pipefail
tag=$1
component='(0|[1-9][0-9]*)'
[[ "$tag" =~ ^v${component}\.${component}\.${component}$ ]] || {
    echo 'Expected a stable vMAJOR.MINOR.PATCH tag' >&2
    exit 1
}
commit=$(git rev-parse --verify "refs/tags/$tag^{commit}")
if [[ $# == 2 ]]; then
    [[ "$commit" == "$(git rev-parse --verify "$2^{commit}")" ]] || exit 1
fi
git merge-base --is-ancestor "$commit" refs/remotes/origin/master || {
    echo 'Release commit must be on master' >&2
    exit 1
}
printf '%s\n' "$commit"
