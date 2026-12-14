@echo off
setlocal EnableExtensions
cd /d "%~dp0"

if not exist "target\classes\com\example\vault\Main.class" goto :build
if not exist "target\javafx" goto :build
if not exist "target\lib" goto :build
goto :run

:build
echo Building LocalVault...
call mvn -q -DskipTests package
if errorlevel 1 (
    echo.
    echo Build failed. Install JDK 17+ and Maven 3.9+ and make sure they are in PATH.
    pause
    exit /b 1
)

:run
set "JAVA_EXE=java"
if defined JAVA_HOME set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"

"%JAVA_EXE%" --module-path "target\javafx" --add-modules javafx.controls -cp "target\classes;target\lib\*" com.example.vault.Main
if errorlevel 1 (
    echo.
    echo LocalVault exited with an error.
    pause
)
exit /b %ERRORLEVEL%
