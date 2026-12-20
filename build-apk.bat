@echo off
@chcp 949 >nul
setlocal EnableExtensions EnableDelayedExpansion
cd /d "%~dp0" || goto error
if /i "%~1"=="--help" goto help
where.exe powershell.exe >nul 2>&1 || goto error
if not exist "%~dp0scripts\Build-Local.ps1" goto error
set "ARG="
if /i "%~1"=="--check" set "ARG=-Check"
powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "%~dp0scripts\Build-Local.ps1" %ARG%
if errorlevel 1 goto error
if /i "%~1"=="--check" exit /b 0
echo [OK] 설치 파일이 dist\Cardfolio.apk 에 준비되었습니다.
if /i not "%~1"=="--ci" pause
exit /b 0
:help
echo build-apk.bat [--help ^| --check ^| --ci]
echo --check   JDK, Android SDK, Gradle 환경을 확인합니다.
echo --ci      빌드 후 사용자 입력을 기다리지 않습니다.
exit /b 0
:error
echo [오류] 빌드하지 못했습니다. 위 메시지와 README.md의 준비 사항을 확인하세요.
if /i not "%~1"=="--ci" pause
exit /b 1
