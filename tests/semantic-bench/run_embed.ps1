# Embeds one corpus with a list of models, one after another; logs to out/<corpus>/embed.log.
param([string]$Corpus = "jet", [string[]]$Models = @("e5-small", "f2llm-v2-80m", "user2-1c", "user2-base", "e5-base"), [string]$Variant = "pwsd")
Set-Location $PSScriptRoot
$log = "out/$Corpus/embed.log"
foreach ($m in $Models) {
    "=== $m $(Get-Date -Format s)" | Add-Content $log
    & .\.venv\Scripts\python.exe -m bench.embed --corpus $Corpus --model $m --variant $Variant 2>&1 |
        Where-Object { $_ -notmatch '^\s*Batches:' } | Add-Content $log
}
"=== done $(Get-Date -Format s)" | Add-Content $log
