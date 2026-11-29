$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent (Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path))
$mysqlRuntimeDir = Join-Path $projectRoot '.cache/java-persistence-v1/mysql'
if (-not (Test-Path -LiteralPath (Join-Path $mysqlRuntimeDir 'auto.cnf'))) {
    throw 'No initialized project MySQL directory. Configure a new isolated MySQL using scripts/migrations/README.md.'
}
$listener = Get-NetTCPConnection -State Listen -LocalPort 13306 -ErrorAction SilentlyContinue | Select-Object -First 1
if ($listener) {
    $mysqlOwner = Get-CimInstance Win32_Process -Filter "ProcessId=$($listener.OwningProcess)"
    $normalizedDirectory = $mysqlRuntimeDir.Replace('\','/').ToLowerInvariant()
    $normalizedCommand = ([string]$mysqlOwner.CommandLine).Replace('\','/').ToLowerInvariant()
    if ($mysqlOwner.Name -ne 'mysqld.exe' -or -not $normalizedCommand.Contains($normalizedDirectory)) {
        throw 'Port 13306 belongs to another process; its service will not be changed.'
    }
    Write-Output 'Project MySQL is already listening on 127.0.0.1:13306.'
    exit 0
}
$mysqlExecutable = (Get-Command mysqld.exe -ErrorAction Stop).Source
$mysqlErrorLog = Join-Path $projectRoot '.cache/java-persistence-v1/mysql-error.log'
$mysqlProcess = Start-Process -FilePath $mysqlExecutable -ArgumentList '--no-defaults',"`"--datadir=$mysqlRuntimeDir`"",'--port=13306','--bind-address=127.0.0.1','--mysqlx=OFF','--skip-log-bin','--max-allowed-packet=134217728',"`"--log-error=$mysqlErrorLog`"" -WindowStyle Hidden -PassThru
Write-Output "Project MySQL started on port 13306 (PID $($mysqlProcess.Id))."
