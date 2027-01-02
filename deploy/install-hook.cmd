@echo off
rem deploy\install-hook.cmd: thin pre-jar bootstrap for Veridger client hook installation on Windows.
rem Uses native system tools only: makes a private staging directory, refuses arguments that the command interpreter
rem would treat as more than text, resolves Java, optionally downloads release JARs over HTTPS, verifies Ed25519 SSHSIG
rem on SHA256SUMS with the pinned key and line 1 ("# veridger-release vX.Y.Z"), stages files without following reparse
rem points, re-verifies SHA-256 inside that directory, then hands off directly to ledger-hook-resident.jar install-hook.
setlocal EnableExtensions DisableDelayedExpansion
set "__APPDIR__=" & set "CD=" & set "ERRORLEVEL=" & set "RANDOM="
set "VH_SYSDIR=%__APPDIR__:~0,-1%"
for %%I in ("%VH_SYSDIR%\..") do set "SystemRoot=%%~fI"
set "windir=%SystemRoot%" & set "ComSpec=%SystemRoot%\System32\cmd.exe"
rem A variable of the caller whose name starts like the names below would be taken for one of this script.
for /f "delims==" %%V in ('set VH_ 2^>nul') do set "%%V="
set "VH_SYS32=%SystemRoot%\System32"
set "VH_FINDSTR=%VH_SYS32%\findstr.exe"
set "VH_CURL=%VH_SYS32%\curl.exe" & set "VH_CERTUTIL=%VH_SYS32%\certutil.exe"
set "VH_ICACLS=%VH_SYS32%\icacls.exe" & set "VH_WHOAMI=%VH_SYS32%\whoami.exe"
set "VH_WHERE=%VH_SYS32%\where.exe" & set "VH_SSHKEYGEN=%VH_SYS32%\OpenSSH\ssh-keygen.exe"
rem Pinned Ed25519 release signing public key (fingerprint SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk).
set "RELEASE_SIGNING_KEY=ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing"
set "VH_VER=v18.4.3" & set "VH_VERSION=" & set "VH_RELEASE-TAG=" & set "VH_RESOLVED_TAG="
set "VH_REPO=jaeseongs95/veridger" & set "VH_JARS=" & set "VH_JAVA=" & set "VH_HOSTS="
set "VH_FORWARD=" & set "VH_KEY=" & set "VH_CHK=" & set "VH_RC=1"
call :make_stage || exit /b 1

rem The interpreter takes everything after "rem *" as text, so this writes the arguments without acting on any of them.
rem Only the body of a "for" is written, and a "for" replaces its own variable in the arguments: a percent sign that one line
rem loses this way stays in the other one, which has another variable.
set "PROMPT=A"
> "%VH_STAGE%\arguments" (
  @echo on
  for %%b in (1) do rem * #%*#
  for %%c in (1) do rem * #%*#
  @echo off
)
"%VH_FINDSTR%" /l /c:"rem * #" "%VH_STAGE%\arguments" >nul
if not "%ERRORLEVEL%"=="0" goto :refused
"%VH_FINDSTR%" /r "[&|<>^%%!]" "%VH_STAGE%\arguments" >nul
if not "%ERRORLEVEL%"=="1" goto :refused
rem A line of the interpreter holds 8191 characters, and a line below holds the arguments up to three times; the file has them twice.
for %%I in ("%VH_STAGE%\arguments") do if %%~zI GTR 5200 goto :refused

