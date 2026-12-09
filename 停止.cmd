@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\stop.ps1" -IncludeDatabase %*
set "mailExit=%ERRORLEVEL%"
if not "%mailExit%"=="0" echo Shutdown failed. See the message above. No unverified process will be stopped.
if not defined MAIL_SCRIPT_NO_PAUSE pause
exit /b %mailExit%
