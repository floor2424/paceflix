@echo off
setlocal
set "WIN_DIR=%~dp0"
set "APP_DIR=%WIN_DIR%.."
for %%I in ("%APP_DIR%") do set "APP_DIR=%%~fI"

echo Installing PaceFlix Python dependencies...
where py >nul 2>nul
if %errorlevel%==0 (
    py -3.12 -m pip install --upgrade -r "%WIN_DIR%requirements-windows.txt"
    if errorlevel 1 py -3 -m pip install --upgrade -r "%WIN_DIR%requirements-windows.txt"
) else (
    python -m pip install --upgrade -r "%WIN_DIR%requirements-windows.txt"
)
if errorlevel 1 (
    echo Failed to install dependencies. Make sure Python 3.12 is installed and on PATH.
    pause
    exit /b 1
)

echo Creating Desktop and Start Menu shortcuts...
powershell -NoProfile -ExecutionPolicy Bypass -Command ^
  "$ws = New-Object -ComObject WScript.Shell; " ^
  "$target = 'pythonw.exe'; " ^
  "$args = '\"%APP_DIR%\paceflix.py\"'; " ^
  "$icon = '%APP_DIR%\windows\paceflix.ico'; " ^
  "foreach ($lnkPath in @(" ^
  "  [IO.Path]::Combine([Environment]::GetFolderPath('Desktop'), 'PaceFlix.lnk')," ^
  "  [IO.Path]::Combine([Environment]::GetFolderPath('Programs'), 'PaceFlix.lnk')" ^
  ")) { " ^
  "  $s = $ws.CreateShortcut($lnkPath); " ^
  "  $s.TargetPath = $target; $s.Arguments = $args; $s.WorkingDirectory = '%APP_DIR%'; " ^
  "  if (Test-Path $icon) { $s.IconLocation = $icon }; " ^
  "  $s.Description = 'PaceFlix — One Pace, Muhn Pace, One Piece & Manga'; $s.Save() " ^
  "}"

echo Installed PaceFlix! Launch from your Desktop or Start Menu.
pause
