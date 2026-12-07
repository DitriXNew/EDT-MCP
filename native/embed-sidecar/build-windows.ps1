# SPDX-License-Identifier: AGPL-3.0-or-later
# Run from an x64 MSVC developer prompt (vcvars64.bat / VsDevCmd).
[CmdletBinding()]
param([switch]$Test)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$target = 'x86_64-pc-windows-msvc'
$env:CARGO_TARGET_DIR = if ($env:CARGO_TARGET_DIR) {
    [IO.Path]::GetFullPath($env:CARGO_TARGET_DIR, $root)
} else { Join-Path $root 'target' }
# ort-sys rc.12's pinned Windows distribution (ORT 1.24.2).
$dist = 'b685bfc8d336e0ba95c066a7a982c03aa6dedd528a492eb99ca4ccb7f3af9e7a'
$cache = if ($env:ORT_CACHE_DIR) { $env:ORT_CACHE_DIR } else { Join-Path $env:LOCALAPPDATA 'ort.pyke.io' }
$env:ORT_CACHE_DIR = [IO.Path]::GetFullPath($cache)
if ($env:ORT_LIB_PATH -or $env:ORT_LIB_LOCATION -or $env:ORT_PREFER_DYNAMIC_LINK) {
    throw 'Use the pinned ort-sys distribution, not a system ORT override.'
}
$link = (Get-Command link.exe -ErrorAction Stop).Source
if ($link -notmatch '[\\/]MSVC[\\/]') { throw "MSVC link.exe required; found $link" }
Push-Location $root
try {
    cargo build --locked --release --target $target
    if ($LASTEXITCODE) { throw "cargo build failed: $LASTEXITCODE" }
    $runtime = Join-Path $env:ORT_CACHE_DIR "dfbin/$target/$dist/DirectML.dll"
    if (-not (Test-Path -LiteralPath $runtime -PathType Leaf)) { throw "Missing pinned runtime: $runtime" }
    $sha = (Get-FileHash -LiteralPath $runtime -Algorithm SHA256).Hash
    if ($sha -ne '9C9E6D822561C6C41B90E6994B3E8857CF1D66DBFB1E0C4C799C7C89B4E92DA1') {
        throw "Unexpected DirectML.dll SHA-256: $sha"
    }
    $release = Join-Path $env:CARGO_TARGET_DIR "$target/release"
    foreach ($dir in @($release, (Join-Path $release 'deps'))) {
        [IO.Directory]::CreateDirectory($dir) | Out-Null
        $dest = Join-Path $dir 'DirectML.dll'
        # Do not depend on symlink privilege or follow an old ort-sys symlink.
        if (Get-Item -LiteralPath $dest -Force -ErrorAction SilentlyContinue) {
            Remove-Item -LiteralPath $dest -Force
        }
        [IO.File]::Copy($runtime, $dest)
    }
    if ($Test) {
        cargo test --locked --release --target $target
        if ($LASTEXITCODE) { throw "cargo test failed: $LASTEXITCODE" }
    }
} finally {
    Pop-Location
}
