@echo off
rem Compiles RptKit (src\rptkit\core) into build\classes. Needs only a JDK, Java 11 or later: no jars, no class path.
rem Uses jdk\ if present, then %JAVA_HOME%, then javac on the PATH.
setlocal
set "HERE=%~dp0"
set "JAVAC=javac"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\javac.exe" set "JAVAC=%JAVA_HOME%\bin\javac.exe"
if exist "%HERE%jdk\bin\javac.exe" set "JAVAC=%HERE%jdk\bin\javac.exe"
if exist "%HERE%build\classes" rmdir /s /q "%HERE%build\classes"
mkdir "%HERE%build\classes"
rem javac's argument file: one quoted path per line, with forward slashes, so that a path with spaces is read
rem whole (javac reads a backslash inside quotes as an escape)
set "LIST=%HERE%build\sources.txt"
type nul > "%LIST%"
for /r "%HERE%src" %%f in (*.java) do call :emit "%%f"
"%JAVAC%" -encoding UTF-8 --release 11 -nowarn -cp "" -d "%HERE%build\classes" @"%LIST%"
exit /b %ERRORLEVEL%

:emit
set "F=%~1"
>> "%LIST%" echo "%F:\=/%"
exit /b 0
