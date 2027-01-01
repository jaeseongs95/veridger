@echo off
rem deploy\install.cmd: thin pre-jar bootstrap for Veridger server installation on Windows.
rem Uses native system tools only: makes a private staging directory, refuses arguments that the command interpreter
rem would treat as more than text, validates the Java path, optionally downloads release JARs over HTTPS, verifies Ed25519
rem SSHSIG on SHA256SUMS with the pinned key and line 1 ("# veridger-release vX.Y.Z"), stages files without following
rem reparse points, verifies SHA-256 of JARs, updater, and WinSW 2.12.0 inside that directory, then hands off to
rem ledger-server-tool.jar install.
rem Secret folders (common, admin, mcp) belong to the installing user with read for the accounts of the services; nothing is handed over. Run it again as the same user.
setlocal EnableExtensions DisableDelayedExpansion
set "__APPDIR__=" & set "CD=" & set "ERRORLEVEL=" & set "RANDOM="
set "VI_SYSDIR=%__APPDIR__:~0,-1%"
for %%I in ("%VI_SYSDIR%\..") do set "SystemRoot=%%~fI"
set "windir=%SystemRoot%" & set "ComSpec=%SystemRoot%\System32\cmd.exe"
rem A variable of the caller whose name starts like the names below would be taken for one of this script.
for /f "delims==" %%V in ('set VI_ 2^>nul') do set "%%V="
set "VI_SYS32=%SystemRoot%\System32"
set "VI_FINDSTR=%VI_SYS32%\findstr.exe"
set "VI_CURL=%VI_SYS32%\curl.exe" & set "VI_CERTUTIL=%VI_SYS32%\certutil.exe"
set "VI_ICACLS=%VI_SYS32%\icacls.exe" & set "VI_WHOAMI=%VI_SYS32%\whoami.exe"
set "VI_SSHKEYGEN=%VI_SYS32%\OpenSSH\ssh-keygen.exe"
set "JVMOPTS=-Duser.timezone=UTC -XX:TieredStopAtLevel=1"
rem Pinned Ed25519 release signing public key (fingerprint SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk).
set "RELEASE_SIGNING_KEY=ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing"
set "SCRIPT_DIR=%~dp0" & set "VI_REPO=jaeseongs95/veridger"
set "VI_JAVA=" & set "VI_JARS=" & set "VI_WINSW=" & set "VI_DRIVER-JAR=" & set "VI_UPDATER=" & set "VI_VERSION=" & set "VI_VER=" & set "VI_RESOLVED_TAG="
set "VI_UNATTENDED=" & set "VI_FORWARD=" & set "VI_DOWNLOAD=" & set "VI_KEY=" & set "VI_CHK=" & set "VI_RC=1"
call :make_stage || exit /b 1

rem The interpreter takes everything after "rem *" as text, so this writes the arguments without acting on any of them.
rem Only the body of a "for" is written, and a "for" replaces its own variable in the arguments: a percent sign that one line
rem loses this way stays in the other one, which has another variable.
set "PROMPT=A"
> "%VI_STAGE%\arguments" (
  @echo on
  for %%b in (1) do rem * #%*#
  for %%c in (1) do rem * #%*#
  @echo off
)
"%VI_FINDSTR%" /l /c:"rem * #" "%VI_STAGE%\arguments" >nul
if not "%ERRORLEVEL%"=="0" goto :refused
"%VI_FINDSTR%" /r "[&|<>^%%!]" "%VI_STAGE%\arguments" >nul
if not "%ERRORLEVEL%"=="1" goto :refused
rem A line of the interpreter holds 8191 characters, and a line below holds the arguments up to three times; the file has them twice.
for %%I in ("%VI_STAGE%\arguments") do if %%~zI GTR 5200 goto :refused

