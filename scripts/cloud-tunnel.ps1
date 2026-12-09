param([switch]$Stop, [switch]$CheckOnly)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$runtimeDir = Join-Path $projectRoot 'data'
$forward = '127.0.0.1:18443:127.0.0.1:443'
$target = 'ubuntu@1.15.57.131'
$sshPath = (Get-Command ssh.exe -ErrorAction Stop).Source
$listener = Get-NetTCPConnection -LocalPort 18443 -State Listen -ErrorAction SilentlyContinue
if ($listener) {
    $ownerId = @($listener.OwningProcess | Select-Object -Unique)
    if ($ownerId.Count -ne 1) { throw 'Multiple owners of port 18443. Refusing to change them.' }
    $processInfo = Get-CimInstance Win32_Process -Filter ("ProcessId = " + $ownerId[0])
    if ($processInfo.Name -ne 'ssh.exe' -or -not $processInfo.CommandLine.Contains($forward) -or -not $processInfo.CommandLine.Contains($target)) {
        throw 'Port 18443 is occupied by another program. It will not be stopped.'
    }
    if ($Stop -and -not $CheckOnly) {
        Stop-Process -Id $ownerId[0]
        Write-Output 'Verified cloud SSH tunnel stopped. Cloud services remain running.'
    } else {
        Write-Output 'Cloud SSH tunnel already available: https://127.0.0.1:18443'
    }
    exit 0
}
if ($Stop) { Write-Output 'Cloud SSH tunnel is already stopped.'; exit 0 }
if ($CheckOnly) { Write-Output 'SSH client available and local port 18443 free; no tunnel started.'; exit 0 }
New-Item -ItemType Directory -Path $runtimeDir -Force | Out-Null
$sshProcess = Start-Process -FilePath $sshPath -WindowStyle Hidden -PassThru -ArgumentList @(
    '-o','BatchMode=yes','-o','StrictHostKeyChecking=yes','-o','ConnectTimeout=10',
    '-o','ExitOnForwardFailure=yes','-o','ServerAliveInterval=30','-o','ServerAliveCountMax=3',
    '-N','-L',$forward,$target
) -RedirectStandardOutput (Join-Path $runtimeDir 'cloud-tunnel.stdout.log') -RedirectStandardError (Join-Path $runtimeDir 'cloud-tunnel.stderr.log')
for ($attempt = 0; $attempt -lt 30; $attempt++) {
    if ($sshProcess.HasExited) { throw 'SSH tunnel exited; inspect data/cloud-tunnel.stderr.log.' }
    if (Get-NetTCPConnection -LocalPort 18443 -State Listen -ErrorAction SilentlyContinue) {
        Write-Output 'Cloud SSH tunnel ready: https://127.0.0.1:18443'
        Write-Output 'Self-signed certificate; verify fingerprint in docs/cloud deployment guide.'
        exit 0
    }
    Start-Sleep -Milliseconds 500
}
Stop-Process -Id $sshProcess.Id -ErrorAction SilentlyContinue
throw 'Cloud SSH tunnel startup timeout.'