:parse
set "VH_RAW="
set VH_RAW=%1
if not defined VH_RAW goto :parsed
set "VH_ARG=%~1" & set "VH_VALUE="
if not defined VH_ARG goto :refused
if not "%VH_ARG:"=%"=="%VH_ARG:"=_%" goto :refused
if "%VH_ARG%"=="-h" goto :usage
if "%VH_ARG%"=="--help" goto :usage
for %%O in (--no-autostart --no-cli --no-smoke) do if "%VH_ARG%"=="%%O" goto :flag
for /f "tokens=1* delims==" %%A in ("%VH_ARG%") do (set "VH_KEY=%%A" & set "VH_VALUE=%%B")
for %%O in (--version --release-tag --repo --jars --java --hosts --data-dir --home-dir --config-dir --cli-bin) do if "%VH_KEY%"=="%%O" goto :option
echo install-hook.cmd: unknown option "%VH_ARG%"
goto :done
:flag
set "VH_FORWARD=%VH_FORWARD% "%VH_ARG%""
shift
goto :parse
:option
if defined VH_VALUE goto :have_value
if "%VH_ARG:~-1%"=="=" goto :missing
set "VH_VALUE=%~2"
shift
if not defined VH_VALUE goto :missing
:have_value
shift
if not "%VH_VALUE:"=%"=="%VH_VALUE:"=_%" goto :refused
if "%VH_VALUE:~0,2%"=="--" goto :missing
if "%VH_VALUE:~-2%"=="\\" goto :refused
if "%VH_KEY%"=="--hosts" goto :hosts
for %%O in (--data-dir --home-dir --config-dir --cli-bin) do if "%VH_KEY%"=="%%O" goto :forward
set "VH_%VH_KEY:~2%=%VH_VALUE%"
goto :parse
:forward
rem A backslash before the closing quote would join this argument with the next one, so it is doubled.
if "%VH_VALUE:~-1%"=="\" set "VH_VALUE=%VH_VALUE%\"
set "VH_FORWARD=%VH_FORWARD% "%VH_KEY%=%VH_VALUE%""
goto :parse
:hosts
rem The interpreter splits an unquoted list at its commas, so the names up to the next option belong to the list.
set "VH_HOSTS=%VH_VALUE%"
:hosts_more
set "VH_NEXT=%~1"
if not defined VH_NEXT goto :hosts_done
if not "%VH_NEXT:"=%"=="%VH_NEXT:"=_%" goto :refused
if "%VH_NEXT:~0,1%"=="-" goto :hosts_done
set "VH_HOSTS=%VH_HOSTS%,%VH_NEXT%"
shift
goto :hosts_more
:hosts_done
if "%VH_HOSTS:~-1%"=="\" goto :refused
set "VH_FORWARD=%VH_FORWARD% "--hosts=%VH_HOSTS%""
goto :parse

:usage
echo Usage: deploy\install-hook.cmd [--version=latest^|vX.Y.Z] [--release-tag=vX.Y.Z] [--repo=^<owner/name^>] [--jars=^<dir^>] [--hosts=codex,claude,antigravity] [--java=^<path^>] [--data-dir=^<dir^>] [--home-dir=^<dir^>] [--config-dir=^<dir^>] [--cli-bin=^<dir^>] [--no-autostart] [--no-cli] [--no-smoke]
set "VH_RC=0" & goto :done
:missing
echo install-hook.cmd: missing value for %VH_KEY%
goto :done
:refused
echo install-hook.cmd: refused argument: it is empty or too long, or it has one of ^& ^| ^< ^> ^^ %% ^!, a quote inside, or two backslashes at its end
goto :done

:parsed
if defined VH_VERSION set "VH_VER=%VH_VERSION%"
if defined VH_RELEASE-TAG set "VH_RESOLVED_TAG=%VH_RELEASE-TAG%"
set "VH_CHK=%VH_REPO%"
call :check_repo || (echo install-hook.cmd: invalid --repo value& goto :done)
set "VH_CHK=%VH_VER%"
if not "%VH_VER%"=="latest" call :check_tag || (echo install-hook.cmd: invalid --version tag& goto :done)
set "VH_CHK=%VH_RESOLVED_TAG%"
if defined VH_RESOLVED_TAG call :check_tag || (echo install-hook.cmd: invalid --release-tag value& goto :done)
if not exist "%VH_CERTUTIL%" (echo install-hook.cmd: missing "%VH_CERTUTIL%"& goto :done)
if defined VH_JAVA (call :check_java || goto :done) else call :find_java
if not defined VH_JAVA (echo install-hook.cmd: Java 25 is required& goto :done)
set "VH_CHK=%VH_JAVA%"
call :check_value || (echo install-hook.cmd: --java uses a refused path or character& goto :done)
if not exist "%VH_JAVA%" (echo install-hook.cmd: Java executable not found& goto :done)
if defined VH_JARS (call :do_local || goto :done) else (call :do_download || goto :done)
set "VH_CMD_ARGS=install-hook --jars="%VH_STAGE%" --repo="%VH_REPO%" --java="%VH_JAVA%""
if defined VH_VERSION set "VH_CMD_ARGS=%VH_CMD_ARGS% --version="%VH_VER%""
if defined VH_RESOLVED_TAG set "VH_CMD_ARGS=%VH_CMD_ARGS% --release-tag="%VH_RESOLVED_TAG%""
"%VH_JAVA%" -jar "%VH_STAGE%\ledger-hook-resident.jar" %VH_CMD_ARGS%%VH_FORWARD%
set "VH_RC=%ERRORLEVEL%"
:done
if exist "%VH_OUTER%" rmdir /s /q "%VH_OUTER%" >nul 2>&1
exit /b %VH_RC%

