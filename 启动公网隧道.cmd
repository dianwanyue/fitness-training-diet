@echo off
setlocal EnableExtensions
cd /d "%~dp0"
title 循练 FTDMS 公网隧道
set "ROOT=%~dp0"
set "TOKEN_FILE=%ROOT%cloudflared-token.txt"
set "CF="
if exist "D:\DevEnv\tool\cloudflared\cloudflared.exe" set "CF=D:\DevEnv\tool\cloudflared\cloudflared.exe"
if not defined CF for /f "delims=" %%i in ('where cloudflared.exe 2^>nul') do if not defined CF set "CF=%%i"
if not defined CF (
  echo [错误] 未找到 cloudflared.exe。请安装 cloudflared 并加入 PATH，或放到 D:\DevEnv\tool\cloudflared\cloudflared.exe。
  goto :fail
)
if not exist "%TOKEN_FILE%" (
  echo [错误] 未找到 token 文件: %TOKEN_FILE%
  echo         请把 Cloudflare Zero Trust 隧道页面的 token 以单行写入该文件。
  goto :fail
)
set "CF_TOKEN="
set /p CF_TOKEN=<"%TOKEN_FILE%"
if not defined CF_TOKEN (
  echo [错误] token 文件为空。
  goto :fail
)
tasklist /FI "IMAGENAME eq cloudflared.exe" 2>nul | findstr /I "cloudflared.exe" >nul
if not errorlevel 1 (
  echo [提示] 检测到 cloudflared 已在运行，跳过启动。如需重连请先结束 cloudflared.exe 后重试。
  goto :ok
)
echo 正在启动 Cloudflare 隧道连接器（后台最小化窗口）...
start "FTDMS Tunnel" /min "%CF%" tunnel run --token %CF_TOKEN% --protocol http2
echo 已启动。固定公网入口: https://api.yikang666.top/api/v1
echo 提示: 本机网络需能访问 region*.v2.argotunnel.com:7844；校园网通常不通，可切手机热点。
:ok
if /i not "%~1"=="/nopause" pause
exit /b 0
:fail
if /i not "%~1"=="/nopause" pause
exit /b 1
