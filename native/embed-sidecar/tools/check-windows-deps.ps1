# SPDX-License-Identifier: AGPL-3.0-or-later
param([Parameter(Mandatory)][string]$Executable)
$ErrorActionPreference = 'Stop'
$allowed = @(
    'KERNEL32.dll', 'ADVAPI32.dll', 'bcrypt.dll', 'bcryptPrimitives.dll',
    'CRYPT32.dll', 'IPHLPAPI.dll', 'ntdll.dll', 'OLE32.dll', 'OLEAUT32.dll',
    'PSAPI.dll', 'secur32.dll', 'SHELL32.dll', 'USER32.dll', 'USERENV.dll',
    'WS2_32.dll', 'dbghelp.dll', 'VERSION.dll', 'NORMALIZ.dll', 'RPCRT4.dll',
    'msvcrt.dll', 'ucrtbase.dll', 'VCRUNTIME140.dll', 'VCRUNTIME140_1.dll',
    'MSVCP140.dll', 'DirectML.dll'
)

$output = dumpbin.exe /dependents $Executable
if ($LASTEXITCODE) { throw 'dumpbin /dependents failed' }
$output | Write-Host
# Parse both regular and delay-load import lists. Stop only after the list.
$inList = $false
$deps = @()
foreach ($line in $output) {
    if ($line -match '^\s*Image has the following (?:delay load )?dependencies:\s*$') {
        $inList = $true
        $seenEntry = $false
        continue
    }
    if (-not $inList) { continue }
    if (-not $line.Trim()) {
        if ($seenEntry) { $inList = $false }
        continue
    }
    if ($line -notmatch '^\s+([A-Za-z0-9_.-]+\.dll)\s*$') {
        throw "Unexpected dumpbin dependency line: $line"
    }
    $dep = $Matches[1]
    $deps += $dep
    $seenEntry = $true
    # Windows Universal CRT API-set DLLs are OS contracts.
    if ($dep -notin $allowed -and $dep -notmatch '^api-ms-win-crt-[a-z]+-l[0-9]+-[0-9]+-[0-9]+\.dll$') {
        throw "Unexpected sidecar dependency: $dep"
    }
}
if ($deps.Count -eq 0 -or 'DirectML.dll' -notin $deps) {
    throw 'Expected nonempty dependency list including DirectML.dll'
}
Write-Host "All $($deps.Count) dependencies are allowed."