:make_stage
rem Nobody else can write in either parent (the Windows folder with administrator rights, the local data of the user
rem without them), so nobody can replace the outer folder. cmd.exe cannot make a folder together with its access list, so the
rem outer one has the rights of its parent for a moment; the files go into a folder that is made inside it once it is closed.
set "VH_NAME=veridger-hook-stage-%RANDOM%-%RANDOM%-%RANDOM%" & set "VH_ACCESS="
set "VH_CHK=%SystemRoot%"
call :check_path "Windows folder" || exit /b 1
set "VH_OUTER=%SystemRoot%\%VH_NAME%"
mkdir "%VH_OUTER%" >nul 2>&1 && goto :protect_stage
if not defined LOCALAPPDATA (echo install-hook.cmd: LOCALAPPDATA is not set& exit /b 1)
if not "%LOCALAPPDATA:"=%"=="%LOCALAPPDATA:"=_%" (echo install-hook.cmd: LOCALAPPDATA has a quote& exit /b 1)
set "VH_CHK=%LOCALAPPDATA%"
call :check_path "LOCALAPPDATA" || exit /b 1
set "VH_OUTER=%LOCALAPPDATA%\%VH_NAME%"
mkdir "%VH_OUTER%" >nul 2>&1 || (echo install-hook.cmd: could not create a staging directory& exit /b 1)
rem The SID is the second quoted text; the first, the name of the user, can have a comma.
for /f tokens^=3^ delims^=^" %%S in ('"%VH_WHOAMI%" /user /fo csv /nh') do set VH_ACCESS="*%%S:(OI)(CI)F"
if not defined VH_ACCESS (rmdir "%VH_OUTER%" & echo install-hook.cmd: cannot read current user SID& exit /b 1)
:protect_stage
"%VH_ICACLS%" "%VH_OUTER%" /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" %VH_ACCESS% >nul || (rmdir "%VH_OUTER%" & echo install-hook.cmd: failed to protect the staging directory& exit /b 1)
set "VH_STAGE=%VH_OUTER%\files"
mkdir "%VH_STAGE%" || (rmdir /s /q "%VH_OUTER%" & exit /b 1)
set "VH_CHK=%VH_STAGE%"
call :check_path "staging directory" || (rmdir /s /q "%VH_OUTER%" & exit /b 1)
exit /b 0

:check_java
set "VH_CHK=%VH_JAVA%"
call :check_path "--java" || exit /b 1
if /i "%VH_KIND:~0,1%"=="d" (echo install-hook.cmd: --java must be a file, not a directory& exit /b 1)
exit /b 0

:find_java
rem A Java that the user set up for every program (a link of a version manager is usual there) is taken as it is.
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" (set "VH_JAVA=%JAVA_HOME%\bin\java.exe" & exit /b 0)
"%VH_WHERE%" $PATH:java.exe > "%VH_STAGE%\java" 2>nul
set /p "VH_JAVA=" < "%VH_STAGE%\java"
exit /b 0

:fetch
rem Downloads the file %~1 into the stage. A connection gets 15 seconds, as in the Java commands. %2 is the most bytes that the file
rem may have (0: any size) and %3 the most seconds that it may take: a minute for a list, a signature or a script of a few thousand
rem bytes, and 20 minutes for a JAR of any size, whose digest is in the signed list. The largest has about 70 MB: that is a line of
rem half a megabit a second.
"%VH_CURL%" -fsSL --proto =https --proto-redir =https --tlsv1.2 --max-redirs 5 --connect-timeout 15 --max-filesize %2 --max-time %3 "%VH_URL%/%~1" -o "%VH_STAGE%\%~1" || (echo install-hook.cmd: failed to download %~1& exit /b 1)
exit /b 0

