@echo off
rem deploy\veridger-updater.cmd: thin Windows host updater invoked by Scheduled Task VeridgerUpdater-<name>.
rem Refuses arguments that the command interpreter would treat as more than text, validates options and non-reparse host
rem paths, copies ledger-server-tool.jar to a private directory and runs host-update apply from the copy, so that the update can
rem replace the installed one (Windows locks a JAR while it runs). That command handles pinned directory handles,
rem monotonic version checks, HTTPS fetch of the release files, the check of their signature with the release key that the
rem JAR pins, SHA-256 verification, backup, optional schema migration, service restart, health polling, and rollback.
setlocal EnableExtensions DisableDelayedExpansion
set "__APPDIR__=" & set "CD=" & set "ERRORLEVEL=" & set "RANDOM="
set "VU_SYSDIR=%__APPDIR__:~0,-1%"
for %%I in ("%VU_SYSDIR%\..") do set "SystemRoot=%%~fI"
set "windir=%SystemRoot%" & set "ComSpec=%SystemRoot%\System32\cmd.exe"
rem A variable of the caller whose name starts like the names below would be taken for one of this script.
for /f "delims==" %%V in ('set VU_ 2^>nul') do set "%%V="
set "VU_SYS32=%SystemRoot%\System32"
set "VU_FINDSTR=%VU_SYS32%\findstr.exe"
set "VU_ICACLS=%VU_SYS32%\icacls.exe" & set "VU_WHOAMI=%VU_SYS32%\whoami.exe"
set "JVMOPTS=-Duser.timezone=UTC -XX:TieredStopAtLevel=1"

rem The release key for a reader and for the release workflow, which compares it in every script; ledger-server-tool.jar checks the signature.
set "RELEASE_SIGNING_KEY=ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing"

set "VU_NAME=veridger" & set "VU_MCP-PORT=8765" & set "VU_ADMIN-PORT=8865"
set "VU_REPO=jaeseongs95/veridger" & set "VU_HEALTH-CEILING=600"
set "VU_LIB=" & set "VU_ETC=" & set "VU_JAVA=" & set "VU_KEY=" & set "VU_CHK=" & set "VU_RC=1"
call :make_stage || exit /b 1

rem The interpreter takes everything after "rem *" as text, so this writes the arguments without acting on any of them.
rem Only the body of a "for" is written, and a "for" replaces its own variable in the arguments: a percent sign that one line
rem loses this way stays in the other one, which has another variable.
set "PROMPT=A"
> "%VU_STAGE%\arguments" (
  @echo on
  for %%b in (1) do rem * #%*#
  for %%c in (1) do rem * #%*#
  @echo off
)
"%VU_FINDSTR%" /l /c:"rem * #" "%VU_STAGE%\arguments" >nul
if not "%ERRORLEVEL%"=="0" goto :refused
"%VU_FINDSTR%" /r "[&|<>^%%!]" "%VU_STAGE%\arguments" >nul
if not "%ERRORLEVEL%"=="1" goto :refused
rem A line of the interpreter holds 8191 characters, and a line below holds the arguments up to three times; the file has them twice.
for %%I in ("%VU_STAGE%\arguments") do if %%~zI GTR 5200 goto :refused

set "VU_RAW="
set VU_RAW=%1
if not defined VU_RAW (set "VU_RC=2" & goto :usage)
:parse
set "VU_RAW="
set VU_RAW=%1
if not defined VU_RAW goto :parsed
set "VU_ARG=%~1" & set "VU_VALUE="
if not defined VU_ARG goto :refused
if not "%VU_ARG:"=%"=="%VU_ARG:"=_%" goto :refused
if "%VU_ARG%"=="-h" (set "VU_RC=0" & goto :usage)
if "%VU_ARG%"=="--help" (set "VU_RC=0" & goto :usage)
for /f "tokens=1* delims==" %%A in ("%VU_ARG%") do (set "VU_KEY=%%A" & set "VU_VALUE=%%B")
for %%O in (--name --lib --etc --mcp-port --admin-port --repo --health-ceiling --java) do if "%VU_KEY%"=="%%O" goto :option
echo veridger-updater.cmd: unknown option "%VU_ARG%"
goto :done
:option
if defined VU_VALUE goto :have_value
if "%VU_ARG:~-1%"=="=" goto :missing
set "VU_VALUE=%~2"
shift
if not defined VU_VALUE goto :missing
:have_value
shift
if not "%VU_VALUE:"=%"=="%VU_VALUE:"=_%" goto :refused
if "%VU_VALUE:~0,2%"=="--" goto :missing
if "%VU_VALUE:~-1%"=="\" goto :refused
set "VU_%VU_KEY:~2%=%VU_VALUE%"
goto :parse

:usage
echo Usage: veridger-updater.cmd --name=^<name^> [--lib=^<dir^>] [--etc=^<dir^>] --mcp-port=^<port^> --admin-port=^<port^> --repo=^<owner/name^> [--health-ceiling=^<seconds^>] [--java=^<path^>]
goto :done
:missing
echo veridger-updater.cmd: missing value for %VU_KEY%
goto :done
:refused
echo veridger-updater.cmd: refused argument: it is empty or too long, or it has one of ^& ^| ^< ^> ^^ %% ^!, a quote inside, or a backslash at its end
goto :done

