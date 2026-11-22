@echo off
rem Liuguang dev environment launcher (double-click friendly).
rem   start.cmd            start backend + frontend
rem   start.cmd -Restart   stop then start
rem   start.cmd -Stop      stop both
rem   start.cmd -Status    show status only
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0start.ps1" %*