:do_download
if not exist "%VH_CURL%" (echo install-hook.cmd: missing "%VH_CURL%"& exit /b 1)
if "%VH_VER%"=="latest" (set "VH_URL=https://github.com/%VH_REPO%/releases/latest/download") else (set "VH_URL=https://github.com/%VH_REPO%/releases/download/%VH_VER%")
echo install-hook.cmd: downloading Veridger hook JARs from %VH_URL% ...
call :fetch SHA256SUMS 1048576 60 || exit /b 1
call :fetch SHA256SUMS.sig 16384 60 || exit /b 1
call :verify_sig_and_tag "%VH_VER%" || exit /b 1
for %%F in (ledger-client-hook.jar ledger-hook-resident.jar ledger-cli.jar) do (call :fetch "%%F" 0 1200 || exit /b 1 & call :verify_staged_hash "%%F" || exit /b 1)
exit /b 0

:do_local
set "VH_CHK=%VH_JARS%"
call :check_path "jars directory" || exit /b 1
for %%F in (ledger-client-hook.jar ledger-hook-resident.jar) do (call :copy_plain "%%F" || exit /b 1)
for %%F in (ledger-cli.jar SHA256SUMS SHA256SUMS.sig) do (if exist "%VH_JARS%\%%F" call :copy_plain "%%F" || exit /b 1)
set "VH_SIGNED="
for %%D in ("%VH_JARS%" "%VH_STAGE%") do for %%F in (SHA256SUMS SHA256SUMS.sig) do if exist "%%~D\%%F" set "VH_SIGNED=1"
if not defined VH_SIGNED exit /b 0
set "VH_EXP_TAG=latest"
if defined VH_VERSION set "VH_EXP_TAG=%VH_VER%"
call :verify_sig_and_tag "%VH_EXP_TAG%" || exit /b 1
for %%F in (ledger-client-hook.jar ledger-hook-resident.jar) do (call :verify_staged_hash "%%F" || exit /b 1)
if exist "%VH_STAGE%\ledger-cli.jar" call :verify_staged_hash ledger-cli.jar || exit /b 1
exit /b 0

:verify_sig_and_tag
if not exist "%VH_SSHKEYGEN%" (echo install-hook.cmd: missing "%VH_SSHKEYGEN%"; add OpenSSH Client optional feature& exit /b 1)
if not exist "%VH_STAGE%\SHA256SUMS" (echo install-hook.cmd: SHA256SUMS is missing& exit /b 1)
if not exist "%VH_STAGE%\SHA256SUMS.sig" (echo install-hook.cmd: SHA256SUMS.sig is missing; unsigned releases are refused& exit /b 1)
set "VH_ALLOWED=%VH_STAGE%\allowed_signers" & set "VH_SIG_OUT=%VH_STAGE%\ssh-keygen.out"
echo veridger-release namespaces="veridger-release" %RELEASE_SIGNING_KEY%>"%VH_ALLOWED%"
rem An exit code of ssh-keygen can be negative: every code but 0 is a failure.
"%VH_SSHKEYGEN%" -Y verify -f "%VH_ALLOWED%" -I veridger-release -n veridger-release -s "%VH_STAGE%\SHA256SUMS.sig" < "%VH_STAGE%\SHA256SUMS" > "%VH_SIG_OUT%" 2>&1 || (type "%VH_SIG_OUT%" >&2 & echo install-hook.cmd: invalid SHA256SUMS signature& exit /b 1)
call :read_manifest || exit /b 1
call :check_tag || (echo install-hook.cmd: invalid release tag in SHA256SUMS& exit /b 1)
set "VH_RESOLVED_TAG=%VH_CHK%"
if not "%~1"=="latest" if not "%VH_RESOLVED_TAG%"=="%~1" (echo install-hook.cmd: signed SHA256SUMS belongs to %VH_RESOLVED_TAG%, not %~1& exit /b 1)
exit /b 0

