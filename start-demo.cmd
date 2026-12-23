@echo off
setlocal
cd /d "%~dp0"
set "JAVACMD=java.exe"
if defined JAVA_HOME set "JAVACMD=%JAVA_HOME%\bin\java.exe"
for /d %%d in ("%USERPROFILE%\.jdks\ms-21*" "%ProgramFiles%\Java\jdk-21*" "%ProgramFiles%\Eclipse Adoptium\jdk-21*") do if exist "%%d\bin\java.exe" set "JAVACMD=%%d\bin\java.exe"
if not exist "ledgerflow.jar" (
  echo Missing ledgerflow.jar. Build the project with Maven first.
  pause
  exit /b 1
)
echo Open http://127.0.0.1:8097 after startup. Ctrl+C stops the server.
"%JAVACMD%" -Xmx512m -jar "ledgerflow.jar" "--server.address=127.0.0.1" "--server.port=8097"
if errorlevel 1 pause
