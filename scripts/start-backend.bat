@echo off
chcp 65001 >nul
setlocal
title 留光 - 后端
cd /d "%~dp0..\backend"

if not exist ".venv\Scripts\python.exe" (
  echo [错误] 找不到 backend\.venv\Scripts\python.exe
  echo 请先按 README 的说明创建虚拟环境并装依赖。
  pause
  exit /b 1
)

netstat -ano | findstr /r /c:":8000 .*LISTENING" >nul
if not errorlevel 1 (
  echo 8000 端口已经有程序在跑，可能后端已经启动了。
  echo 先访问 http://127.0.0.1:8000/api/health 看看是不是 ok。
  pause
  exit /b 0
)

echo ============================================
echo   留光 后端   http://127.0.0.1:8000
echo   接口文档    http://127.0.0.1:8000/api/docs
echo   关掉这个窗口或按 Ctrl+C 即可停止
echo ============================================
echo.

".venv\Scripts\python.exe" -m uvicorn app.main:app --reload --host 0.0.0.0 --port 8000

echo.
echo 后端已退出（退出码 %errorlevel%）。
pause