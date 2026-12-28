@echo off
title VirtualDesktopVR - Windows Host
cd /d "%~dp0python-host"
python -c "import mss, PIL" >nul 2>&1
if errorlevel 1 (
    echo Installing lightweight capture dependencies ^(mss, Pillow^)...
    python -m pip install -r requirements.txt
)
python vdvr_host.py
pause
