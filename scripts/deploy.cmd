@echo off
rem Installs and starts LanFrame on the connected tablet (USB debugging on).
rem Usage (cmd or PowerShell):  scripts\deploy.cmd            -> dist\lanframe-debug.apk
rem                             scripts\deploy.cmd path\to.apk
rem ADB defaults to C:\platform-tools\adb.exe; override with: set ADB=...
if "%ADB%"=="" set ADB=C:\platform-tools\adb.exe
set APK=%~1
if "%APK%"=="" set APK=%~dp0..\dist\lanframe-debug.apk

"%ADB%" start-server
"%ADB%" devices
"%ADB%" install -r "%APK%" || goto :err
"%ADB%" shell am force-stop app.lanframe
"%ADB%" shell am start -n app.lanframe/.MainActivity
echo Done.
goto :eof

:err
echo Install failed. Check that the tablet shows up in "adb devices" with status "device".
exit /b 1