:parsed
call :check_name || (echo veridger-updater.cmd: invalid instance name& goto :done)
set "VU_N=%VU_MCP-PORT%"
call :check_port || (echo veridger-updater.cmd: invalid mcp-port& goto :done)
set "VU_N=%VU_ADMIN-PORT%"
call :check_port || (echo veridger-updater.cmd: invalid admin-port& goto :done)
set "VU_N=%VU_HEALTH-CEILING%"
call :check_positive || (echo veridger-updater.cmd: invalid health-ceiling& goto :done)
call :check_repo || (echo veridger-updater.cmd: invalid repo& goto :done)
if not defined VU_LIB set "VU_LIB=C:\ProgramData\%VU_NAME%\lib"
if not defined VU_ETC set "VU_ETC=C:\ProgramData\%VU_NAME%\etc"
rem These two come first and alone, because "for" leaves out a path with a wildcard.
set "VU_CHK=%VU_LIB%"
call :check_path "--lib" || goto :done
set "VU_CHK=%VU_ETC%"
call :check_path "--etc" || goto :done
rem A release before 18.1.0 has the command in ledger-cli.jar.
set "VU_PROGRAM=ledger-server-tool.jar"
if not exist "%VU_LIB%\ledger-server-tool.jar" if exist "%VU_LIB%\ledger-cli.jar" set "VU_PROGRAM=ledger-cli.jar"
for %%P in ("%VU_ETC%\update" "%VU_ETC%\update\request.properties" "%VU_LIB%\%VU_PROGRAM%" "%VU_LIB%\.updater-java") do (set "VU_CHK=%%~P" & call :check_path "host path" || goto :done)
if not exist "%VU_LIB%\%VU_PROGRAM%" (echo veridger-updater.cmd: missing %VU_PROGRAM%& goto :done)
if not defined VU_JAVA if not exist "%VU_LIB%\.updater-java" (echo veridger-updater.cmd: missing .updater-java& goto :done)
if not defined VU_JAVA for /f "usebackq delims=" %%L in ("%VU_LIB%\.updater-java") do if not defined VU_JAVA set "VU_JAVA=%%L"
if not defined VU_JAVA (echo veridger-updater.cmd: Java path is empty& goto :done)
set "VU_CHK=%VU_JAVA%"
call :check_path "--java" || goto :done
if not exist "%VU_JAVA%" (echo veridger-updater.cmd: Java executable not found& goto :done)
copy /b /y "%VU_LIB%\%VU_PROGRAM%" "%VU_STAGE%\%VU_PROGRAM%" >nul || (echo veridger-updater.cmd: failed to copy %VU_PROGRAM%& goto :done)
rem The update may replace this script while it runs, so the interpreter reads the rest of it as one block before Java starts.
rem No value above can hold an exclamation mark, the one character that delayed expansion adds.
setlocal EnableDelayedExpansion
(
  "%VU_JAVA%" %JVMOPTS% -jar "%VU_STAGE%\%VU_PROGRAM%" host-update apply --name="%VU_NAME%" --lib="%VU_LIB%" --etc="%VU_ETC%" --mcp-port="%VU_MCP-PORT%" --admin-port="%VU_ADMIN-PORT%" --repo="%VU_REPO%" --health-ceiling="%VU_HEALTH-CEILING%" --java="%VU_JAVA%"
  set "VU_RC=!ERRORLEVEL!"
  rmdir /s /q "%VU_OUTER%" >nul 2>&1
  exit /b !VU_RC!
)
:done
if exist "%VU_OUTER%" rmdir /s /q "%VU_OUTER%" >nul 2>&1
exit /b %VU_RC%

:make_stage
rem Nobody else can write in either parent (the Windows folder with administrator rights, the local data of the user
rem without them), so nobody can replace the outer folder. cmd.exe cannot make a folder together with its access list, so the
rem outer one has the rights of its parent for a moment; the files go into a folder that is made inside it once it is closed.
set "VU_ID=veridger-update-%RANDOM%-%RANDOM%-%RANDOM%" & set "VU_ACCESS="
set "VU_CHK=%SystemRoot%"
call :check_path "Windows folder" || exit /b 1
set "VU_OUTER=%SystemRoot%\%VU_ID%"
mkdir "%VU_OUTER%" >nul 2>&1 && goto :protect_stage
if not defined LOCALAPPDATA (echo veridger-updater.cmd: LOCALAPPDATA is not set& exit /b 1)
if not "%LOCALAPPDATA:"=%"=="%LOCALAPPDATA:"=_%" (echo veridger-updater.cmd: LOCALAPPDATA has a quote& exit /b 1)
set "VU_CHK=%LOCALAPPDATA%"
call :check_path "LOCALAPPDATA" || exit /b 1
set "VU_OUTER=%LOCALAPPDATA%\%VU_ID%"
mkdir "%VU_OUTER%" >nul 2>&1 || (echo veridger-updater.cmd: could not create a private directory& exit /b 1)
rem The SID is the second quoted text; the first, the name of the user, can have a comma.
for /f tokens^=3^ delims^=^" %%S in ('"%VU_WHOAMI%" /user /fo csv /nh') do set VU_ACCESS="*%%S:(OI)(CI)F"
if not defined VU_ACCESS (rmdir "%VU_OUTER%" & echo veridger-updater.cmd: cannot read current user SID& exit /b 1)
:protect_stage
"%VU_ICACLS%" "%VU_OUTER%" /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" %VU_ACCESS% >nul || (rmdir "%VU_OUTER%" & echo veridger-updater.cmd: failed to protect the private directory& exit /b 1)
set "VU_STAGE=%VU_OUTER%\files"
mkdir "%VU_STAGE%" || (rmdir /s /q "%VU_OUTER%" & exit /b 1)
set "VU_CHK=%VU_STAGE%"
call :check_path "private directory" || (rmdir /s /q "%VU_OUTER%" & exit /b 1)
exit /b 0