:read_manifest
rem A line is empty, a comment (any character, so it is taken out first), or the digest and the plain name of one file; no two
rem names differ only in case. The gaps in the brackets are a space and a tab. VH_CHK gets the release of the first line.
set "VH_CHK="
rem A carriage return inside a line would hide what follows it, also in a comment; "copy /z" writes one, which a variable of a
rem "for" keeps. At the end of a line nothing follows it.
for /f %%R in ('copy /z "%~f0" nul') do "%VH_FINDSTR%" /r /c:"%%R." "%VH_STAGE%\SHA256SUMS" >nul
if not "%ERRORLEVEL%"=="1" (echo install-hook.cmd: SHA256SUMS has a malformed line& exit /b 1)
"%VH_FINDSTR%" /n "^" "%VH_STAGE%\SHA256SUMS" > "%VH_STAGE%\lines"
"%VH_FINDSTR%" /b /c:"1:# veridger-release v" "%VH_STAGE%\lines" > "%VH_STAGE%\first"
for /f "usebackq tokens=2*" %%A in ("%VH_STAGE%\first") do set "VH_CHK=%%B"
if not defined VH_CHK (echo install-hook.cmd: signed SHA256SUMS first line is not '# veridger-release vX.Y.Z'& exit /b 1)
"%VH_FINDSTR%" /v /r /c:"^[ 	]*#" "%VH_STAGE%\SHA256SUMS" > "%VH_STAGE%\entries"
"%VH_FINDSTR%" /r /c:"[^abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 	._*-]" /c:"[^ 	]\*" "%VH_STAGE%\entries" >nul
if not "%ERRORLEVEL%"=="1" (echo install-hook.cmd: SHA256SUMS has a malformed line& exit /b 1)
for /f "usebackq tokens=1,2,*" %%A in ("%VH_STAGE%\entries") do (call :manifest_entry "%%A" "%%B" "%%C" || exit /b 1)
set VH_SUM_> "%VH_STAGE%\sums" 2>nul
exit /b 0

:manifest_entry
set "VH_ENTRY=%~2" & if "%~2"=="" goto :malformed_line
if "%VH_ENTRY:~0,1%"=="*" set "VH_ENTRY=%VH_ENTRY:~1%"
if not defined VH_ENTRY goto :malformed_line
if not "%~3"=="" goto :malformed_line
if "%VH_ENTRY:~-1%"=="." goto :malformed_line
if not "%VH_ENTRY:~0,1%"=="." for /f "delims=." %%N in ("%VH_ENTRY%") do for %%R in (CON PRN AUX NUL COM0 COM1 COM2 COM3 COM4 COM5 COM6 COM7 COM8 COM9 LPT0 LPT1 LPT2 LPT3 LPT4 LPT5 LPT6 LPT7 LPT8 LPT9) do if /i "%%N"=="%%R" goto :malformed_line
call :is_sha256 "%~1" || goto :malformed_line
if defined VH_SUM_%VH_ENTRY% (echo install-hook.cmd: SHA256SUMS has more than one entry for %VH_ENTRY%& exit /b 1)
set "VH_SUM_%VH_ENTRY%=%~1"
exit /b 0
:malformed_line
echo install-hook.cmd: SHA256SUMS has a malformed line: "%~1" "%~2"
exit /b 1

:verify_staged_hash
rem The name has to be the same in case as well, which "if defined" does not see.
"%VH_FINDSTR%" /b /l /c:"VH_SUM_%~1=" "%VH_STAGE%\sums" >nul || (echo install-hook.cmd: SHA256SUMS has no entry for %~1& exit /b 1)
call set "VH_EXPECTED=%%VH_SUM_%~1%%"
call :compute_sha256 "%VH_STAGE%\%~1" || (echo install-hook.cmd: certutil gave no SHA-256 for %~1& exit /b 1)
if /i not "%VH_ACTUAL%"=="%VH_EXPECTED%" (echo install-hook.cmd: SHA-256 verification failed for %~1& exit /b 1)
exit /b 0

:compute_sha256
set "VH_ACTUAL="
"%VH_CERTUTIL%" -hashfile "%~1" SHA256 > "%VH_STAGE%\hash" 2>nul || exit /b 1
for /f "usebackq skip=1 delims=" %%H in ("%VH_STAGE%\hash") do if not defined VH_ACTUAL set "VH_ACTUAL=%%H"
if not defined VH_ACTUAL exit /b 1
set "VH_ACTUAL=%VH_ACTUAL: =%"
call :is_sha256 "%VH_ACTUAL%"
exit /b %ERRORLEVEL%

:copy_plain
set "VH_CHK=%VH_JARS%\%~1"
call :check_path "%~1" || exit /b 1
if /i "%VH_KIND:~0,1%"=="d" (echo install-hook.cmd: %~1 is not a regular file& exit /b 1)
copy /b /y "%VH_JARS%\%~1" "%VH_STAGE%\%~1" >nul || (echo install-hook.cmd: failed to copy %~1& exit /b 1)
exit /b 0