:parse
set "VI_RAW="
set VI_RAW=%1
if not defined VI_RAW goto :parsed
set "VI_ARG=%~1" & set "VI_VALUE="
if not defined VI_ARG goto :refused
if not "%VI_ARG:"=%"=="%VI_ARG:"=_%" goto :refused
if "%VI_ARG%"=="-h" goto :usage
if "%VI_ARG%"=="--help" goto :usage
if not "%VI_ARG:~0,1%"=="-" goto :positional
if "%VI_ARG%"=="--download" goto :download
for %%O in (--stdin --non-interactive) do if "%VI_ARG%"=="%%O" goto :flag
for /f "tokens=1* delims==" %%A in ("%VI_ARG%") do (set "VI_KEY=%%A" & set "VI_VALUE=%%B")
for %%O in (--java --jars --winsw --driver-jar --updater --version --repo --name --platform --home --mcp-port --admin-port --mcp-host --admin-host --driver-class --owner-account --app-account --jdbc-url --schema --pg-dump --service-account --root) do if "%VI_KEY%"=="%%O" goto :option
echo install.cmd: unknown option "%VI_ARG%"
goto :done
:flag
set "VI_UNATTENDED=1" & set "VI_FORWARD=%VI_FORWARD% %VI_ARG%"
shift
goto :parse
:option
if defined VI_VALUE goto :have_value
if "%VI_ARG:~-1%"=="=" goto :missing
set "VI_VALUE=%~2"
shift
if not defined VI_VALUE goto :missing
:have_value
shift
if not "%VI_VALUE:"=%"=="%VI_VALUE:"=_%" goto :refused
if "%VI_VALUE:~0,2%"=="--" goto :missing
if "%VI_VALUE:~-2%"=="\\" goto :refused
for %%O in (--java --jars --winsw --driver-jar --updater --version --repo) do if "%VI_KEY%"=="%%O" goto :own
call :forward
goto :parse
:own
set "VI_%VI_KEY:~2%=%VI_VALUE%"
goto :parse
:download
set "VI_DOWNLOAD=1"
shift
set "VI_VALUE=%~1"
if not defined VI_VALUE goto :parse
if not "%VI_VALUE:"=%"=="%VI_VALUE:"=_%" goto :refused
if "%VI_VALUE:~0,1%"=="-" goto :parse
set "VI_VERSION=%VI_VALUE%"
shift
goto :parse
:positional
set "VI_VALUE=%~1%~2%~3%~4%~5%~6%~7%~8%~9"
if not "%VI_VALUE:"=%"=="%VI_VALUE:"=_%" goto :refused
if "%~7"=="" (echo install.cmd: missing arguments for positional usage& goto :done)
set "VI_JARS=%~1" & set "VI_WINSW=%~2" & set "VI_DRIVER-JAR=%~3"
set "VI_KEY=--driver-class" & set "VI_VALUE=%~4" & call :forward
set "VI_KEY=--owner-account" & set "VI_VALUE=%~5" & call :forward
set "VI_KEY=--app-account" & set "VI_VALUE=%~6" & call :forward
set "VI_KEY=--jdbc-url" & set "VI_VALUE=%~7" & call :forward
set "VI_KEY=--name" & set "VI_VALUE=%~8"
if defined VI_VALUE call :forward
set "VI_FORWARD=%VI_FORWARD% %~9"
goto :parsed
:forward
rem A backslash before the closing quote would join this argument with the next one, so it is doubled.
if "%VI_VALUE:~-1%"=="\" set "VI_VALUE=%VI_VALUE%\"
set "VI_FORWARD=%VI_FORWARD% "%VI_KEY%=%VI_VALUE%""
exit /b 0

:usage
echo Usage: deploy\install.cmd --java ^<path-to-java.exe^> [--stdin] [--jars=^<dir^>] [--winsw=^<exe^>] [--driver-jar=^<jar^>] [--driver-class=^<class^>] [--owner-account=^<acct^>] [--app-account=^<acct^>] [--jdbc-url=^<url^>] [--name=^<name^>] [--version=latest^|vX.Y.Z] [--repo=^<owner/name^>] [--download [vX.Y.Z^|latest]] [--non-interactive]
set "VI_RC=0" & goto :done
:missing
echo install.cmd: missing value for %VI_KEY%
goto :done
:refused
echo install.cmd: refused argument: it is empty or too long, or it has one of ^& ^| ^< ^> ^^ %% ^!, a quote inside, or two backslashes at its end
echo install.cmd: leave out a --jdbc-url that needs such a character and answer the question for it
goto :done

