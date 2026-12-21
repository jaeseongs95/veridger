@echo off
rem deploy\install-hook.cmd: thin pre-jar bootstrap for Veridger client hook installation on Windows.
rem Uses native system tools only: resolves Java, optionally downloads release JARs over HTTPS,
rem verifies Ed25519 SSHSIG on SHA256SUMS with the pinned key and line 1 ("# veridger-release vX.Y.Z"),
rem stages files in an icacls-protected directory without following reparse points, re-verifies SHA-256
rem inside that directory, then hands off directly to ledger-hook-resident.jar install-hook.
setlocal EnableExtensions DisableDelayedExpansion
set "__APPDIR__="
set "VH_SYSDIR=%__APPDIR__:~0,-1%"
for %%I in ("%VH_SYSDIR%\..") do set "SystemRoot=%%~fI"
set "windir=%SystemRoot%" & set "VH_SYS32=%SystemRoot%\System32"
set "VH_CURL=%VH_SYS32%\curl.exe" & set "VH_CERTUTIL=%VH_SYS32%\certutil.exe"
set "VH_ICACLS=%VH_SYS32%\icacls.exe" & set "VH_WHOAMI=%VH_SYS32%\whoami.exe"
set "VH_WHERE=%VH_SYS32%\where.exe" & set "VH_SSHKEYGEN=%VH_SYS32%\OpenSSH\ssh-keygen.exe"
rem Pinned Ed25519 release signing public key (fingerprint SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk).
set "RELEASE_SIGNING_KEY=ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing"
set "VH_VER=v17.0.2" & set "VH_VER_GIVEN=" & set "VH_RESOLVED_TAG="
set "VH_REPO=jaeseongs95/veridger" & set "VH_JARS=" & set "VH_JAVA="
set "VH_STAGE=" & set "VH_FORWARD="

:parse
if "%~1"=="" goto :parsed
set "VH_ARG=%~1"
if /i "%VH_ARG%"=="-h" goto :usage
if /i "%VH_ARG%"=="--help" goto :usage
if /i "%VH_ARG%"=="--version" (set "VH_K=VH_VER" & set "VH_VER_GIVEN=1" & goto :take_val)
if /i "%VH_ARG%"=="--release-tag" (set "VH_K=VH_RESOLVED_TAG" & goto :take_val)
if /i "%VH_ARG%"=="--repo" (set "VH_K=VH_REPO" & goto :take_val)
if /i "%VH_ARG%"=="--jars" (set "VH_K=VH_JARS" & goto :take_val)
if /i "%VH_ARG%"=="--java" (set "VH_K=VH_JAVA" & goto :take_val)
if /i "%VH_ARG%"=="--hosts" goto :fwd_hosts
for %%O in (--data-dir --home-dir --config-dir --cli-bin) do if /i "%VH_ARG%"=="%%O" goto :fwd_pair
if /i "%VH_ARG:~0,10%"=="--version=" (set "VH_VER=%VH_ARG:~10%" & set "VH_VER_GIVEN=1" & shift & goto :parse)
if /i "%VH_ARG:~0,14%"=="--release-tag=" (set "VH_RESOLVED_TAG=%VH_ARG:~14%" & shift & goto :parse)
if /i "%VH_ARG:~0,7%"=="--repo=" (set "VH_REPO=%VH_ARG:~7%" & shift & goto :parse)
if /i "%VH_ARG:~0,7%"=="--jars=" (set "VH_JARS=%VH_ARG:~7%" & shift & goto :parse)
if /i "%VH_ARG:~0,7%"=="--java=" (set "VH_JAVA=%VH_ARG:~7%" & shift & goto :parse)
set "VH_FORWARD=%VH_FORWARD% "%VH_ARG%"" & shift & goto :parse
:take_val
if "%~2"=="" goto :missing
set "%VH_K%=%~2" & shift & shift & goto :parse
:fwd_pair
if "%~2"=="" goto :missing
set "VH_FORWARD=%VH_FORWARD% "%VH_ARG%=%~2"" & shift & shift & goto :parse
:fwd_hosts
if "%~2"=="" goto :missing
set "VH_HOSTS=%~2" & shift & shift
:fwd_hosts_more
set "VH_NEXT=%~1"
if not defined VH_NEXT goto :fwd_hosts_done
if "%VH_NEXT:~0,2%"=="--" goto :fwd_hosts_done
if "%VH_NEXT:~0,1%"=="-" goto :fwd_hosts_done
set "VH_HOSTS=%VH_HOSTS%,%~1" & shift & goto :fwd_hosts_more
:fwd_hosts_done
set "VH_FORWARD=%VH_FORWARD% "--hosts=%VH_HOSTS%"" & goto :parse

