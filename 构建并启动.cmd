@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\start.ps1" %*
set "mailExit=%ERRORLEVEL%"
if not "%mailExit%"=="0" echo Build or startup failed. See the message above and data logs.
if not defined MAIL_SCRIPT_NO_PAUSE pause
exit /b %mailExit%
