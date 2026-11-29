# Manual completion of the user-authorized cleanup. Does not initialize or ingest anything.
param([switch]$ValidateOnly)

$ErrorActionPreference = 'Stop'
$workspace = [IO.Path]::GetFullPath((Split-Path -Parent $PSScriptRoot)).TrimEnd('\')
if ($workspace -ne 'C:\Users\Hola\Desktop\javaQA') { throw 'This receipt is for the javaQA workspace only.' }
$receiptRoot = 'D:\javaqa-runtime\CLEAN-ONLY-20261030-V1'
$listeners = @(Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue | Where-Object LocalPort -in 5173,8080,8000,19539,26379)
if ($listeners.Count) { throw 'Stop the javaQA application and its index/cache dependencies before cleanup.' }
$containers = @('javaqa-async-v5-storage-standalone-1','javaqa-async-v5-storage-etcd-1','javaqa-async-v5-storage-minio-1','javaqa-async-document-v3-redis')
foreach ($name in $containers) {
    $running = & docker inspect --format '{{.State.Running}}' $name
    if ($LASTEXITCODE -ne 0 -or $running -ne 'false') { throw "Cannot confirm stopped container: $name" }
}
# Windows PowerShell 5.1 can emit the decoded JSON array as one pipeline object.
# Enumerate it explicitly before reading path; never stringify an array of paths.
$plan = ConvertFrom-Json -InputObject (Get-Content -LiteralPath (Join-Path $receiptRoot 'safe-cleanup-plan.json') -Raw)
$planPaths = @(foreach ($entry in $plan) {
    if ($entry.path -isnot [string] -or [string]::IsNullOrWhiteSpace($entry.path)) { throw 'Invalid cleanup manifest path; expected one nonempty string per entry.' }
    $entry.path
})
$targets = $planPaths + @(
    'D:\javaqa-runtime\ASYNC-DOCUMENT-20261029-V5\infrastructure\milvus',
    'D:\javaqa-runtime\ASYNC-DOCUMENT-20261029-V5\infrastructure\etcd',
    'D:\javaqa-runtime\ASYNC-DOCUMENT-20261029-V5\infrastructure\minio',
    'D:\javaqa-runtime\WORKSPACE-DEPLOY-20261030-V2\private-backup\javaqa-before.sql',
    'D:\javaqa-runtime\CONFLUENCE-REBUILD-20261030-V1\inputs',
    'D:\javaqa-runtime\CONFLUENCE-REBUILD-20261030-V1\private',
    'D:\javaqa-runtime\TEST-PREP-20261030-V1\isolated-data',
    'D:\javaqa-runtime\javaQA-daily\backend-build'
)
$targets = @($targets | ForEach-Object { [IO.Path]::GetFullPath($_).TrimEnd('\') } | Sort-Object -Unique)
$validated = @(); $retainedLinks = @()
foreach ($target in $targets) {
    if (-not ($target.StartsWith($workspace+'\',[StringComparison]::OrdinalIgnoreCase) -or $target.StartsWith('D:\javaqa-runtime\',[StringComparison]::OrdinalIgnoreCase))) { throw "Outside project roots: $target" }
    if ($target -match '(?i)\\(\.git|\.venv|models|rocket-dist|rocket-runtime|rocketmq)(\\|$)' -or $target -match '(?i)\\\.cache\\(tools|rerank-gpu-20261027-v1|java-persistence-v1)(\\|$)') { throw "Protected development/runtime dependency: $target" }
    if (-not (Test-Path -LiteralPath $target)) { continue }
    $all = @(Get-Item -LiteralPath $target -Force)
    if (Test-Path -LiteralPath $target -PathType Container) { $all += @(Get-ChildItem -LiteralPath $target -Force -Recurse) }
    if (@($all | Where-Object { $_.Attributes -band [IO.FileAttributes]::ReparsePoint }).Count) { $retainedLinks += $target; continue }
    $validated += @{path=$target;bytes=($all | Where-Object {-not $_.PSIsContainer} | Measure-Object Length -Sum).Sum}
}
# Validate every target before the first deletion. Never follow or remove an unknown link.
if ($ValidateOnly) {
    Write-Output "Validation passed: $($targets.Count) unique paths, $($validated.Count) existing eligible targets, $($retainedLinks.Count) link-containing targets retained. No files changed."
    return
}
$validated | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $receiptRoot 'manual-confirmed-plan.json')
$removed = @()
foreach ($entry in $validated) {
    Remove-Item -LiteralPath $entry.path -Recurse -Force
    $removed += $entry
    @{removed=$removed;retained_links=$retainedLinks} | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $receiptRoot 'manual-result.json')
}
Write-Output "Removed $($removed.Count) obsolete targets. No database, index or document import was created."
if ($retainedLinks.Count) { Write-Output 'Link-containing directories retained for separate inspection:'; $retainedLinks }
