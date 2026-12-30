@echo off
setlocal EnableExtensions
cd /d "%~dp0"
title 循练 FTDMS 后端启动器

set "ROOT=%~dp0"
set "JAR=%ROOT%backend\target\ftdms-backend-1.0.0.jar"
set "JAVA="
if exist "D:\DevEnv\java\jdk-17\bin\java.exe" set "JAVA=D:\DevEnv\java\jdk-17\bin\java.exe"
if not defined JAVA if exist "D:\DevEnv\java\jdk-21\bin\java.exe" set "JAVA=D:\DevEnv\java\jdk-21\bin\java.exe"
if not defined JAVA set "JAVA=java"
if not defined JWT_SECRET set "JWT_SECRET=ftdms-local-demo-jwt-secret-key-0123456789-2026"

rem ---------- 0. 本机私有环境变量（backend\data\local-env.cmd，已在 .gitignore 中，可配置 AI_MODE / AI_API_KEY / CORS_ALLOWED_ORIGINS 等） ----------
if exist "%ROOT%backend\data\local-env.cmd" call "%ROOT%backend\data\local-env.cmd"

echo ============================================
echo   循练 FTDMS 后端一键启动
echo   本机 API: http://127.0.0.1:8080/api/v1
echo   公网 API: https://api.yikang666.top/api/v1 (内置固定域名)
echo   AI 服务:  Ollama CUDA + qwen3:4b (11434)
echo ============================================
echo.

rem ---------- 1. 数据库检查 ----------
if defined DB_URL goto :db_external
netstat -ano | findstr /R /C:":3306 .*LISTENING" >nul
if errorlevel 1 (
  echo [错误] 未检测到 MySQL 3306 端口；如使用远程数据库，请先设置 DB_URL 环境变量。
  goto :fail
)
echo [1/4] MySQL 3306 已监听。
goto :ollama

:db_external
echo [1/4] 使用外部数据库 DB_URL=%DB_URL%

:ollama
rem ---------- 2. Ollama (CUDA，可选) ----------
set "OLLAMA_EXE=D:\DevEnv\tool\ollama\ollama.exe"
curl.exe -s -m 2 http://127.0.0.1:11434/api/tags | findstr /C:"qwen3" >nul
if not errorlevel 1 (
  echo [2/4] Ollama GPU 服务已就绪，跳过启动。
  goto :ollama_ready
)
if not exist "%OLLAMA_EXE%" (
  echo [2/4] 未找到 Ollama，跳过启动（AI 报告走降级路径，不影响其他功能）。
  goto :ollama_ready
)
echo [2/4] 正在以 CUDA 模式启动 Ollama ...
taskkill /F /IM "ollama app.exe" >nul 2>&1
taskkill /F /IM "ollama.exe" >nul 2>&1
ping -n 2 127.0.0.1 >nul
set "OLLAMA_VULKAN=0"
set "OLLAMA_LLM_LIBRARY=cuda_v12"
set "OLLAMA_IGPU_ENABLE=0"
if not defined OLLAMA_MODELS set "OLLAMA_MODELS=C:/Users/Administrator/.ollama/models"
start "FTDMS Ollama (CUDA)" /min "%OLLAMA_EXE%" serve
set "N=0"
:wait_ollama
curl.exe -s -m 1 http://127.0.0.1:11434/api/tags | findstr /C:"qwen3" >nul
if not errorlevel 1 goto :ollama_ready
set /a N+=1
if %N% GEQ 20 (
  echo [警告] Ollama 未在 20 秒内就绪，AI 报告可能降级。
  goto :ollama_ready
)
ping -n 2 127.0.0.1 >nul
goto :wait_ollama
:ollama_ready

rem ---------- 3. 后端 ----------
netstat -ano | findstr /R /C:":8080 .*LISTENING" >nul
if not errorlevel 1 (
  echo [3/4] 8080 端口已在监听，后端可能已在运行，跳过启动。
  goto :tunnel
)
if not exist "%JAR%" (
  echo [错误] 未找到后端 jar: %JAR%
  echo        请先在 backend 目录执行 mvn -DskipTests package。
  goto :fail
)
echo [3/4] 正在启动后端 Spring Boot ...
start "FTDMS Backend" cmd /k "cd /d %ROOT%backend && set JWT_SECRET=%JWT_SECRET% && %JAVA% -jar %JAR%"
set "N=0"
:wait_backend
set "CODE="
for /f "delims=" %%c in ('curl.exe -s -m 2 -o nul -w "%%{http_code}" http://127.0.0.1:8080/api/v1/users/me 2^>nul') do set "CODE=%%c"
if "%CODE%"=="401" goto :backend_ready
set /a N+=1
if %N% GEQ 45 (
  echo [警告] 45 秒内未检测到后端响应，请查看 FTDMS Backend 窗口日志。
  goto :fail
)
ping -n 2 127.0.0.1 >nul
goto :wait_backend
:backend_ready
echo       后端已就绪: http://127.0.0.1:8080/api/v1

:tunnel
rem ---------- 4. Cloudflare 公网隧道（任意主机均可挂到固定域名） ----------
set "TOKEN_FILE=%ROOT%cloudflared-token.txt"
set "CF="
if exist "D:\DevEnv\tool\cloudflared\cloudflared.exe" set "CF=D:\DevEnv\tool\cloudflared\cloudflared.exe"
if not defined CF for /f "delims=" %%i in ('where cloudflared.exe 2^>nul') do if not defined CF set "CF=%%i"
if not exist "%TOKEN_FILE%" (
  echo [4/4] 未找到 cloudflared-token.txt，跳过公网隧道（仅本机/局域网可访问）。
  goto :ready
)
if not defined CF (
  echo [4/4] 未找到 cloudflared.exe，跳过公网隧道（仅本机/局域网可访问）。
  goto :ready
)
tasklist /FI "IMAGENAME eq cloudflared.exe" 2>nul | findstr /I "cloudflared.exe" >nul
if not errorlevel 1 (
  echo [4/4] Cloudflare 隧道已在运行，跳过启动。
  goto :ready
)
set "CF_TOKEN="
set /p CF_TOKEN=<"%TOKEN_FILE%"
if not defined CF_TOKEN (
  echo [4/4] cloudflared-token.txt 为空，跳过公网隧道。
  goto :ready
)
echo [4/4] 正在启动 Cloudflare 隧道连接器 ...
start "FTDMS Tunnel" /min "%CF%" tunnel run --token %CF_TOKEN% --protocol http2
echo       隧道连接器已启动，指向固定公网入口 https://api.yikang666.top/api/v1

:ready
echo.
echo 启动完成。后端窗口、Ollama 与隧道连接器请保持运行；关闭本启动器窗口不影响服务。
echo 客户端（APK）已内置服务器地址 https://api.yikang666.top/api/v1，无需手动填写。
echo 注意：隧道连接器需要本机网络能访问 region*.v2.argotunnel.com:7844
echo       （校园网通常不通，可切手机热点；在云服务器上运行一般不受限）。
if /i not "%~1"=="/nopause" pause
exit /b 0

:fail
echo.
if /i not "%~1"=="/nopause" pause
exit /b 1