:parsed
set "VI_VER=%VI_VERSION%"
if "%VI_VER%"=="" set "VI_VER=v18.4.1"
if not defined VI_JAVA (echo install.cmd: pass --java ^<path-to-java.exe^>; PATH is not searched& goto :done)
call :check_java || goto :done
set "VI_CHK=%VI_REPO%"
call :check_repo || (echo install.cmd: invalid --repo value& goto :done)
set "VI_CHK=%VI_VER%"
if not "%VI_VER%"=="latest" call :check_tag || (echo install.cmd: invalid --version tag& goto :done)
if not exist "%VI_CERTUTIL%" (echo install.cmd: missing "%VI_CERTUTIL%"& goto :done)
if not defined VI_JARS set "VI_DOWNLOAD=1"
if defined VI_DOWNLOAD (call :do_download || goto :done) else (call :do_local || goto :done)
if not defined VI_WINSW if defined VI_DOWNLOAD if not defined VI_UNATTENDED set /p "VI_WINSW=Path to winsw.exe: "
if defined VI_WINSW call :stage_winsw || goto :done
if defined VI_DRIVER-JAR call :stage_driver || goto :done
set "VI_CMD_ARGS=install --jars="%VI_STAGE%" --java="%VI_JAVA%" --repo="%VI_REPO%""
if defined VI_WINSW set "VI_CMD_ARGS=%VI_CMD_ARGS% --winsw="%VI_STAGE%\winsw.exe""
if defined VI_DRIVER-JAR set "VI_CMD_ARGS=%VI_CMD_ARGS% --driver-jar="%VI_STAGE%\%VI_DRIVER_NAME%""
if exist "%VI_STAGE%\veridger-updater.cmd" set "VI_CMD_ARGS=%VI_CMD_ARGS% --updater="%VI_STAGE%\veridger-updater.cmd""
if not defined VI_RESOLVED_TAG if defined VI_VERSION set "VI_RESOLVED_TAG=%VI_VERSION%"
if defined VI_RESOLVED_TAG set "VI_CMD_ARGS=%VI_CMD_ARGS% --version="%VI_RESOLVED_TAG%""
set "VI_PROGRAM=ledger-server-tool.jar"
if not exist "%VI_STAGE%\ledger-server-tool.jar" set "VI_PROGRAM=ledger-cli.jar"
"%VI_JAVA%" %JVMOPTS% -jar "%VI_STAGE%\%VI_PROGRAM%" %VI_CMD_ARGS%%VI_FORWARD%
set "VI_RC=%ERRORLEVEL%"
:done
if exist "%VI_OUTER%" rmdir /s /q "%VI_OUTER%" >nul 2>&1
exit /b %VI_RC%

:make_stage
rem Nobody else can write in either parent (the Windows folder with administrator rights, the local data of the user
rem without them), so nobody can replace the outer folder. cmd.exe cannot make a folder together with its access list, so the
rem outer one has the rights of its parent for a moment; the files go into a folder that is made inside it once it is closed.
set "VI_NAME=veridger-install-%RANDOM%-%RANDOM%-%RANDOM%" & set "VI_ACCESS="
set "VI_CHK=%SystemRoot%"
call :check_path "Windows folder" || exit /b 1
set "VI_OUTER=%SystemRoot%\%VI_NAME%"
mkdir "%VI_OUTER%" >nul 2>&1 && goto :protect_stage
if not defined LOCALAPPDATA (echo install.cmd: LOCALAPPDATA is not set& exit /b 1)
if not "%LOCALAPPDATA:"=%"=="%LOCALAPPDATA:"=_%" (echo install.cmd: LOCALAPPDATA has a quote& exit /b 1)
set "VI_CHK=%LOCALAPPDATA%"
call :check_path "LOCALAPPDATA" || exit /b 1
set "VI_OUTER=%LOCALAPPDATA%\%VI_NAME%"
mkdir "%VI_OUTER%" >nul 2>&1 || (echo install.cmd: could not create a staging directory& exit /b 1)
rem The SID is the second quoted text; the first, the name of the user, can have a comma.
for /f tokens^=3^ delims^=^" %%S in ('"%VI_WHOAMI%" /user /fo csv /nh') do set VI_ACCESS="*%%S:(OI)(CI)F"
if not defined VI_ACCESS (rmdir "%VI_OUTER%" & echo install.cmd: cannot read current user SID& exit /b 1)
:protect_stage
"%VI_ICACLS%" "%VI_OUTER%" /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" %VI_ACCESS% >nul || (rmdir "%VI_OUTER%" & echo install.cmd: failed to protect the staging directory& exit /b 1)
set "VI_STAGE=%VI_OUTER%\files"
mkdir "%VI_STAGE%" || (rmdir /s /q "%VI_OUTER%" & exit /b 1)
set "VI_CHK=%VI_STAGE%"
call :check_path "staging directory" || (rmdir /s /q "%VI_OUTER%" & exit /b 1)
exit /b 0

