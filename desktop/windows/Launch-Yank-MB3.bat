@echo off
setlocal
set "APP=%~dp0..\yank-mb3.py"
if /i "%~1"=="--smoke-test" (
    pyw "%APP%" --smoke-test
    exit /b %errorlevel%
)
where pyw >nul 2>nul
if not errorlevel 1 (
    start "" pyw "%APP%"
    exit /b 0
)
where pythonw >nul 2>nul
if not errorlevel 1 (
    start "" pythonw "%APP%"
    exit /b 0
)
echo Python with PyQt6 is required. Install dependencies with:
echo python -m pip install -r requirements.txt
pause
