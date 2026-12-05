@echo off
REM Build the APK with the bundled toolchain (.toolchain/), no system JDK/SDK required.
REM Usage: build-apk.bat :app:assembleRelease   |   :app:testDebugUnitTest
setlocal
set ROOT=%~dp0..

for /d %%D in ("%ROOT%\.toolchain\jdk\jdk-*") do set JAVA_HOME=%%D
set ANDROID_HOME=%ROOT%\.toolchain\android-sdk
set ANDROID_SDK_ROOT=%ANDROID_HOME%
set ANDROID_USER_HOME=%ROOT%\.toolchain\android-user
set GRADLE_USER_HOME=%ROOT%\.toolchain\gradle-home
set PATH=%JAVA_HOME%\bin;%PATH%

if not defined JAVA_HOME (
  echo [x] .toolchain\jdk not found. Run first: node tools\fetch-toolchain.mjs
  exit /b 1
)

cd /d %~dp0
call "%ROOT%\.toolchain\gradle-8.9\bin\gradle.bat" %* --no-daemon
set BUILD_RESULT=%errorlevel%
REM 出包成功后打印手测清单：视觉与触控验证交给人在手机上做
if "%BUILD_RESULT%"=="0" if /i "%~1"==":app:assembleRelease" node "%ROOT%\tools\checklist.mjs"
exit /b %BUILD_RESULT%
