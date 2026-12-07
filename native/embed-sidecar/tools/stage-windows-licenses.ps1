# SPDX-License-Identifier: AGPL-3.0-or-later
param([Parameter(Mandatory)][string]$ReleaseDir)
$ErrorActionPreference = 'Stop'
$ReleaseDir = (Resolve-Path -LiteralPath $ReleaseDir).Path
$temp = Join-Path ([IO.Path]::GetTempPath()) ("sidecar-licenses-" + [guid]::NewGuid())
New-Item -ItemType Directory -Path $temp | Out-Null
function Get-PinnedArchive($url, $sha, $name) {
    $archive = Join-Path $temp "$name.zip"
    curl.exe --fail --location --retry 3 --output $archive $url
    if ($LASTEXITCODE) { throw "Download failed: $url" }
    if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $sha) {
        throw "Unexpected SHA-256: $url"
    }
    $output = Join-Path $temp $name
    Expand-Archive -LiteralPath $archive -DestinationPath $output
    return $output
}
function Copy-Terms($source, $folder, $names) {
    $dest = Join-Path $ReleaseDir $folder
    New-Item -ItemType Directory -Force -Path $dest | Out-Null
    foreach ($name in $names) {
        $file = Join-Path $source $name
        if ((Get-Item -LiteralPath $file).Length -le 0) { throw "Empty license: $file" }
        Copy-Item -LiteralPath $file -Destination $dest
    }
}
try {
    # Same ONNX Runtime version as ort-sys rc.12's static distribution.
    $ort = Get-PinnedArchive 'https://github.com/microsoft/onnxruntime/releases/download/v1.24.2/onnxruntime-win-x64-1.24.2.zip' `
        '8e3e9c826375352e29cb2614fe44f3d7a4b0ff7b8028ad7a456af9d949a7e8b0' 'ort'
    Copy-Terms (Join-Path $ort 'onnxruntime-win-x64-1.24.2') 'onnxruntime-licenses' @('LICENSE', 'ThirdPartyNotices.txt')

    # The DirectML redistributable is from Microsoft.AI.DirectML 1.15.4.
    # Require the official package's exact Windows x64 DLL to match the shipped DLL.
    $dml = Get-PinnedArchive 'https://api.nuget.org/v3-flatcontainer/microsoft.ai.directml/1.15.4/microsoft.ai.directml.1.15.4.nupkg' `
        '4e7cb7ddce8cf837a7a75dc029209b520ca0101470fcdf275c1f49736a3615b9' 'dml'
    $official = (Get-FileHash -LiteralPath (Join-Path $dml 'bin/x64-win/DirectML.dll') -Algorithm SHA256).Hash
    $shipped = (Get-FileHash -LiteralPath (Join-Path $ReleaseDir 'DirectML.dll') -Algorithm SHA256).Hash
    if ($official -ne $shipped) { throw 'DirectML.dll differs from the official license-bearing package' }
    Write-Host "DirectML.dll matches Microsoft.AI.DirectML 1.15.4: $official"
    Copy-Terms $dml 'directml-licenses' @('LICENSE.txt', 'LICENSE-CODE.txt', 'ThirdPartyNotices.txt')
} finally {
    Remove-Item -LiteralPath $temp -Recurse -Force
}