:fetch
rem Downloads the file %~1 into the stage. A connection gets 15 seconds, as in the Java commands. %2 is the most bytes that the file
rem may have (0: any size) and %3 the most seconds that it may take: a minute for a list, a signature or a script of a few thousand
rem bytes, and 20 minutes for a JAR of any size, whose digest is in the signed list. The largest has about 70 MB: that is a line of
rem half a megabit a second.
"%VI_CURL%" -fsSL --proto =https --proto-redir =https --tlsv1.2 --max-redirs 5 --connect-timeout 15 --max-filesize %2 --max-time %3 "%VI_URL%/%~1" -o "%VI_STAGE%\%~1" || (echo install.cmd: failed to download %~1& exit /b 1)
exit /b 0

:do_download
if not exist "%VI_CURL%" (echo install.cmd: missing "%VI_CURL%"& exit /b 1)
if "%VI_VER%"=="latest" (set "VI_URL=https://github.com/%VI_REPO%/releases/latest/download") else (set "VI_URL=https://github.com/%VI_REPO%/releases/download/%VI_VER%")
echo install.cmd: downloading Veridger release artifacts from %VI_URL% ...
call :fetch SHA256SUMS 1048576 60 || exit /b 1
call :fetch SHA256SUMS.sig 16384 60 || exit /b 1
call :verify_sig_and_tag "%VI_VER%" || exit /b 1
for %%F in (ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar) do (call :fetch "%%F" 0 1200 || exit /b 1 & call :verify_staged_hash "%%F" || exit /b 1)
rem A release before 18.1.0 has no ledger-server-tool.jar, and its SHA256SUMS does not name it.
"%VI_FINDSTR%" /b /l /c:"VI_SUM_ledger-server-tool.jar=" "%VI_STAGE%\sums" >nul && (call :fetch ledger-server-tool.jar 0 1200 || exit /b 1 & call :verify_staged_hash ledger-server-tool.jar || exit /b 1)
"%VI_FINDSTR%" /b /l /c:"VI_SUM_veridger-updater.cmd=" "%VI_STAGE%\sums" >nul || exit /b 0
call :fetch veridger-updater.cmd 1048576 60 || exit /b 1
call :verify_staged_hash veridger-updater.cmd
exit /b %ERRORLEVEL%

:do_local
set "VI_CHK=%VI_JARS%"
call :check_path "jars directory" || exit /b 1
for %%F in (ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar) do (set "VI_CHK=%VI_JARS%\%%F" & call :copy_plain "%%F" || exit /b 1)
for %%F in (ledger-server-tool.jar SHA256SUMS SHA256SUMS.sig) do if exist "%VI_JARS%\%%F" (set "VI_CHK=%VI_JARS%\%%F" & call :copy_plain "%%F" || exit /b 1)
if not defined VI_UPDATER for %%U in ("%SCRIPT_DIR%veridger-updater.cmd" "%VI_JARS%\veridger-updater.cmd") do if exist "%%~U" set "VI_UPDATER=%%~U"
set "VI_CHK=%VI_UPDATER%"
if defined VI_UPDATER call :copy_plain veridger-updater.cmd || exit /b 1
set "VI_SIGNED="
for %%D in ("%VI_JARS%" "%VI_STAGE%") do for %%F in (SHA256SUMS SHA256SUMS.sig) do if exist "%%~D\%%F" set "VI_SIGNED=1"
if not defined VI_SIGNED exit /b 0
set "VI_EXP_TAG=latest"
if defined VI_VERSION set "VI_EXP_TAG=%VI_VER%"
call :verify_sig_and_tag "%VI_EXP_TAG%" || exit /b 1
for %%F in (ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar) do (call :verify_staged_hash "%%F" || exit /b 1)
"%VI_FINDSTR%" /b /l /c:"VI_SUM_ledger-server-tool.jar=" "%VI_STAGE%\sums" >nul && if not exist "%VI_STAGE%\ledger-server-tool.jar" (echo install.cmd: ledger-server-tool.jar is missing& exit /b 1)
if exist "%VI_STAGE%\ledger-server-tool.jar" call :verify_staged_hash ledger-server-tool.jar || exit /b 1
if exist "%VI_STAGE%\veridger-updater.cmd" call :verify_staged_hash veridger-updater.cmd || exit /b 1
exit /b 0

