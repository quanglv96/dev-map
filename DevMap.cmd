@echo off
rem DevMap without a terminal window: icon in the system tray, log in %USERPROFILE%\.devmap\logs\devmap.log (FR-69).
rem A second run only opens the browser (FR-68). To watch the log use DevMap-console.cmd.
rem Not in bin\: Windows names ignore case, so this file would replace the CLI launcher bin\devmap.cmd.
set "DEVMAP_JAR=%~dp0target\devmap.jar"
if not exist "%DEVMAP_JAR%" set "DEVMAP_JAR=%~dp0bin\devmap.jar"
where javaw >nul 2>nul || (echo Chua co Java 17+ trong PATH. & pause & exit /b 1)
rem The launcher picks the version chosen in the tab "devmap tu phat trien" (setup.cmd installs it); without it this build runs.
set "DEVMAP_LAUNCHER=%USERPROFILE%\.devmap\launcher\launcher.jar"
if exist "%DEVMAP_LAUNCHER%" (
  start "" javaw %DEVMAP_OPTS% -Xmx64m "-Ddevmap.fallback=%DEVMAP_JAR%" -jar "%DEVMAP_LAUNCHER%" serve --background %*
) else (
  start "" javaw %DEVMAP_OPTS% -jar "%DEVMAP_JAR%" serve --background %*
)
