@echo off
setlocal EnableExtensions
cd /d "%~dp0"

where node >nul 2>nul
if errorlevel 1 (
    echo Node.js 22+ not found. Install it from https://nodejs.org/ and try again.
    pause
    exit /b 1
)

if not exist "node_modules" (
    echo Installing dependencies...
    call npm.cmd install --no-audit --no-fund
    if errorlevel 1 (
        echo.
        echo npm install failed.
        pause
        exit /b 1
    )
)

call npm.cmd start
if errorlevel 1 (
    echo.
    echo LocalVault exited with an error.
    pause
)
exit /b %ERRORLEVEL%