:usage
echo Usage: deploy\install-hook.cmd [--version=latest^|vX.Y.Z] [--release-tag=vX.Y.Z] [--repo=^<owner/name^>] [--jars=^<dir^>] [--hosts=codex,claude,antigravity] [--java=^<path^>] [--data-dir=^<dir^>] [--home-dir=^<dir^>] [--config-dir=^<dir^>] [--cli-bin=^<dir^>] [--no-autostart] [--no-cli] [--no-smoke]
exit /b 0
:missing
echo install-hook.cmd: missing value for option
exit /b 1

:parsed
call :check_repo || (echo install-hook.cmd: invalid --repo value& exit /b 1)
if /i not "%VH_VER%"=="latest" call :check_tag_syntax "%VH_VER%" || (echo install-hook.cmd: invalid --version tag& exit /b 1)
if not defined VH_JAVA call :find_java || exit /b 1
if not exist "%VH_JAVA%" (echo install-hook.cmd: Java executable not found& exit /b 1)
if not exist "%VH_ICACLS%" (echo install-hook.cmd: missing %VH_ICACLS%& exit /b 1)
if not exist "%VH_CERTUTIL%" (echo install-hook.cmd: missing %VH_CERTUTIL%& exit /b 1)
call :make_stage || exit /b 1
set "VH_RC=1"
if defined VH_JARS (call :do_local || goto :done) else (call :do_download || goto :done)
set "VH_CMD_ARGS=install-hook --jars="%VH_STAGE%" --repo="%VH_REPO%" --java="%VH_JAVA%""
if defined VH_VER_GIVEN set "VH_CMD_ARGS=%VH_CMD_ARGS% --version="%VH_VER%""
if defined VH_RESOLVED_TAG set "VH_CMD_ARGS=%VH_CMD_ARGS% --release-tag="%VH_RESOLVED_TAG%""
if defined VH_FORWARD set "VH_CMD_ARGS=%VH_CMD_ARGS% %VH_FORWARD%"
"%VH_JAVA%" -jar "%VH_STAGE%\ledger-hook-resident.jar" %VH_CMD_ARGS%
set "VH_RC=%ERRORLEVEL%"
:done
if defined VH_STAGE if exist "%VH_STAGE%" rmdir /s /q "%VH_STAGE%" >nul 2>&1
exit /b %VH_RC%

:find_java
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" (set "VH_JAVA=%JAVA_HOME%\bin\java.exe" & exit /b 0)
if not exist "%VH_WHERE%" (echo install-hook.cmd: Java 25 is required& exit /b 1)
set "VH_TMP_J=%LOCALAPPDATA%\.vh-java-%RANDOM%-%RANDOM%.tmp"
if not defined LOCALAPPDATA set "VH_TMP_J=%ProgramData%\.vh-java-%RANDOM%-%RANDOM%.tmp"
"%VH_WHERE%" java.exe > "%VH_TMP_J%" 2>nul
if errorlevel 1 (del /f /q "%VH_TMP_J%" >nul 2>&1 & echo install-hook.cmd: Java 25 is required& exit /b 1)
set /p "VH_JAVA=" < "%VH_TMP_J%"
del /f /q "%VH_TMP_J%" >nul 2>&1
if not defined VH_JAVA (echo install-hook.cmd: Java 25 is required& exit /b 1)
exit /b 0

