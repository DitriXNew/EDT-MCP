#!/usr/bin/env bash
# Deliberately disabled until the upstream release assets have been published.
set -euo pipefail
UNPUBLISHED_SIDECAR_RELEASE_TAG='UNPUBLISHED'
WINDOWS_ASSET='rcore-sidecar-windows-x86_64.zip'
LINUX_ASSET='rcore-sidecar-linux-x86_64.tar.gz'
WINDOWS_SHA256='UNPINNED'
LINUX_SHA256='UNPINNED'
if [[ "$UNPUBLISHED_SIDECAR_RELEASE_TAG" == UNPUBLISHED || "$WINDOWS_SHA256" == UNPINNED || "$LINUX_SHA256" == UNPINNED ]]; then
    echo 'Semantic native upstream release not pinned; do not enable release workflow yet' >&2
    exit 1
fi
root="$(cd "$(dirname "$0")/.." && pwd)"
input="$root/mcp/target/native-input"
mkdir -p "$input/win32.x86_64" "$input/linux.x86_64"
base="https://github.com/DitriXNew/MCP-DB-Client/releases/download/$UNPUBLISHED_SIDECAR_RELEASE_TAG"
curl --fail --location "$base/$WINDOWS_ASSET" -o "$input/$WINDOWS_ASSET"
curl --fail --location "$base/$LINUX_ASSET" -o "$input/$LINUX_ASSET"
(cd "$input"; printf '%s  %s\n%s  %s\n' "$WINDOWS_SHA256" "$WINDOWS_ASSET" "$LINUX_SHA256" "$LINUX_ASSET" | sha256sum -c -)
unzip -j "$input/$WINDOWS_ASSET" rcore-sidecar.exe DirectML.dll -d "$input/win32.x86_64"
tar -xzf "$input/$LINUX_ASSET" -C "$input/linux.x86_64" rcore-sidecar
cd "$root/mcp"
mvn verify --batch-mode -DskipTests "-Dsemantic.native=$input"
