@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\cloud-tunnel.ps1" -Stop %*
set "mailExit=%ERRORLEVEL%"
if not defined MAIL_SCRIPT_NO_PAUSE pause
exit /b %mailExit%
