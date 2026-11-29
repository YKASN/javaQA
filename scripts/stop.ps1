param([string]$RuntimeDir = 'D:/javaqa-runtime/javaQA-daily')
$ErrorActionPreference = 'Stop'
$projectRoot = [IO.Path]::GetFullPath((Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path))).TrimEnd('\')
$runtimeRoot = [IO.Path]::GetFullPath($RuntimeDir).TrimEnd('\')
$latest = Join-Path $runtimeRoot 'latest-launch.txt'
if (-not (Test-Path -LiteralPath $latest)) { Write-Output 'No daily launch recorded.'; exit 0 }
$launchRoot = [IO.Path]::GetFullPath((Get-Content -LiteralPath $latest -Raw).Trim())
if (-not $launchRoot.StartsWith($runtimeRoot+'\',[StringComparison]::OrdinalIgnoreCase)) { throw 'Launch record is outside the selected runtime directory.' }
$state = Get-Content -LiteralPath (Join-Path $launchRoot 'processes.json') -Raw | ConvertFrom-Json
if (-not [string]::Equals([IO.Path]::GetFullPath($state.workspace).TrimEnd('\'),$projectRoot,[StringComparison]::OrdinalIgnoreCase)) { throw 'Launch belongs to a different workspace.' }
$supervisorProcessId = [int]$state.supervisor
$supervisorProcess = Get-CimInstance Win32_Process -Filter "ProcessId=$supervisorProcessId"
if (-not $supervisorProcess) { Write-Output 'Recorded daily supervisor is already stopped; no process was changed.'; exit 0 }
$command = ([string]$supervisorProcess.CommandLine).Replace('/','\')
$scriptPath = Join-Path $projectRoot 'scripts\dev.py'
$runtimePattern = '(?i)(?:^|\s|")'+[regex]::Escape($runtimeRoot)+'(?:$|\s|")'
if ($supervisorProcess.Name -notin @('python.exe','pythonw.exe') -or -not $command.Contains($scriptPath) -or $command -notmatch $runtimePattern) {
    throw 'PID identity no longer matches this daily launcher; no process was stopped.'
}
& taskkill.exe /PID $supervisorProcessId /T /F
if ($LASTEXITCODE -ne 0) { throw 'Daily process-tree stop failed.' }
Write-Output 'Daily workspace services stopped. MySQL, storage containers and other chats were not targeted.'