:make_stage
set "VH_BASE=%LOCALAPPDATA%"
if not defined VH_BASE set "VH_BASE=%ProgramData%"
if not defined VH_BASE (echo install-hook.cmd: cannot determine staging root directory& exit /b 1)
call :check_no_reparse "%VH_BASE%" "staging root" || exit /b 1
set "VH_SID_FILE=%VH_BASE%\.vh-sid-%RANDOM%-%RANDOM%.tmp"
"%VH_WHOAMI%" /user /fo csv /nh > "%VH_SID_FILE%" 2>nul
if errorlevel 1 (del /f /q "%VH_SID_FILE%" >nul 2>&1 & echo install-hook.cmd: whoami.exe failed& exit /b 1)
set "VH_USER_SID="
for /f "usebackq tokens=2 delims=," %%S in ("%VH_SID_FILE%") do set "VH_USER_SID=%%~S"
del /f /q "%VH_SID_FILE%" >nul 2>&1
if not defined VH_USER_SID (echo install-hook.cmd: cannot read current user SID& exit /b 1)
set "VH_TRY=0"
:make_stage_try
set /a VH_TRY+=1
if %VH_TRY% GTR 5 (echo install-hook.cmd: could not create unique staging directory& exit /b 1)
set "VH_STAGE=%VH_BASE%\veridger-hook-stage-%RANDOM%-%RANDOM%-%RANDOM%"
mkdir "%VH_STAGE%" 2>nul
if errorlevel 1 goto :make_stage_try
"%VH_ICACLS%" "%VH_STAGE%" /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" "*%VH_USER_SID%:(OI)(CI)F" >nul
if errorlevel 1 (rmdir /s /q "%VH_STAGE%" >nul 2>&1 & echo install-hook.cmd: failed to protect staging directory& exit /b 1)
call :check_no_reparse "%VH_STAGE%" "staging directory" || (rmdir /s /q "%VH_STAGE%" >nul 2>&1 & exit /b 1)
exit /b 0

:fetch
"%VH_CURL%" -fsSL --proto =https --proto-redir =https --tlsv1.2 --max-redirs 5 "%VH_URL%/%~1" -o "%VH_STAGE%\%~1" || (echo install-hook.cmd: failed to download %~1& exit /b 1)
exit /b 0

:do_download
if not exist "%VH_CURL%" (echo install-hook.cmd: missing %VH_CURL%& exit /b 1)
if /i "%VH_VER%"=="latest" (set "VH_URL=https://github.com/%VH_REPO%/releases/latest/download") else (set "VH_URL=https://github.com/%VH_REPO%/releases/download/%VH_VER%")
echo install-hook.cmd: downloading Veridger hook JARs from %VH_URL% ...
call :fetch SHA256SUMS || exit /b 1
call :fetch SHA256SUMS.sig || exit /b 1
call :verify_sig_and_tag "%VH_VER%" || exit /b 1
for %%F in (ledger-client-hook.jar ledger-hook-resident.jar ledger-cli.jar) do (call :fetch "%%F" || exit /b 1 & call :verify_staged_hash "%%F" || exit /b 1)
exit /b 0

:do_local
call :check_no_reparse "%VH_JARS%" "jars directory" || exit /b 1
set "VH_SIGNED="
if exist "%VH_JARS%\SHA256SUMS" set "VH_SIGNED=1"
if exist "%VH_JARS%\SHA256SUMS.sig" set "VH_SIGNED=1"
for %%F in (ledger-client-hook.jar ledger-hook-resident.jar) do (call :copy_plain "%VH_JARS%\%%F" "%VH_STAGE%\%%F" "%%F" || exit /b 1)
for %%F in (ledger-cli.jar SHA256SUMS SHA256SUMS.sig) do (if exist "%VH_JARS%\%%F" call :copy_plain "%VH_JARS%\%%F" "%VH_STAGE%\%%F" "%%F" || exit /b 1)
if exist "%VH_STAGE%\SHA256SUMS" set "VH_SIGNED=1"
if exist "%VH_STAGE%\SHA256SUMS.sig" set "VH_SIGNED=1"
if not defined VH_SIGNED exit /b 0
set "VH_EXP_TAG=latest"
if defined VH_VER_GIVEN set "VH_EXP_TAG=%VH_VER%"
call :verify_sig_and_tag "%VH_EXP_TAG%" || exit /b 1
for %%F in (ledger-client-hook.jar ledger-hook-resident.jar) do (call :verify_staged_hash "%%F" || exit /b 1)
if exist "%VH_STAGE%\ledger-cli.jar" call :verify_staged_hash ledger-cli.jar || exit /b 1
exit /b 0

