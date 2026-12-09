param([switch]$SkipBuild, [switch]$CheckOnly)
$ErrorActionPreference = 'Stop'
$OutputEncoding = [Console]::OutputEncoding = [Text.UTF8Encoding]::new()
$projectRoot = Split-Path -Parent $PSScriptRoot
$backendDir = Join-Path $projectRoot 'backend'
$frontendDir = Join-Path $projectRoot 'frontend'
$runtimeDir = Join-Path $projectRoot 'data'
New-Item -ItemType Directory -Path $runtimeDir -Force | Out-Null
$mysqlConfigPath = Join-Path $runtimeDir 'mysql-runtime.json'
if (-not (Test-Path -LiteralPath $mysqlConfigPath)) { throw 'Project MySQL is not initialized. Run python scripts/mysql-runtime.py init.' }
$mysqlConfig = Get-Content -Raw -LiteralPath $mysqlConfigPath | ConvertFrom-Json
if ([IO.Path]::GetFullPath($mysqlConfig.workspace) -ne [IO.Path]::GetFullPath($projectRoot)) { throw 'MySQL configuration belongs to a different workspace.' }
if (Test-Path -LiteralPath (Join-Path $runtimeDir 'processes.json')) { throw 'Managed process state exists. Run scripts/stop.ps1 before starting.' }
foreach ($servicePort in @(8080,2525,5173)) {
    if (Get-NetTCPConnection -LocalPort $servicePort -State Listen -ErrorAction SilentlyContinue) { throw "Port $servicePort is in use. Stop its owner before starting." }
}
foreach ($requiredCommand in @('java.exe','node.exe','python.exe')) { Get-Command $requiredCommand -ErrorAction Stop | Out-Null }
if (-not $SkipBuild) {
    foreach ($requiredCommand in @('mvn.cmd','npm.cmd')) { Get-Command $requiredCommand -ErrorAction Stop | Out-Null }
}
$mysqlBin = if ($env:MYSQL_BIN) { $env:MYSQL_BIN } else { 'C:\Program Files\MySQL\MySQL Server 8.0\bin' }
foreach ($mysqlProgram in @('mysql.exe','mysqld.exe')) {
    if (-not (Test-Path -LiteralPath (Join-Path $mysqlBin $mysqlProgram))) { throw "Missing $mysqlProgram. Set MYSQL_BIN to the MySQL 8 bin directory." }
}
$jarPath = Join-Path $backendDir 'target\mail-system-backend-0.1.0-SNAPSHOT.jar'
$vitePath = Join-Path $frontendDir 'node_modules\vite\bin\vite.js'
if ($SkipBuild) {
    if (-not (Test-Path -LiteralPath $jarPath)) { throw 'Backend JAR missing. Run scripts/start.ps1 without -SkipBuild first.' }
    if (-not (Test-Path -LiteralPath $vitePath)) { throw 'Frontend dependencies missing. Run scripts/start.ps1 without -SkipBuild first.' }
}
if ($CheckOnly) {
    Write-Output 'Preflight passed. No service was started; no database credentials were printed.'
    Write-Output 'Required versions: JDK 21+, Node 22.12+, Python 3, MySQL 8; full build also requires Maven 3.9+.'
    exit 0
}
if (-not $SkipBuild) {
    Push-Location $backendDir
    try { & mvn.cmd -B -ntp package; if ($LASTEXITCODE -ne 0) { throw 'Backend verification failed' } } finally { Pop-Location }
    Push-Location $frontendDir
    try { & npm.cmd ci; if ($LASTEXITCODE -ne 0) { throw 'npm ci failed' }; & npm.cmd run build; if ($LASTEXITCODE -ne 0) { throw 'Frontend build failed' } } finally { Pop-Location }
}
if (-not (Test-Path -LiteralPath $jarPath)) { throw 'Build the backend first.' }
$javaPath = (Get-Command java.exe).Source
if ($env:JAVA_HOME -and (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
    $javaPath = Join-Path $env:JAVA_HOME 'bin\java.exe'
}
$nodePath = (Get-Command node.exe).Source
Push-Location $projectRoot
try { & python scripts/mysql-runtime.py start; if ($LASTEXITCODE -ne 0) { throw 'Project MySQL is not ready' } } finally { Pop-Location }
$env:SPRING_PROFILES_ACTIVE = 'mysql'
$env:DB_URL = 'jdbc:mysql://127.0.0.1:' + $mysqlConfig.port + '/mail_system?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true&useSSL=false&maxAllowedPacket=67108864'
$env:DB_USERNAME = $mysqlConfig.username
$env:DB_PASSWORD = $mysqlConfig.password
$backendProcess = Start-Process -FilePath $javaPath -ArgumentList @('-Djava.net.preferIPv4Stack=true','-jar',('"' + $jarPath + '"')) -WorkingDirectory $backendDir -WindowStyle Hidden -RedirectStandardOutput (Join-Path $runtimeDir 'backend.stdout.log') -RedirectStandardError (Join-Path $runtimeDir 'backend.stderr.log') -PassThru
Remove-Item Env:MAIL_SUPER_ADMIN_PASSWORD -ErrorAction SilentlyContinue
$frontendProcess = Start-Process -FilePath $nodePath -ArgumentList @(('"' + $vitePath + '"'),'--host','127.0.0.1','--port','5173','--strictPort') -WorkingDirectory $frontendDir -WindowStyle Hidden -RedirectStandardOutput (Join-Path $runtimeDir 'frontend.stdout.log') -RedirectStandardError (Join-Path $runtimeDir 'frontend.stderr.log') -PassThru
@{ backend = $backendProcess.Id; frontend = $frontendProcess.Id; root = $projectRoot } | ConvertTo-Json | Set-Content -Encoding UTF8 (Join-Path $runtimeDir 'processes.json')
for ($readyAttempt = 0; $readyAttempt -lt 45; $readyAttempt++) {
    if ($backendProcess.HasExited -or $frontendProcess.HasExited) { throw 'A service exited during startup. Check data/*.log and run scripts/stop.ps1 before retrying.' }
    try {
        $health = Invoke-RestMethod -Uri 'http://127.0.0.1:8080/api/health' -TimeoutSec 1
        $web = Invoke-WebRequest -UseBasicParsing -Uri 'http://127.0.0.1:5173' -TimeoutSec 1
        if ($health.status -eq 'ok' -and $web.StatusCode -eq 200) { break }
    } catch { }
    Start-Sleep -Milliseconds 500
}
if ($readyAttempt -eq 45) { throw 'Startup readiness timeout. Check data/*.log.' }
Write-Output 'Started with project MySQL. Web: http://127.0.0.1:5173 ; API: http://127.0.0.1:8080/api/health ; SMTP: 127.0.0.1:2525'
Write-Output ('Logs: ' + $runtimeDir)
