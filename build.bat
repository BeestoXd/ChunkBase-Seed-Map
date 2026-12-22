@echo off
title Building SeedBase Mod (Fabric)
echo ========================================================
echo             SeedBase Mod - Build Script
echo ========================================================
echo.

:: Ensure we are in the script directory
cd /d "%~dp0"

:: Check if gradlew.bat exists
if not exist "gradlew.bat" (
    echo [ERROR] gradlew.bat not found in "%~dp0"!
    echo Please make sure this file is placed in the project root directory.
    goto :error
)

echo [1/3] Checking Java environment...
java -version >nul 2>&1
if %errorlevel% neq 0 (
    echo [ERROR] Java is not installed or not added to your system PATH!
    echo Minecraft 26.4.1 modding requires Java 25 or higher.
    goto :error
)
echo  - Java environment detected.
echo.

echo [2/3] Building SeedBase Fabric JAR...
echo  - Command: gradlew.bat build
echo.

call gradlew.bat build --no-daemon
if %errorlevel% neq 0 (
    echo.
    echo [ERROR] Build failed! Please inspect the Gradle compiler errors above.
    goto :error
)

echo.
echo [3/3] Build completed successfully!
echo ========================================================
echo Output JAR location:
if exist "build\libs" (
    dir /b "build\libs\*.jar" 2>nul
    echo.
    echo Full folder path: %~dp0build\libs\
) else (
    echo build\libs\ folder created.
)
echo ========================================================
echo Copy the generated .jar file into your .minecraft\mods folder.
echo.
goto :end

:error
echo.
echo ========================================================
echo Build terminated with errors.
echo ========================================================

:end
pause
