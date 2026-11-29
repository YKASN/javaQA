param([switch]$Performance,[string]$RuntimeDir)
$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
$pythonCommand = Join-Path $projectRoot '.venv\Scripts\python.exe'
if (-not (Test-Path -LiteralPath $pythonCommand)) { $pythonCommand = 'python' }
$launchArguments = @((Join-Path $projectRoot 'scripts\dev.py'))
if ($Performance) { $launchArguments += '--performance' }
if (-not $RuntimeDir) { $RuntimeDir = $env:JAVAQA_RUNTIME_DIR }
if (-not $RuntimeDir) { $RuntimeDir = 'D:/javaqa-runtime/javaQA-daily' }
$launchArguments += @('--runtime-dir',$RuntimeDir)
& $pythonCommand @launchArguments
exit $LASTEXITCODE
