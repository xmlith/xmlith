@echo off
rem xmlith launcher (Windows cmd). Runs io.github.xmlith.cli.Main with every jar of the lib directory on the classpath.
rem
rem Environment:
rem   XMLITH_HOME  installation directory containing lib\ (default: the parent of this script's directory)
rem   JAVA_HOME    JDK/JRE to use (default: java on PATH); Java 21 or later
rem   JAVA_OPTS    extra JVM options, e.g. -Xmx2g
rem
rem Optional typed adapters: copy the xmlith-arrow or xmlith-parquet jar and its dependency jars into lib\. Only when
rem arrow-memory-core-*.jar is present does the launcher add --add-opens=java.base/java.nio=ALL-UNNAMED (Arrow needs it).
rem
rem Exit status: the status of xmlith (docs/cli.md); 5 if the installation is incomplete.
rem Windows execution of this launcher is NOT_RUN (no Windows host was available).
setlocal
if "%XMLITH_HOME%"=="" set "XMLITH_HOME=%~dp0.."
set "XMLITH_LIB=%XMLITH_HOME%\lib"
if not exist "%XMLITH_LIB%\" (
  echo xmlith: lib directory not found: %XMLITH_LIB% ^(set XMLITH_HOME^) 1>&2
  exit /b 5
)
if defined JAVA_HOME (set "XMLITH_JAVA=%JAVA_HOME%\bin\java.exe") else (set "XMLITH_JAVA=java")
set "XMLITH_ADD_OPENS="
if exist "%XMLITH_LIB%\arrow-memory-core-*.jar" set "XMLITH_ADD_OPENS=--add-opens=java.base/java.nio=ALL-UNNAMED"
"%XMLITH_JAVA%" %JAVA_OPTS% %XMLITH_ADD_OPENS% -cp "%XMLITH_LIB%\*" io.github.xmlith.cli.Main %*
exit /b %ERRORLEVEL%
