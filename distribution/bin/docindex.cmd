@echo off
setlocal DisableDelayedExpansion
set "JAVA=java.exe"
if defined JAVA_HOME set "JAVA=%JAVA_HOME%\bin\java.exe"
"%JAVA%" --enable-preview --enable-native-access=ALL-UNNAMED -cp "%~dp0..\lib\*" dev.docindex.cli.DocIndexMain %*
exit /b %ERRORLEVEL%
