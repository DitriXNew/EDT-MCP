#!/usr/bin/env bash
# Package the checksum-verified artifacts of this repository's sidecar workflow.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
artifacts="$(cd "${1:?Usage: semantic-native-release.sh <downloaded-artifacts-dir> [Maven options...]}" && pwd)"
shift
windows=rcore-sidecar-windows-x86_64.zip
linux=rcore-sidecar-linux-x86_64.tar.gz
verify() (
    cd "$artifacts/$1"
    # Require a checksum for exactly this archive, not an arbitrary filename.
    read -r hash name < "$2.sha256"
    name=${name%$'\r'}
    [[ "$hash" =~ ^[0-9a-fA-F]{64}$ && "$name" == "$2" ]]
    printf '%s  %s\n' "$hash" "$2" | sha256sum --check --strict
)
verify sidecar-windows "$windows"
verify sidecar-linux "$linux"

mkdir -p "$root/mcp/target"
input=$(mktemp -d "$root/mcp/target/native-input.XXXXXXXX")
trap 'rm -rf -- "$input"' EXIT
mkdir -p "$input/win32.x86_64" "$input/linux.x86_64"
unzip -q "$artifacts/sidecar-windows/$windows" -d "$input/win32.x86_64"
tar -xzf "$artifacts/sidecar-linux/$linux" -C "$input/linux.x86_64"
test ! -L "$input/linux.x86_64/libonnxruntime.so.1"
cmp "$input/linux.x86_64/libonnxruntime.so.1"{,.24.2}
echo "Native inputs: $input"
cd "$root/mcp"
mvn verify --batch-mode -DskipTests "-Dsemantic.native=$input" "$@"