:check_path
rem Checks the absolute path VU_CHK and every folder above it that exists. It writes no file, because the private directory is
rem not there yet when its parents are checked.
if not "%VU_CHK:"=%"=="%VU_CHK:"=_%" (echo veridger-updater.cmd: refused path& exit /b 1)
set VU_CHK| "%VU_FINDSTR%" /r "[&|<>^%%!*?;`']" >nul
if not "%ERRORLEVEL%"=="1" (echo veridger-updater.cmd: "%~1" uses a refused character& exit /b 1)
set "VU_NORM=%VU_CHK:\=/%"
if not "%VU_NORM:~1,2%"==":/" (echo veridger-updater.cmd: "%~1" must be an absolute drive path& exit /b 1)
rem Goes down from the drive, so a link is found also when the path steps back from it with "..".
set "VU_REST=%VU_CHK:/=\%"
if "%VU_REST:~0,1%"=="\" set "VU_REST=%CD:~0,2%%VU_REST%"
if not "%VU_REST:~1,1%"==":" set "VU_REST=%CD%\%VU_REST%"
if not "%VU_REST:~1,2%"==":\" (echo veridger-updater.cmd: "%~1" must resolve to a drive path& exit /b 1)
set "VU_CUR=%VU_REST:~0,3%" & set "VU_REST=%VU_REST:~3%"
:link_loop
set "VU_KIND=" & for %%I in ("%VU_CUR%") do set "VU_KIND=%%~aI"
if not defined VU_KIND set "VU_KIND=absent"
if not "%VU_KIND:l=%"=="%VU_KIND%" (echo veridger-updater.cmd: "%~1" crosses a link or junction: "%VU_CUR%"& exit /b 1)
set "VU_STEP=" & for /f "eol=\ tokens=1* delims=\" %%A in ("%VU_REST%") do (set "VU_STEP=%%A" & set "VU_REST=%%B")
if not defined VU_STEP exit /b 0
if not "%VU_CUR:~-1%"=="\" set "VU_CUR=%VU_CUR%\"
set "VU_CUR=%VU_CUR%%VU_STEP%" & goto :link_loop

:check_name
set VU_NAME> "%VU_STAGE%\value" || exit /b 1
"%VU_FINDSTR%" /r /x /c:"VU_NAME=[abcdefghijklmnopqrstuvwxyz][abcdefghijklmnopqrstuvwxyz0123456789-]*" "%VU_STAGE%\value" >nul || exit /b 1
if "%VU_NAME:~-6%"=="-admin" exit /b 1
if "%VU_NAME:~-1%"=="-" exit /b 1
if not "%VU_NAME:~23,1%"=="" exit /b 1
exit /b 0

:check_port
call :check_positive || exit /b 1
if %VU_N% GTR 65535 exit /b 1
exit /b 0

:check_positive
rem At most nine digits, which every number of the interpreter and of the Java command can hold.
set "VU_CHK=%VU_N%"
set VU_CHK> "%VU_STAGE%\value" || exit /b 1
"%VU_FINDSTR%" /r /x /c:"VU_CHK=[123456789][0123456789]*" "%VU_STAGE%\value" >nul || exit /b 1
if not "%VU_N:~9,1%"=="" exit /b 1
exit /b 0

:check_repo
set VU_REPO> "%VU_STAGE%\value" || exit /b 1
"%VU_FINDSTR%" /r /c:"\.\." /c:"=/" /c:"=\./" /c:"/$" /c:"/\.$" "%VU_STAGE%\value" >nul
if not "%ERRORLEVEL%"=="1" exit /b 1
"%VU_FINDSTR%" /r /x /c:"VU_REPO=[abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_.-]*/[abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_.-]*" "%VU_STAGE%\value" >nul || exit /b 1
for /f "tokens=1,2 delims=/" %%A in ("%VU_REPO%") do (set "VU_OWNER=%%A" & set "VU_PROJECT=%%B")
if not "%VU_OWNER:~100%%VU_PROJECT:~100%"=="" exit /b 1
exit /b 0
