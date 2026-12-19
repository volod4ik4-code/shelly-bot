@echo off
chcp 65001 >nul
cd /d "%~dp0"
set /p VER="Введи номер версії (Enter = поточна з маніфесту, напр. 1.2 або 1.3): "
powershell -ExecutionPolicy Bypass -File "%~dp0publish-update.ps1" -Version "%VER%"
echo.
pause