:verify_sig_and_tag
if not exist "%VI_SSHKEYGEN%" (echo install.cmd: missing "%VI_SSHKEYGEN%"; add OpenSSH Client optional feature& exit /b 1)
if not exist "%VI_STAGE%\SHA256SUMS" (echo install.cmd: SHA256SUMS is missing& exit /b 1)
if not exist "%VI_STAGE%\SHA256SUMS.sig" (echo install.cmd: SHA256SUMS.sig is missing; unsigned releases are refused& exit /b 1)
set "VI_ALLOWED=%VI_STAGE%\allowed_signers" & set "VI_SIG_OUT=%VI_STAGE%\ssh-keygen.out"
echo veridger-release namespaces="veridger-release" %RELEASE_SIGNING_KEY%>"%VI_ALLOWED%"
rem An exit code of ssh-keygen can be negative: every code but 0 is a failure.
"%VI_SSHKEYGEN%" -Y verify -f "%VI_ALLOWED%" -I veridger-release -n veridger-release -s "%VI_STAGE%\SHA256SUMS.sig" < "%VI_STAGE%\SHA256SUMS" > "%VI_SIG_OUT%" 2>&1 || (type "%VI_SIG_OUT%" >&2 & echo install.cmd: invalid SHA256SUMS signature& exit /b 1)
call :read_manifest || exit /b 1
call :check_tag || (echo install.cmd: invalid release tag in SHA256SUMS& exit /b 1)
set "VI_RESOLVED_TAG=%VI_CHK%"
if not "%~1"=="latest" if not "%VI_RESOLVED_TAG%"=="%~1" (echo install.cmd: signed SHA256SUMS belongs to %VI_RESOLVED_TAG%, not %~1& exit /b 1)
exit /b 0

:read_manifest
rem A line is empty, a comment (any character, so it is taken out first), or the digest and the plain name of one file; no two
rem names differ only in case. The gaps in the brackets are a space and a tab. VI_CHK gets the release of the first line.
set "VI_CHK="
rem A carriage return inside a line would hide what follows it, also in a comment; "copy /z" writes one, which a variable of a
rem "for" keeps. At the end of a line nothing follows it.
for /f %%R in ('copy /z "%~f0" nul') do "%VI_FINDSTR%" /r /c:"%%R." "%VI_STAGE%\SHA256SUMS" >nul
if not "%ERRORLEVEL%"=="1" (echo install.cmd: SHA256SUMS has a malformed line& exit /b 1)
"%VI_FINDSTR%" /n "^" "%VI_STAGE%\SHA256SUMS" > "%VI_STAGE%\lines"
"%VI_FINDSTR%" /b /c:"1:# veridger-release v" "%VI_STAGE%\lines" > "%VI_STAGE%\first"
for /f "usebackq tokens=2*" %%A in ("%VI_STAGE%\first") do set "VI_CHK=%%B"
if not defined VI_CHK (echo install.cmd: signed SHA256SUMS first line is not '# veridger-release vX.Y.Z'& exit /b 1)
"%VI_FINDSTR%" /v /r /c:"^[ 	]*#" "%VI_STAGE%\SHA256SUMS" > "%VI_STAGE%\entries"
"%VI_FINDSTR%" /r /c:"[^abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 	._*-]" /c:"[^ 	]\*" "%VI_STAGE%\entries" >nul
if not "%ERRORLEVEL%"=="1" (echo install.cmd: SHA256SUMS has a malformed line& exit /b 1)
for /f "usebackq tokens=1,2,*" %%A in ("%VI_STAGE%\entries") do (call :manifest_entry "%%A" "%%B" "%%C" || exit /b 1)
set VI_SUM_> "%VI_STAGE%\sums" 2>nul
exit /b 0

