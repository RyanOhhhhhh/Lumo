@echo off
cd /d "%~dp0"
python.exe -B cloud_restore.py
if errorlevel 1 pause
