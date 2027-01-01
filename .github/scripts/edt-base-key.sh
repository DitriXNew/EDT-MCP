#!/usr/bin/env bash
# edt-base-key.sh — the cache key of the EDT base (Eclipse + EDT, no plugin) of the reusable E2E workflow.
#
# Two jobs of e2e-tests.yml restore that base: the e2e shards and the release scan. They must compute the
# same key, so it is computed here, from the base inputs the workflow sets in its env.
#
# Pin the EDT build this base is validated against and FAIL if 1C shipped a newer one. The public
# ruby/<ver>/ channel is mutated IN PLACE on every point-release (no immutable per-release URL), so folding
# the SERVED build qualifier into the key makes the base cache track the served build: it can never go stale,
# which is what caused the felix uses-constraint overlay flap. edt-pin.sh exits 1 on a drift, and so does
# this script (a red gate that forces a conscious re-pin).
#
# Key on the IMMUTABLE base inputs (NOT the plugin, which is overlaid fresh) + the served EDT build
# qualifier. EVERY repository fed to the director must be in here: they are caller-settable inputs, and a
# repo that changes without changing the key would restore a base assembled from the OLD one and skip the
# reinstall. A variant's extra repositories and IUs are base inputs too; they are folded in only when set,
# so the standard gate keeps its key (and its warm cache).
#
# USAGE.  edt-base-key.sh <edt-version>    prints the key on stdout
set -euo pipefail

EDT_BUILD="$(bash "$(dirname "$0")/edt-pin.sh" "$1" "$EDT_P2")"
H=$(printf '%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s' \
      "$ECLIPSE_ARCHIVE" "$EDT_P2" "$ECLIPSE_P2" "$ORBIT_P2" "$ORBIT_SIMREL_P2" \
      "$PLATFORM_SUPPORT_IU" "$PROFILING_IU" "$BSL_EXTENSION_IU" "$EXTENSION_IU" "$BP_SCHEME_IU" \
      "$V8CODESTYLE_IU" "$THIRDPARTY_IU" \
      "$EDT_BUILD" \
      | sha256sum | cut -c1-16)
if [ -n "${EXTRA_P2:-}${EXTRA_IUS:-}" ]; then
  H=$(printf '%s|%s|%s' "$H" "${EXTRA_P2:-}" "${EXTRA_IUS:-}" | sha256sum | cut -c1-16)
fi
echo "EDT-base cache key: edt-base-verified-${RUNNER_OS}-$H (edt build: $EDT_BUILD)" >&2
echo "edt-base-verified-${RUNNER_OS}-$H"
