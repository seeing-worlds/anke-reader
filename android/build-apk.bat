@echo off
REM Build the APK with the bundled toolchain (.toolchain/), no system JDK/SDK required.
REM Usage: build-apk.bat :app:assembleRelease   |   :app:testDebugUnitTest
setlocal
set ROOT=%~dp0..

REM Toolchain root: ANKE_TOOLCHAIN env > toolchain.path file (local only) > in-repo .toolchain/
if not defined ANKE_TOOLCHAIN if exist "%ROOT%\toolchain.path" set /p ANKE_TOOLCHAIN=<"%ROOT%\toolchain.path"
if not defined ANKE_TOOLCHAIN set ANKE_TOOLCHAIN=%ROOT%\.toolchain
if not exist "%ANKE_TOOLCHAIN%\jdk" (
  echo [x] toolchain not found: %ANKE_TOOLCHAIN%
  echo     install once: node tools\bootstrap\fetch-toolchain.mjs  ^&^&  node tools\bootstrap\fetch-sdk.mjs
  echo     or set ANKE_TOOLCHAIN to an existing toolchain directory
  exit /b 1
)

for /d %%D in ("%ANKE_TOOLCHAIN%\jdk\jdk-*") do set JAVA_HOME=%%D
set ANDROID_HOME=%ANKE_TOOLCHAIN%\android-sdk
set ANDROID_SDK_ROOT=%ANDROID_HOME%
set ANDROID_USER_HOME=%ANKE_TOOLCHAIN%\android-user
set GRADLE_USER_HOME=%ANKE_TOOLCHAIN%\gradle-home
set PATH=%JAVA_HOME%\bin;%PATH%

if not defined JAVA_HOME (
  echo [x] JDK not found under %ANKE_TOOLCHAIN%\jdk
  exit /b 1
)

cd /d %~dp0
call "%ANKE_TOOLCHAIN%\gradle-8.9\bin\gradle.bat" %* --no-daemon
set BUILD_RESULT=%errorlevel%
REM 出包成功后打印手测清单：视觉与触控验证交给人在手机上做
set BETA_ARG=
echo %* | findstr /i "\-Pbeta" >nul && set BETA_ARG=--beta
if "%BUILD_RESULT%"=="0" if /i "%~1"==":app:assembleRelease" node "%ROOT%\tools\release\checklist.mjs" %BETA_ARG%
exit /b %BUILD_RESULT%
