@echo off
rem SD-27: DevMap does not open any more: go back to the version before and start it. Works without DevMap.
set "DEVMAP_LAUNCHER=%USERPROFILE%\.devmap\launcher\launcher.jar"
if not exist "%DEVMAP_LAUNCHER%" (echo Chua cai bo khoi dong: chay setup.cmd. & pause & exit /b 1)
set "DEVMAP_JAR=%~dp0target\devmap.jar"
if not exist "%DEVMAP_JAR%" set "DEVMAP_JAR=%~dp0bin\devmap.jar"
java %DEVMAP_OPTS% -Xmx64m "-Ddevmap.fallback=%DEVMAP_JAR%" -jar "%DEVMAP_LAUNCHER%" rollback serve %*
pause