:manifest_entry
set "VI_ENTRY=%~2" & if "%~2"=="" goto :malformed_line
if "%VI_ENTRY:~0,1%"=="*" set "VI_ENTRY=%VI_ENTRY:~1%"
if not defined VI_ENTRY goto :malformed_line
if not "%~3"=="" goto :malformed_line
if "%VI_ENTRY:~-1%"=="." goto :malformed_line
if not "%VI_ENTRY:~0,1%"=="." for /f "delims=." %%N in ("%VI_ENTRY%") do for %%R in (CON PRN AUX NUL COM0 COM1 COM2 COM3 COM4 COM5 COM6 COM7 COM8 COM9 LPT0 LPT1 LPT2 LPT3 LPT4 LPT5 LPT6 LPT7 LPT8 LPT9) do if /i "%%N"=="%%R" goto :malformed_line
call :is_sha256 "%~1" || goto :malformed_line
if defined VI_SUM_%VI_ENTRY% (echo install.cmd: SHA256SUMS has more than one entry for %VI_ENTRY%& exit /b 1)
set "VI_SUM_%VI_ENTRY%=%~1"
exit /b 0
:malformed_line
echo install.cmd: SHA256SUMS has a malformed line: "%~1" "%~2"
exit /b 1

:verify_staged_hash
rem The name has to be the same in case as well, which "if defined" does not see.
"%VI_FINDSTR%" /b /l /c:"VI_SUM_%~1=" "%VI_STAGE%\sums" >nul || (echo install.cmd: SHA256SUMS has no entry for %~1& exit /b 1)
call set "VI_EXPECTED=%%VI_SUM_%~1%%"
call :compute_sha256 "%~1" || exit /b 1
if /i not "%VI_ACTUAL%"=="%VI_EXPECTED%" (echo install.cmd: SHA-256 verification failed for %~1& exit /b 1)
exit /b 0

:compute_sha256
set "VI_ACTUAL="
"%VI_CERTUTIL%" -hashfile "%VI_STAGE%\%~1" SHA256 > "%VI_STAGE%\hash" 2>nul
for /f "usebackq skip=1 delims=" %%H in ("%VI_STAGE%\hash") do if not defined VI_ACTUAL set "VI_ACTUAL=%%H"
if defined VI_ACTUAL set "VI_ACTUAL=%VI_ACTUAL: =%"
call :is_sha256 "%VI_ACTUAL%" || (echo install.cmd: certutil gave no SHA-256 for %~1& exit /b 1)
exit /b 0

:stage_winsw
set "VI_CHK=%VI_WINSW%"
call :copy_plain winsw.exe || exit /b 1
call :compute_sha256 winsw.exe || exit /b 1
for %%H in (05b82d46ad331cc16bdc00de5c6332c1ef818df8ceefcd49c726553209b3a0da 0c21327463a43a61f2efb227ec4afd2467fde91618cc725148c1099001ca91ae b5066b7bbdfba1293e5d15cda3caaea88fbeab35bd5b38c41c913d492aadfc4f 923111c7142b3dc783a3c722b19b8a21bcb78222d7a136ac33f0ca8a29f4cb66 136ee80eb6493f45310716ab764bf958716f2f1ace00d920d45f60e792a24812) do if /i "%VI_ACTUAL%"=="%%H" exit /b 0
echo install.cmd: winsw.exe SHA-256 (%VI_ACTUAL%) does not match WinSW 2.12.0
exit /b 1

:stage_driver
set "VI_CHK=%VI_DRIVER-JAR%" & set "VI_DRIVER_NAME="
for %%D in ("%VI_DRIVER-JAR%") do set "VI_DRIVER_NAME=driver\%%~nxD"
if /i not "%VI_DRIVER_NAME:~-4%"==".jar" (echo install.cmd: JDBC driver must end in .jar& exit /b 1)
mkdir "%VI_STAGE%\driver" || exit /b 1
call :copy_plain "%VI_DRIVER_NAME%" || exit /b 1
call :compute_sha256 "%VI_DRIVER_NAME%" || exit /b 1
echo install.cmd: the JDBC driver %VI_DRIVER_NAME:~7% that is installed has SHA-256 %VI_ACTUAL%. Check that it is the one its publisher gives.
exit /b 0

:copy_plain
rem Copies the file VI_CHK to the name in the argument, inside the staging directory.
call :check_path "%~1" || exit /b 1
if /i "%VI_KIND:~0,1%"=="d" (echo install.cmd: "%~1" is not a regular file& exit /b 1)
copy /b /y "%VI_CHK%" "%VI_STAGE%\%~1" >nul || (echo install.cmd: failed to copy "%~1"& exit /b 1)
exit /b 0

:check_java
set "VI_CHK=%VI_JAVA%"
if not "%VI_JAVA:~1,1%"==":" (echo install.cmd: --java must be an absolute drive path& exit /b 1)
if /i not "%VI_JAVA:~-8%"=="java.exe" (echo install.cmd: --java must point to java.exe& exit /b 1)
call :check_path "--java" || exit /b 1
if /i "%VI_KIND:~0,1%"=="d" (echo install.cmd: --java must be a file, not a directory& exit /b 1)
exit /b 0

