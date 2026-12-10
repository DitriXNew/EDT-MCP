#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-or-later
# Build on glibc 2.28 (manylinux_2_28 in CI), with the official Microsoft CPU ORT.
set -euo pipefail
cd "$(dirname "$0")"
export CARGO_TARGET_DIR=$(realpath -m "${CARGO_TARGET_DIR:-target}")

# ort-sys 2.0.0-rc.12's dist.txt pins 1.24.2 (API 24).
# Its Linux static archive requires newer glibc symbols. Never fall back to it.
version=1.24.2
dist="onnxruntime-linux-x64-$version"
sha=43725474ba5663642e17684717946693850e2005efbd724ac72da278fead25e6
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
curl --fail --location --retry 3 --output "$tmp/$dist.tgz" \
    "https://github.com/microsoft/onnxruntime/releases/download/v$version/$dist.tgz"
printf '%s  %s\n' "$sha" "$tmp/$dist.tgz" | sha256sum --check --strict
tar -xzf "$tmp/$dist.tgz" -C "$tmp"

unset ORT_LIB_PATH
export ORT_LIB_LOCATION="$tmp/$dist/lib"
export ORT_PREFER_DYNAMIC_LINK=1
lib="libonnxruntime.so.$version"
bash tools/check-linux-abi.sh --self-test
# Check the official library even before attempting the link, to report its
# actual floor if Microsoft ever raises it. Do not relax the floor.
bash tools/check-linux-abi.sh "$ORT_LIB_LOCATION/$lib"
readelf -d "$ORT_LIB_LOCATION/$lib" | grep -F '(SONAME)' | grep -F '[libonnxruntime.so.1]'

cargo build --locked --release
release="$CARGO_TARGET_DIR/release"
mkdir -p "$release/deps" "$release/onnxruntime-licenses"
cp "$ORT_LIB_LOCATION/$lib" "$release/$lib"
ln -sfn "$lib" "$release/libonnxruntime.so.1"
ln -sfn "../$lib" "$release/deps/libonnxruntime.so.1"
cp "$tmp/$dist/LICENSE" "$tmp/$dist/ThirdPartyNotices.txt" "$release/onnxruntime-licenses/"
cargo test --locked --release
