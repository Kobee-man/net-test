param([switch]$SkipBuild)
$ErrorActionPreference = 'Stop'
# Build before collecting production bootstrap credentials so test JVMs never inherit them.
if (-not $SkipBuild) {
    Push-Location (Join-Path $PSScriptRoot '../backend')
    try { & mvn.cmd -B -ntp package; if ($LASTEXITCODE -ne 0) { throw 'Backend verification failed' } } finally { Pop-Location }
    Push-Location (Join-Path $PSScriptRoot '../frontend')
    try {
        & npm.cmd ci; if ($LASTEXITCODE -ne 0) { throw 'npm ci failed' }
        & npm.cmd run build; if ($LASTEXITCODE -ne 0) { throw 'Frontend build failed' }
    } finally { Pop-Location }
}
# No default password, command-line secret or credential file. Values live only in this launch environment.
$bootstrapEmail = Read-Host 'New dedicated super-admin local email (example: sysroot@campus.test)'
$bootstrapSecurePassword = Read-Host 'Super-admin password (8+ characters, <=72 UTF-8 bytes)' -AsSecureString
$bootstrapPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($bootstrapSecurePassword)
try {
    $bootstrapPassword = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bootstrapPointer)
    if ($bootstrapPassword.Length -lt 8 -or [Text.Encoding]::UTF8.GetByteCount($bootstrapPassword) -gt 72) {
        throw 'Password must contain at least 8 characters and at most 72 UTF-8 bytes.'
    }
    $env:MAIL_SUPER_ADMIN_EMAIL = $bootstrapEmail
    $env:MAIL_SUPER_ADMIN_PASSWORD = $bootstrapPassword
    & (Join-Path $PSScriptRoot 'start.ps1') -SkipBuild
} finally {
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bootstrapPointer)
    $bootstrapSecurePassword.Dispose()
    $bootstrapPassword = $null
    Remove-Item Env:MAIL_SUPER_ADMIN_EMAIL -ErrorAction SilentlyContinue
    Remove-Item Env:MAIL_SUPER_ADMIN_PASSWORD -ErrorAction SilentlyContinue
}