:verify_sig_and_tag
if not exist "%VH_SSHKEYGEN%" (echo install-hook.cmd: missing %VH_SSHKEYGEN%; add OpenSSH Client optional feature& exit /b 1)
if not exist "%VH_STAGE%\SHA256SUMS" (echo install-hook.cmd: SHA256SUMS is missing& exit /b 1)
if not exist "%VH_STAGE%\SHA256SUMS.sig" (echo install-hook.cmd: SHA256SUMS.sig is missing; unsigned releases are refused& exit /b 1)
set "VH_ALLOWED=%VH_STAGE%\allowed_signers" & set "VH_SIG_OUT=%VH_STAGE%\ssh-keygen.out"
echo veridger-release namespaces="veridger-release" %RELEASE_SIGNING_KEY%>"%VH_ALLOWED%"
"%VH_SSHKEYGEN%" -Y verify -f "%VH_ALLOWED%" -I veridger-release -n veridger-release -s "%VH_STAGE%\SHA256SUMS.sig" < "%VH_STAGE%\SHA256SUMS" > "%VH_SIG_OUT%" 2>&1
if errorlevel 1 (type "%VH_SIG_OUT%" >&2 & echo install-hook.cmd: invalid SHA256SUMS signature& exit /b 1)
del /f /q "%VH_ALLOWED%" "%VH_SIG_OUT%" >nul 2>&1
set "VH_FIRST=" & set /p "VH_FIRST=" < "%VH_STAGE%\SHA256SUMS"
if not "%VH_FIRST:~0,20%"=="# veridger-release v" (echo install-hook.cmd: signed SHA256SUMS first line is not '# veridger-release vX.Y.Z'& exit /b 1)
set "VH_RESOLVED_TAG=%VH_FIRST:~19%"
call :check_tag_syntax "%VH_RESOLVED_TAG%" || (echo install-hook.cmd: invalid release tag in SHA256SUMS& exit /b 1)
if /i not "%~1"=="latest" if not "%VH_RESOLVED_TAG%"=="%~1" (echo install-hook.cmd: signed SHA256SUMS belongs to %VH_RESOLVED_TAG%, not %~1& exit /b 1)
exit /b 0

:verify_staged_hash
set "VH_SUMS=%VH_STAGE%\SHA256SUMS"
call :lookup_hash_quiet "%~1"
if not defined VH_EXPECTED (echo install-hook.cmd: SHA256SUMS missing unique entry for %~1& exit /b 1)
call :compute_sha256 "%VH_STAGE%\%~1" || exit /b 1
if /i not "%VH_ACTUAL%"=="%VH_EXPECTED%" (echo install-hook.cmd: SHA-256 verification failed for %~1& exit /b 1)
exit /b 0

:lookup_hash_quiet
set "VH_TARGET=%~1" & set "VH_EXPECTED=" & set "VH_COUNT=0"
for /f "usebackq tokens=1,2,*" %%A in ("%VH_SUMS%") do (set "VH_CA=%%A" & set "VH_CB=%%B" & set "VH_CC=%%C" & call :match_hash_line)
if not "%VH_COUNT%"=="1" set "VH_EXPECTED="
exit /b 0

:match_hash_line
if defined VH_CC exit /b 0
if "%VH_CB:~0,1%"=="*" set "VH_CB=%VH_CB:~1%"
if not "%VH_CB%"=="%VH_TARGET%" exit /b 0
call :is_sha256 "%VH_CA%" || exit /b 0
set "VH_EXPECTED=%VH_CA%" & set /a VH_COUNT+=1
exit /b 0

