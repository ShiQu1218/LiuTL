@echo off
setlocal EnableExtensions EnableDelayedExpansion

rem Run the local translation API without Docker.
rem First run creates server\.venv, installs runtime dependencies, and copies .env.
set "ROOT_DIR=%~dp0"
set "SERVER_DIR=%ROOT_DIR%server"
set "VENV_PY=%SERVER_DIR%\.venv\Scripts\python.exe"
set "CHECK_ONLY=0"
set "GUI_MODE=0"

if /I "%~1"=="--check" set "CHECK_ONLY=1"
if /I "%~1"=="--gui" set "GUI_MODE=1"

if not exist "%SERVER_DIR%\pyproject.toml" (
    echo [ERROR] server\pyproject.toml was not found.
    goto :failed
)

pushd "%SERVER_DIR%" || goto :failed

if not exist "%VENV_PY%" (
    where py >nul 2>nul
    if not errorlevel 1 (
        set "PYTHON_BOOTSTRAP=py -3"
    ) else (
        where python >nul 2>nul
        if errorlevel 1 (
            echo [ERROR] Python 3.11 or newer was not found.
            echo Install Python, then run this file again.
            goto :failed_popd
        )
        set "PYTHON_BOOTSTRAP=python"
    )

    !PYTHON_BOOTSTRAP! -c "import sys; raise SystemExit(0 if sys.version_info >= (3, 11) else 1)"
    if errorlevel 1 (
        echo [ERROR] Python 3.11 or newer is required.
        goto :failed_popd
    )

    echo Creating Python virtual environment...
    !PYTHON_BOOTSTRAP! -m venv .venv
    if errorlevel 1 goto :failed_popd
)

"%VENV_PY%" -c "import sys; raise SystemExit(0 if sys.version_info >= (3, 11) else 1)"
if errorlevel 1 (
    echo [ERROR] server\.venv does not contain Python 3.11 or newer.
    echo Delete server\.venv and run this file again.
    goto :failed_popd
)

rem Reinstall only when pyproject.toml changed, so later starts work offline.
set "INSTALL_TARGET=."
set "INSTALL_STAMP=.venv\installed-base.toml"
if "%GUI_MODE%"=="1" (
    set "INSTALL_TARGET=.[chatgpt-web]"
    set "INSTALL_STAMP=.venv\installed-gui.toml"
)
fc /b pyproject.toml "%INSTALL_STAMP%" >nul 2>nul
if errorlevel 1 (
    echo Installing server dependencies...
    "%VENV_PY%" -m pip install --disable-pip-version-check --quiet -e "%INSTALL_TARGET%"
    if errorlevel 1 goto :failed_popd
    copy /y pyproject.toml "%INSTALL_STAMP%" >nul
)

if not exist ".env" (
    copy /y ".env.example" ".env" >nul
    if errorlevel 1 goto :failed_popd
    echo Created server\.env from the safe loopback default.
    echo For phone access, keep APP_HOST=127.0.0.1, set API_BEARER_TOKEN,
    echo set API_EXPOSURE_HOST to this host's full MagicDNS name,
    echo and enable TAILSCALE_SERVE_ENABLED in server\.env.
)

if "%CHECK_ONLY%"=="1" (
    "%VENV_PY%" -c "from app.config import Settings; from app.startup_diagnostics import require_bind_host_available,startup_diagnostics; s=Settings(); print(*startup_diagnostics(s.app_host,s.app_port,exposure_host=s.api_exposure_host,tailscale_serve_enabled=s.tailscale_serve_enabled),sep='\n'); require_bind_host_available(s.app_host)"
    if errorlevel 1 goto :failed_popd
    echo Startup prerequisites are ready.
    goto :done_popd
)

if "%GUI_MODE%"=="1" (
    set "VENV_PYW=%SERVER_DIR%\.venv\Scripts\pythonw.exe"
    if not exist "!VENV_PYW!" set "VENV_PYW=%VENV_PY%"
    start "" "!VENV_PYW!" -m app.backend_control
    if errorlevel 1 goto :failed_popd
    goto :done_popd
)

echo.
echo Load qwen3.5-9b and start LM Studio Local Server before requesting /ready.
echo Press Ctrl+C to stop the API.
echo.
"%VENV_PY%" -m app
if errorlevel 1 goto :failed_popd

:done_popd
popd
endlocal
exit /b 0

:failed_popd
popd

:failed
echo.
echo Server startup stopped with an error.
pause
endlocal
exit /b 1
