@echo off
rem Windows functional verification (prepared; not yet run on a Windows host).
rem   tools\windows-verify.cmd <jdk21-home> <jdk25-home>
rem Writes evidence\m8\windows\verify-jdk21.txt and verify-jdk25.txt. Docker-dependent tests skip without Docker.
setlocal
if "%~2"=="" (echo usage: tools\windows-verify.cmd ^<jdk21-home^> ^<jdk25-home^> & exit /b 2)
if not exist evidence\m8\windows mkdir evidence\m8\windows
for %%J in ("%~1" "%~2") do (
  set "JAVA_HOME=%%~J"
  call :run "%%~J"
)
exit /b 0
:run
set "JAVA_HOME=%~1"
for /f "tokens=3" %%v in ('"%JAVA_HOME%\bin\java" -version 2^>^&1 ^| findstr /i "version"') do set "JV=%%~v"
echo === JDK %JV% (%JAVA_HOME%) > evidence\m8\windows\verify-jdk%JV:~0,2%.txt
ver >> evidence\m8\windows\verify-jdk%JV:~0,2%.txt
call mvnw.cmd -B -ntp verify >> evidence\m8\windows\verify-jdk%JV:~0,2%.txt 2>&1
echo exit %ERRORLEVEL% >> evidence\m8\windows\verify-jdk%JV:~0,2%.txt
exit /b 0
