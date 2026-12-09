param([switch]$IncludeDatabase)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$statePath = Join-Path $projectRoot 'data\processes.json'
if (Test-Path -LiteralPath $statePath) {
$state = Get-Content -Raw -LiteralPath $statePath | ConvertFrom-Json
if ([IO.Path]::GetFullPath($state.root) -ne [IO.Path]::GetFullPath($projectRoot)) { throw 'Process state belongs to a different workspace.' }
foreach ($serviceName in @('backend','frontend')) {
    $processId = [int]$state.$serviceName
    $processInfo = Get-CimInstance Win32_Process -Filter "ProcessId = $processId" -ErrorAction SilentlyContinue
    if ($processInfo) {
        $expectedMarker = if ($serviceName -eq 'backend') { 'mail-system-backend-0.1.0-SNAPSHOT.jar' } else { 'vite\bin\vite.js' }
        if (-not $processInfo.CommandLine.Contains($projectRoot) -or -not $processInfo.CommandLine.Contains($expectedMarker)) { throw "PID $processId does not match this project. Refusing to stop it." }
        $childProcesses = Get-CimInstance Win32_Process -Filter "ParentProcessId = $processId" -ErrorAction SilentlyContinue
        foreach ($childProcess in $childProcesses) {
            if ($childProcess.CommandLine -and $childProcess.CommandLine.Contains($projectRoot) -and $childProcess.CommandLine.Contains($expectedMarker)) { Stop-Process -Id $childProcess.ProcessId -ErrorAction SilentlyContinue }
        }
        Stop-Process -Id $processId
        Wait-Process -Id $processId -Timeout 15 -ErrorAction SilentlyContinue
        Write-Output ("Stopped $serviceName ($processId)")
    }
}
Remove-Item -LiteralPath $statePath
} else {
    Write-Output 'No managed application processes.'
}
if ($IncludeDatabase) {
    $configPath = Join-Path $projectRoot 'data\mysql-runtime.json'
    if (Test-Path -LiteralPath $configPath) {
        $mysqlConfig = Get-Content -Raw -LiteralPath $configPath | ConvertFrom-Json
        if ([IO.Path]::GetFullPath($mysqlConfig.workspace) -ne [IO.Path]::GetFullPath($projectRoot)) { throw 'MySQL configuration belongs to a different workspace.' }
        if (Get-NetTCPConnection -LocalPort $mysqlConfig.port -State Listen -ErrorAction SilentlyContinue) {
            Push-Location $projectRoot
            try {
                & python scripts/mysql-runtime.py stop
                if ($LASTEXITCODE -ne 0) { throw 'Project MySQL shutdown failed; database identity must be verified.' }
            } finally { Pop-Location }
            for ($stopAttempt = 0; $stopAttempt -lt 30; $stopAttempt++) {
                if (-not (Get-NetTCPConnection -LocalPort $mysqlConfig.port -State Listen -ErrorAction SilentlyContinue)) { break }
                Start-Sleep -Milliseconds 500
            }
            if ($stopAttempt -eq 30) { throw 'Project MySQL shutdown timeout. Inspect the private server log.' }
        } else {
            Write-Output 'Project MySQL is already stopped.'
        }
    } else {
        Write-Output 'Project MySQL is not configured.'
    }
}
