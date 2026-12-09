@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\start.ps1" -SkipBuild %*
set "mailExit=%ERRORLEVEL%"
if not "%mailExit%"=="0" echo Startup failed. See the message above and data logs. For a full build use the build-and-start entry.
if not defined MAIL_SCRIPT_NO_PAUSE pause
exit /b %mailExit%
