$ErrorActionPreference = 'Stop'
$endpoint = 'http://127.0.0.1:11435'
try {
    $null = Invoke-RestMethod "$endpoint/api/version" -TimeoutSec 2
    Write-Output "Local Ollama already listening at $endpoint"
    return
} catch {}
$ollama = (Get-Command ollama -ErrorAction Stop).Source
$runtime = 'D:\javaqa-runtime\local-model'
$models = 'D:\javaqa-runtime\models\ollama'
$null = New-Item -ItemType Directory -Force -Path $runtime, $models
$names = @('OLLAMA_HOST','OLLAMA_MODELS','OLLAMA_NO_CLOUD','OLLAMA_CONTEXT_LENGTH','OLLAMA_NUM_PARALLEL','OLLAMA_MAX_LOADED_MODELS','OLLAMA_MAX_QUEUE')
$saved = @{}
foreach ($name in $names) { $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
try {
    $env:OLLAMA_HOST = '127.0.0.1:11435'
    $env:OLLAMA_MODELS = $models
    $env:OLLAMA_NO_CLOUD = '1'
    $env:OLLAMA_CONTEXT_LENGTH = '8192'
    $env:OLLAMA_NUM_PARALLEL = '1'
    $env:OLLAMA_MAX_LOADED_MODELS = '1'
    $env:OLLAMA_MAX_QUEUE = '16'
    $process = Start-Process -FilePath $ollama -ArgumentList 'serve' -WindowStyle Hidden -PassThru -RedirectStandardOutput "$runtime\server.stdout.log" -RedirectStandardError "$runtime\server.stderr.log"
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        if ($process.HasExited) { throw "Ollama exited; inspect $runtime\server.stderr.log" }
        try {
            $null = Invoke-RestMethod "$endpoint/api/version" -TimeoutSec 2
            Write-Output "Local Ollama ready at $endpoint; models: $models"
            return
        } catch { Start-Sleep -Milliseconds 500 }
    }
    throw "Ollama readiness timed out; inspect $runtime\server.stderr.log"
} finally {
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $saved[$name], 'Process') }
}
