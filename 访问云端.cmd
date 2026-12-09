@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\cloud-tunnel.ps1" %*
set "mailExit=%ERRORLEVEL%"
if "%mailExit%"=="0" echo Open https://127.0.0.1:18443 in your browser. Cloud data is separate from local data.
if not defined MAIL_SCRIPT_NO_PAUSE pause
exit /b %mailExit%
