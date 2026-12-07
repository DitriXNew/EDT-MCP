# SPDX-License-Identifier: AGPL-3.0-or-later
param([Parameter(Mandatory)][string]$Executable)
$ErrorActionPreference = 'Stop'
$allowed = @(
    'KERNEL32.dll', 'ADVAPI32.dll', 'bcrypt.dll', 'bcryptPrimitives.dll',
    'CRYPT32.dll', 'IPHLPAPI.dll', 'ntdll.dll', 'OLE32.dll', 'OLEAUT32.dll',
    'PSAPI.dll', 'secur32.dll', 'SHELL32.dll', 'USER32.dll', 'USERENV.dll',
    'WS2_32.dll', 'dbghelp.dll', 'VERSION.dll', 'NORMALIZ.dll', 'RPCRT4.dll',
    'msvcrt.dll', 'ucrtbase.dll', 'dxgi.dll', 'd3d12.dll', 'SETUPAPI.dll',
    'api-ms-win-core-synch-l1-2-0.dll', 'api-ms-win-core-path-l1-1-0.dll',
    'api-ms-win-crt-string-l1-1-0.dll', 'api-ms-win-crt-runtime-l1-1-0.dll',
    'api-ms-win-crt-heap-l1-1-0.dll', 'api-ms-win-crt-stdio-l1-1-0.dll',
    'api-ms-win-crt-convert-l1-1-0.dll', 'api-ms-win-crt-filesystem-l1-1-0.dll',
    'api-ms-win-crt-time-l1-1-0.dll', 'api-ms-win-crt-math-l1-1-0.dll',
    'api-ms-win-crt-locale-l1-1-0.dll',
    'VCRUNTIME140.dll', 'VCRUNTIME140_1.dll', 'MSVCP140.dll',
    # The actual ORT/MSVC link also imports this companion in the same
    # documented x64 Visual C++ Redistributable (not an extra bundled DLL).
    'MSVCP140_1.dll', 'DirectML.dll'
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
    if ($dep -notin $allowed) {
        throw "Unexpected sidecar dependency: $dep"
    }
}
if ($deps.Count -eq 0 -or 'DirectML.dll' -notin $deps) {
    throw 'Expected nonempty dependency list including DirectML.dll'
}
Write-Host "All $($deps.Count) dependencies are allowed."