:check_path
rem Checks the path VH_CHK, which the argument names in a message, and every folder above it; VH_KIND gets its attributes.
call :check_value || (echo install-hook.cmd: "%~1" uses a refused path or character& exit /b 1)
rem Goes down from the drive, so a link is found also when the path steps back from it with "..".
set "VH_REST=%VH_CHK:/=\%"
if "%VH_REST:~0,1%"=="\" set "VH_REST=%CD:~0,2%%VH_REST%"
if not "%VH_REST:~1,1%"==":" set "VH_REST=%CD%\%VH_REST%"
if not "%VH_REST:~1,2%"==":\" (echo install-hook.cmd: "%~1" must resolve to a drive path& exit /b 1)
set "VH_CUR=%VH_REST:~0,3%" & set "VH_REST=%VH_REST:~3%"
:link_loop
set "VH_KIND=" & for %%I in ("%VH_CUR%") do set "VH_KIND=%%~aI"
if not defined VH_KIND (echo install-hook.cmd: "%~1" does not exist: "%VH_CUR%"& exit /b 1)
if not "%VH_KIND:l=%"=="%VH_KIND%" (echo install-hook.cmd: "%~1" crosses a link or junction: "%VH_CUR%"& exit /b 1)
set "VH_STEP=" & for /f "eol=\ tokens=1* delims=\" %%A in ("%VH_REST%") do (set "VH_STEP=%%A" & set "VH_REST=%%B")
if not defined VH_STEP exit /b 0
if not "%VH_CUR:~-1%"=="\" set "VH_CUR=%VH_CUR%\"
set "VH_CUR=%VH_CUR%%VH_STEP%" & goto :link_loop

:check_value
rem Refuses special characters, a UNC path and a path relative to a drive; writes no file, as it runs before there is a stage.
if not defined VH_CHK exit /b 1
if not "%VH_CHK:"=%"=="%VH_CHK:"=_%" exit /b 1
set VH_CHK| "%VH_FINDSTR%" /r "[&|<>^%%!*?;`']" >nul
if not "%ERRORLEVEL%"=="1" exit /b 1
set "VH_NORM=%VH_CHK:\=/%"
if "%VH_NORM:~0,2%"=="//" exit /b 1
if "%VH_NORM:~1,1%"==":" if not "%VH_NORM:~2,1%"=="/" exit /b 1
exit /b 0

:check_repo
set VH_CHK> "%VH_STAGE%\value" || exit /b 1
"%VH_FINDSTR%" /r /c:"\.\." /c:"=/" /c:"=\./" /c:"/$" /c:"/\.$" "%VH_STAGE%\value" >nul
if not "%ERRORLEVEL%"=="1" exit /b 1
"%VH_FINDSTR%" /r /x /c:"VH_CHK=[abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_.-]*/[abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_.-]*" "%VH_STAGE%\value" >nul || exit /b 1
for /f "tokens=1,2 delims=/" %%A in ("%VH_CHK%") do (set "VH_OWNER=%%A" & set "VH_PROJECT=%%B")
if not "%VH_OWNER:~100%%VH_PROJECT:~100%"=="" exit /b 1
exit /b 0

:check_tag
rem A number has no leading zero and at most nine digits: one version has one text, and it fits the Java commands.
set VH_CHK> "%VH_STAGE%\value" || exit /b 1
"%VH_FINDSTR%" /r /c:"[v.]0[0123456789]" /c:"[0123456789][0123456789][0123456789][0123456789][0123456789][0123456789][0123456789][0123456789][0123456789][0123456789]" "%VH_STAGE%\value" >nul
if not "%ERRORLEVEL%"=="1" exit /b 1
"%VH_FINDSTR%" /r /x /c:"VH_CHK=v[0123456789][0123456789]*\.[0123456789][0123456789]*\.[0123456789][0123456789]*" "%VH_STAGE%\value" >nul
exit /b %ERRORLEVEL%

:is_sha256
set "VH_H=%~1"
if "%VH_H:~63,1%"=="" exit /b 1
if not "%VH_H:~64,1%"=="" exit /b 1
for /f "delims=0123456789abcdefABCDEF" %%X in ("%VH_H%") do exit /b 1
exit /b 0
