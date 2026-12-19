#!/usr/bin/env bash
# Run against an already started plugin, with guided workflows disabled.
set -eu
url=${1:-http://127.0.0.1:8765/mcp}
here=$(cd "$(dirname "$0")" && pwd)
suite=(npx --yes @modelcontextprotocol/conformance@0.2.0 server --url "$url" --spec-version 2026-07-28)
failed=0
"${suite[@]}" --expected-failures "$here/baseline-2026-07-28.yml" || failed=1
for scenario in http-header-validation sep-2640-skills-enumeration sep-2640-skills-manifest; do
    "${suite[@]}" --scenario "$scenario" --force || failed=1
done
exit "$failed"
