@echo off
rem Runs RptKit (Windows).
rem - Java: the release's jre\, then jdk\, then %JAVA_HOME%, then java on the PATH.
rem - RptKit: the release's rptkit.jar or, in a source checkout, the classes in build\, compiled on first use.
rem   After changing or updating the sources, run compile.cmd again.
setlocal
set "HERE=%~dp0"
set "JAVA=java"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA=%JAVA_HOME%\bin\java.exe"
if exist "%HERE%jdk\bin\java.exe" set "JAVA=%HERE%jdk\bin\java.exe"
if exist "%HERE%jre\bin\java.exe" set "JAVA=%HERE%jre\bin\java.exe"
set "CLASSES=%HERE%rptkit.jar"
if exist "%HERE%rptkit.jar" goto run
set "CLASSES=%HERE%build\classes"
if not exist "%HERE%build\classes\rptkit\core\cli\Main.class" call "%HERE%compile.cmd" 1>&2 || exit /b 1
:run
"%JAVA%" -Djava.awt.headless=true -cp "%CLASSES%" rptkit.core.cli.Main %*
exit /b %ERRORLEVEL%
