@echo off
setlocal EnableExtensions DisableDelayedExpansion
set "QLM_JAVA=java.exe"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "QLM_JAVA=%JAVA_HOME%\bin\java.exe"
if not exist "%~dp0qianlimu-account.jar" (
  echo QianLiMu - qianlimu-account.jar was not found.
  pause
  exit /b 1
)
echo QianLiMu - Local preview / Java 21
echo http://127.0.0.1:18581/
echo.
"%QLM_JAVA%" -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=2 -Xms48m -Xmx256m -jar "%~dp0qianlimu-account.jar" --local-preview
set "QLM_EXIT=%ERRORLEVEL%"
if not "%QLM_EXIT%"=="0" (
  echo.
  echo Please check Java 21 and make sure port 18581 is available.
  pause
)
exit /b %QLM_EXIT%