:check_path
rem Checks the path VI_CHK, which the argument names in a message, and every folder above it; VI_KIND gets its attributes.
call :check_value || (echo install.cmd: "%~1" uses a refused path or character& exit /b 1)
rem Goes down from the drive, so a link is found also when the path steps back from it with "..".
set "VI_REST=%VI_CHK:/=\%"
if "%VI_REST:~0,1%"=="\" set "VI_REST=%CD:~0,2%%VI_REST%"
if not "%VI_REST:~1,1%"==":" set "VI_REST=%CD%\%VI_REST%"
if not "%VI_REST:~1,2%"==":\" (echo install.cmd: "%~1" must resolve to a drive path& exit /b 1)
set "VI_CUR=%VI_REST:~0,3%" & set "VI_REST=%VI_REST:~3%"
:link_loop
set "VI_KIND=" & for %%I in ("%VI_CUR%") do set "VI_KIND=%%~aI"
if not defined VI_KIND (echo install.cmd: "%~1" does not exist: "%VI_CUR%"& exit /b 1)
if not "%VI_KIND:l=%"=="%VI_KIND%" (echo install.cmd: "%~1" crosses a link or junction: "%VI_CUR%"& exit /b 1)
set "VI_STEP=" & for /f "eol=\ tokens=1* delims=\" %%A in ("%VI_REST%") do (set "VI_STEP=%%A" & set "VI_REST=%%B")
if not defined VI_STEP exit /b 0
if not "%VI_CUR:~-1%"=="\" set "VI_CUR=%VI_CUR%\"
set "VI_CUR=%VI_CUR%%VI_STEP%" & goto :link_loop

:check_value
rem Refuses special characters, a UNC path and a path relative to a drive; writes no file, as it runs before there is a stage.
if not defined VI_CHK exit /b 1
if not "%VI_CHK:"=%"=="%VI_CHK:"=_%" exit /b 1
set VI_CHK| "%VI_FINDSTR%" /r "[&|<>^%%!*?;`']" >nul
if not "%ERRORLEVEL%"=="1" exit /b 1
set "VI_NORM=%VI_CHK:\=/%"
if "%VI_NORM:~0,2%"=="//" exit /b 1
if "%VI_NORM:~1,1%"==":" if not "%VI_NORM:~2,1%"=="/" exit /b 1
exit /b 0

:check_repo
set VI_CHK> "%VI_STAGE%\value" || exit /b 1
"%VI_FINDSTR%" /r /c:"\.\." /c:"=/" /c:"=\./" /c:"/$" /c:"/\.$" "%VI_STAGE%\value" >nul
if not "%ERRORLEVEL%"=="1" exit /b 1
"%VI_FINDSTR%" /r /x /c:"VI_CHK=[abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_.-]*/[abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_.-]*" "%VI_STAGE%\value" >nul || exit /b 1
for /f "tokens=1,2 delims=/" %%A in ("%VI_CHK%") do (set "VI_OWNER=%%A" & set "VI_PROJECT=%%B")
if not "%VI_OWNER:~100%%VI_PROJECT:~100%"=="" exit /b 1
exit /b 0

:check_tag
rem A number has no leading zero and at most nine digits: one version has one text, and it fits the Java commands.
set VI_CHK> "%VI_STAGE%\value" || exit /b 1
"%VI_FINDSTR%" /r /c:"[v.]0[0123456789]" /c:"[0123456789][0123456789][0123456789][0123456789][0123456789][0123456789][0123456789][0123456789][0123456789][0123456789]" "%VI_STAGE%\value" >nul
if not "%ERRORLEVEL%"=="1" exit /b 1
"%VI_FINDSTR%" /r /x /c:"VI_CHK=v[0123456789][0123456789]*\.[0123456789][0123456789]*\.[0123456789][0123456789]*" "%VI_STAGE%\value" >nul
exit /b %ERRORLEVEL%

:is_sha256
set "VI_H=%~1"
if "%VI_H:~63,1%"=="" exit /b 1
if not "%VI_H:~64,1%"=="" exit /b 1
for /f "delims=0123456789abcdefABCDEF" %%X in ("%VI_H%") do exit /b 1
exit /b 0
