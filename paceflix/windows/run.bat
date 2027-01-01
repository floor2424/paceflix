@echo off
setlocal
cd /d "%~dp0\.."
where py >nul 2>nul
if %errorlevel%==0 (
    py -3.12 paceflix.py %*
    if %errorlevel%==0 exit /b 0
    py -3 paceflix.py %*
    exit /b %errorlevel%
)
python paceflix.py %*