:compute_sha256
set "VH_ACTUAL=" & set "VH_HASH_OUT=%VH_STAGE%\hash.tmp"
"%VH_CERTUTIL%" -hashfile "%~1" SHA256 > "%VH_HASH_OUT%" 2>nul
if errorlevel 1 (del /f /q "%VH_HASH_OUT%" >nul 2>&1 & echo install-hook.cmd: certutil failed for %~1& exit /b 1)
for /f "usebackq skip=1 delims=" %%H in ("%VH_HASH_OUT%") do if not defined VH_ACTUAL set "VH_ACTUAL=%%H"
del /f /q "%VH_HASH_OUT%" >nul 2>&1
if not defined VH_ACTUAL (echo install-hook.cmd: certutil produced no hash for %~1& exit /b 1)
set "VH_ACTUAL=%VH_ACTUAL: =%"
call :is_sha256 "%VH_ACTUAL%" || (echo install-hook.cmd: invalid SHA-256 output for %~1& exit /b 1)
exit /b 0

:copy_plain
call :check_no_reparse "%~1" "%~3" || exit /b 1
set "VH_ATTR=" & for %%I in ("%~1") do set "VH_ATTR=%%~aI"
if not defined VH_ATTR (echo install-hook.cmd: %~3 is missing: %~1& exit /b 1)
if /i "%VH_ATTR:~0,1%"=="d" (echo install-hook.cmd: %~3 is not a regular file: %~1& exit /b 1)
copy /b /y "%~1" "%~2" >nul || (echo install-hook.cmd: failed to copy %~3& exit /b 1)
exit /b 0

:check_no_reparse
set "VH_CHK=%~1"
if not "%VH_CHK:"=%"=="%VH_CHK:"=_%" (echo install-hook.cmd: %~2 contains a refused quote& exit /b 1)
set "VH_NORM=%VH_CHK:\=/%"
if "%VH_NORM:~0,2%"=="//" (echo install-hook.cmd: %~2 uses a refused UNC path& exit /b 1)
set "VH_CUR=%~f1"
set "VH_NORM=%VH_CUR:\=/%"
if "%VH_NORM:~0,2%"=="//" (echo install-hook.cmd: %~2 resolved to a refused UNC path& exit /b 1)
if not "%VH_NORM:~1,1%"==":" (echo install-hook.cmd: %~2 must resolve to a drive path& exit /b 1)
:reparse_loop
if not "%VH_CUR:~3,1%"=="" if "%VH_CUR:~-1%"=="\" set "VH_CUR=%VH_CUR:~0,-1%"
set "VH_ATTR=" & for %%I in ("%VH_CUR%") do set "VH_ATTR=%%~aI"
if not defined VH_ATTR (echo install-hook.cmd: %~2 does not exist: %VH_CUR%& exit /b 1)
if not "%VH_ATTR:l=%"=="%VH_ATTR%" (echo install-hook.cmd: %~2 crosses a link or junction: %VH_CUR%& exit /b 1)
for %%I in ("%VH_CUR%\..") do set "VH_NEXT=%%~fI"
if /i "%VH_NEXT%"=="%VH_CUR%" exit /b 0
set "VH_CUR=%VH_NEXT%" & goto :reparse_loop

:check_repo
if "%VH_REPO:~0,1%"=="/" exit /b 1
if "%VH_REPO:~-1%"=="/" exit /b 1
if not "%VH_REPO: =%"=="%VH_REPO%" exit /b 1
if not "%VH_REPO:..=%"=="%VH_REPO%" exit /b 1
for /f "delims=abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_.-/" %%X in ("%VH_REPO%") do exit /b 1
for /f "tokens=1-3 delims=/" %%A in ("%VH_REPO%") do (
  if "%%A"=="" exit /b 1
  if "%%B"=="" exit /b 1
  if not "%%C"=="" exit /b 1
)
exit /b 0

:check_tag_syntax
set "VH_TAG=%~1"
if not "%VH_TAG:~0,1%"=="v" exit /b 1
for /f "tokens=1-4 delims=." %%A in ("%VH_TAG:~1%") do (
  if "%%A"=="" exit /b 1
  if "%%B"=="" exit /b 1
  if "%%C"=="" exit /b 1
  if not "%%D"=="" exit /b 1
  for /f "delims=0123456789" %%X in ("%%A%%B%%C") do exit /b 1
)
exit /b 0

:is_sha256
set "VH_H=%~1"
if "%VH_H:~63,1%"=="" exit /b 1
if not "%VH_H:~64,1%"=="" exit /b 1
for /f "delims=0123456789abcdefABCDEF" %%X in ("%VH_H%") do exit /b 1
exit /b 0
