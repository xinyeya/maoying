@echo off
setlocal EnableExtensions

rem Run from the Android project root, regardless of where the file was opened.
cd /d "%~dp0"

set "OUTPUT_DIR=%CD%\app\build\outputs\apk\release"
set "APK_PATH=%OUTPUT_DIR%\app-release.apk"

echo.
echo [1/3] Checking build environment...

if not exist "%CD%\gradlew.bat" (
    echo ERROR: gradlew.bat was not found.
    echo Put this file in the Android project root, next to gradlew.bat.
    goto :failed
)

rem An invalid JAVA_HOME prevents Gradle from using Java from PATH.
if defined JAVA_HOME if not exist "%JAVA_HOME%\bin\java.exe" (
    echo WARNING: JAVA_HOME is invalid and will be ignored for this run.
    set "JAVA_HOME="
)

if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" (
    set "PATH=%JAVA_HOME%\bin;%PATH%"
)

where java.exe >nul 2>&1
if errorlevel 1 (
    echo ERROR: Java was not found.
    echo Install JDK 17 and enable both JAVA_HOME and Add to PATH.
    goto :failed
)

echo [2/3] Building signed Release APK...
echo.
call "%CD%\gradlew.bat" assembleRelease --console=plain --warning-mode=none
if errorlevel 1 goto :build_failed

if not exist "%APK_PATH%" (
    echo.
    echo ERROR: Gradle completed, but app-release.apk was not found.
    echo Expected: %APK_PATH%
    goto :failed
)

echo.
echo [3/3] BUILD SUCCESSFUL
for %%F in ("%APK_PATH%") do (
    echo APK: %%~fF
    echo Size: %%~zF bytes
)

echo.
echo Opening the APK output folder...
start "" explorer.exe /select,"%APK_PATH%"
echo.
pause
exit /b 0

:build_failed
echo.
echo BUILD FAILED. Review the error messages above.

:failed
echo.
pause
exit /b 1
