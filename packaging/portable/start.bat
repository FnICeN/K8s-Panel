@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"
title K8s Panel

rem ---- Settings (edit here if needed) ----
set PANEL_PORT=8080
set JAVA_OPTS=-Xms128m -Xmx512m -Dfile.encoding=UTF-8 -Duser.timezone=Asia/Shanghai
rem -----------------------------------------

if not exist "runtime\bin\java.exe" (
    echo [ERROR] runtime\bin\java.exe not found. Please extract the whole zip before running.
    pause
    exit /b 1
)

rem Refuse to start twice on the same port.
netstat -ano | findstr /R /C:":%PANEL_PORT% .*LISTENING" >nul
if not errorlevel 1 (
    echo [ERROR] Port %PANEL_PORT% is already in use. Is K8s Panel already running?
    echo         Change PANEL_PORT in start.bat or close the other program.
    pause
    exit /b 1
)

if not exist "data\audit-reports" mkdir "data\audit-reports"
if not exist "logs" mkdir "logs"

echo Starting K8s Panel on http://localhost:%PANEL_PORT% ...
echo Close this window (or press Ctrl+C) to stop it. Logs: logs\panel.log
echo.

rem Open the browser once the backend answers its health check.
start "" /b powershell -NoProfile -Command "for($i=0;$i -lt 90;$i++){try{Invoke-WebRequest -UseBasicParsing -TimeoutSec 2 http://127.0.0.1:%PANEL_PORT%/api/health/ | Out-Null; Start-Process http://localhost:%PANEL_PORT%/; break}catch{Start-Sleep 1}}"

"runtime\bin\java.exe" %JAVA_OPTS% -jar "app\panel.jar" --spring.profiles.active=portable --server.port=%PANEL_PORT%

echo.
echo K8s Panel has stopped. Check logs\panel.log if this was unexpected.
pause
