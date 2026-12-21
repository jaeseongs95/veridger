@echo off
rem deploy\install.cmd: thin pre-jar bootstrap for Veridger server installation on Windows.
rem Uses native system tools only: validates Java path, optionally downloads release JARs over HTTPS,
rem verifies Ed25519 SSHSIG on SHA256SUMS with the pinned key and line 1 ("# veridger-release vX.Y.Z"),
rem stages files in an icacls-protected directory without following reparse points, verifies SHA-256
rem of JARs, updater, and WinSW 2.12.0 inside that directory, then hands off to ledger-cli.jar install.
rem Secret folders (common, admin, mcp) belong to the installing user with read for LocalService; nothing is handed over. Run it again as the same user.
setlocal EnableExtensions DisableDelayedExpansion
set "__APPDIR__="
set "VI_SYSDIR=%__APPDIR__:~0,-1%"
for %%I in ("%VI_SYSDIR%\..") do set "SystemRoot=%%~fI"
set "windir=%SystemRoot%" & set "VI_SYS32=%SystemRoot%\System32"
set "VI_CURL=%VI_SYS32%\curl.exe" & set "VI_CERTUTIL=%VI_SYS32%\certutil.exe"
set "VI_ICACLS=%VI_SYS32%\icacls.exe" & set "VI_WHOAMI=%VI_SYS32%\whoami.exe"
set "VI_NET=%VI_SYS32%\net.exe" & set "VI_SSHKEYGEN=%VI_SYS32%\OpenSSH\ssh-keygen.exe"
set "JVMOPTS=-Duser.timezone=UTC"
rem Pinned Ed25519 release signing public key (fingerprint SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk).
set "RELEASE_SIGNING_KEY=ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing"
set "SCRIPT_DIR=%~dp0" & set "VI_REPO=jaeseongs95/veridger"
set "VI_JAVA=" & set "VI_JARS=" & set "VI_WINSW=" & set "VI_DRIVER=" & set "VI_UPDATER=" & set "VI_VER=" & set "VI_VER_GIVEN=" & set "VI_RESOLVED_TAG=" & set "VI_STDIN=" & set "VI_STAGE=" & set "VI_FORWARD=" & set "VI_DOWNLOAD=" & set "VI_ELEVATED="
"%VI_NET%" session >nul 2>&1
if not errorlevel 1 set "VI_ELEVATED=1"
if "%~1"=="" goto :download_mode
if /i "%~1"=="-h" goto :usage
if /i "%~1"=="--help" goto :usage
if /i "%~1"=="--java" goto :lead_java_pair
if /i "%~1"=="--download" goto :download_mode
set "VI_FIRST_ARG=%~1"
if "%VI_FIRST_ARG:~0,2%"=="--" goto :parse_named
goto :legacy_args
:usage
echo Usage: deploy\install.cmd --java ^<path-to-java.exe^> [--stdin] [--jars=^<dir^>] [--winsw=^<exe^>] [--driver-jar=^<jar^>] [--driver-class=^<class^>] [--owner-account=^<acct^>] [--app-account=^<acct^>] [--jdbc-url=^<url^>] [--name=^<name^>] [--version=latest^|vX.Y.Z] [--repo=^<owner/name^>] [--non-interactive]
exit /b 0
:lead_java_pair
if "%~2"=="" (echo install.cmd: --java needs the path of java.exe& exit /b 1)
set "VI_JAVA=%~2" & shift & shift
if "%~1"=="" goto :download_mode
if /i "%~1"=="-h" goto :usage
if /i "%~1"=="--help" goto :usage
if /i "%~1"=="--download" goto :download_mode
if /i "%~1"=="--stdin" (set "VI_STDIN=--stdin" & shift)
if "%~1"=="" goto :download_mode
set "VI_FIRST_ARG=%~1"
if "%VI_FIRST_ARG:~0,2%"=="--" goto :parse_named
goto :legacy_args
:download_mode
if /i "%~1"=="--download" shift
set "VI_VER=%~1" & set "VI_DOWNLOAD=1"
goto :bootstrap
:legacy_args
if "%~7"=="" (echo install.cmd: missing arguments for positional usage& exit /b 1)
set "VI_JARS=%~1" & set "VI_WINSW=%~2" & set "VI_DRIVER=%~3"
set "VI_FORWARD=--driver-class="%~4" --owner-account="%~5" --app-account="%~6" --jdbc-url="%~7""
if not "%~8"=="" set "VI_FORWARD=%VI_FORWARD% --name="%~8""
if not "%~9"=="" set "VI_FORWARD=%VI_FORWARD% %~9"
goto :bootstrap
:parse_named
if "%~1"=="" goto :bootstrap
set "VI_ARG=%~1"
if /i "%VI_ARG%"=="-h" goto :usage
if /i "%VI_ARG%"=="--help" goto :usage
if /i "%VI_ARG%"=="--stdin" (set "VI_STDIN=--stdin" & shift & goto :parse_named)
if /i "%VI_ARG%"=="--java" (set "VI_K=VI_JAVA" & goto :take_val)
if /i "%VI_ARG%"=="--jars" (set "VI_K=VI_JARS" & goto :take_val)
if /i "%VI_ARG%"=="--winsw" (set "VI_K=VI_WINSW" & goto :take_val)
if /i "%VI_ARG%"=="--driver-jar" (set "VI_K=VI_DRIVER" & goto :take_val)
if /i "%VI_ARG%"=="--updater" (set "VI_K=VI_UPDATER" & goto :take_val)
if /i "%VI_ARG%"=="--version" (set "VI_K=VI_VER" & set "VI_VER_GIVEN=1" & goto :take_val)
if /i "%VI_ARG%"=="--repo" (set "VI_K=VI_REPO" & goto :take_val)
if /i "%VI_ARG:~0,7%"=="--java=" (set "VI_JAVA=%VI_ARG:~7%" & shift & goto :parse_named)
if /i "%VI_ARG:~0,7%"=="--jars=" (set "VI_JARS=%VI_ARG:~7%" & shift & goto :parse_named)
if /i "%VI_ARG:~0,8%"=="--winsw=" (set "VI_WINSW=%VI_ARG:~8%" & shift & goto :parse_named)
if /i "%VI_ARG:~0,13%"=="--driver-jar=" (set "VI_DRIVER=%VI_ARG:~13%" & shift & goto :parse_named)
if /i "%VI_ARG:~0,10%"=="--updater=" (set "VI_UPDATER=%VI_ARG:~10%" & shift & goto :parse_named)
if /i "%VI_ARG:~0,7%"=="--repo=" (set "VI_REPO=%VI_ARG:~7%" & shift & goto :parse_named)
if /i "%VI_ARG:~0,10%"=="--version=" (set "VI_VER=%VI_ARG:~10%" & set "VI_VER_GIVEN=1" & shift & goto :parse_named)
for %%O in (--name --platform --home --mcp-port --admin-port --mcp-host --admin-host --driver-class --owner-account --app-account --jdbc-url --schema --pg-dump --service-account --root) do if /i "%VI_ARG%"=="%%O" goto :fwd_pair
set "VI_FORWARD=%VI_FORWARD% "%VI_ARG%"" & shift & goto :parse_named
:take_val
if "%~2"=="" (echo install.cmd: missing value for %VI_ARG%& exit /b 1)
set "%VI_K%=%~2" & shift & shift & goto :parse_named
:fwd_pair
if "%~2"=="" (echo install.cmd: missing value for %VI_ARG%& exit /b 1)
set "VI_FORWARD=%VI_FORWARD% "%VI_ARG%=%~2"" & shift & shift & goto :parse_named
:bootstrap
if "%VI_VER%"=="" set "VI_VER=v18.0.0"
if not defined VI_JAVA (echo install.cmd: pass --java ^<path-to-java.exe^>; PATH is not searched& exit /b 1)
call :check_java_path || exit /b 1
call :check_repo || (echo install.cmd: invalid --repo value& exit /b 1)
if /i not "%VI_VER%"=="latest" call :check_tag_syntax "%VI_VER%" || (echo install.cmd: invalid --version tag& exit /b 1)
if not exist "%VI_ICACLS%" (echo install.cmd: missing %VI_ICACLS%& exit /b 1)
if not exist "%VI_CERTUTIL%" (echo install.cmd: missing %VI_CERTUTIL%& exit /b 1)
call :make_stage || exit /b 1
set "VI_RC=1"
if defined VI_DOWNLOAD (call :do_download || goto :done) else (call :do_local || goto :done)
if not defined VI_WINSW if defined VI_DOWNLOAD set /p "VI_WINSW=Path to winsw.exe: "
if defined VI_WINSW call :stage_winsw || goto :done
if defined VI_DRIVER call :stage_driver || goto :done
set "VI_CMD_ARGS=install --jars="%VI_STAGE%" --java="%VI_JAVA%" --repo="%VI_REPO%""
if defined VI_WINSW set "VI_CMD_ARGS=%VI_CMD_ARGS% --winsw="%VI_STAGE%\winsw.exe""
if defined VI_DRIVER set "VI_CMD_ARGS=%VI_CMD_ARGS% --driver-jar="%VI_STAGE_DRIVER%""
if exist "%VI_STAGE%\veridger-updater.cmd" set "VI_CMD_ARGS=%VI_CMD_ARGS% --updater="%VI_STAGE%\veridger-updater.cmd""
if defined VI_RESOLVED_TAG set "VI_CMD_ARGS=%VI_CMD_ARGS% --version="%VI_RESOLVED_TAG%""
if defined VI_STDIN set "VI_CMD_ARGS=%VI_CMD_ARGS% --stdin"
if defined VI_FORWARD set "VI_CMD_ARGS=%VI_CMD_ARGS% %VI_FORWARD%"
"%VI_JAVA%" %JVMOPTS% -jar "%VI_STAGE%\ledger-cli.jar" %VI_CMD_ARGS%
set "VI_RC=%ERRORLEVEL%"
:done
if defined VI_STAGE if exist "%VI_STAGE%" rmdir /s /q "%VI_STAGE%" >nul 2>&1
exit /b %VI_RC%
:pick_base
if defined VI_ELEVATED (set "VI_BASE=%ProgramData%") else (set "VI_BASE=%LOCALAPPDATA%")
if not defined VI_BASE (if defined VI_ELEVATED (set "VI_BASE=%LOCALAPPDATA%") else (set "VI_BASE=%ProgramData%"))
if not defined VI_BASE (echo install.cmd: cannot determine staging root directory& exit /b 1)
exit /b 0
:make_stage
call :pick_base || exit /b 1
call :check_no_reparse "%VI_BASE%" "staging root" || exit /b 1
set "VI_USER_SID=" & set "VI_TRY=0"
if not defined VI_ELEVATED call :read_user_sid || exit /b 1
:make_stage_try
set /a VI_TRY+=1
if %VI_TRY% GTR 5 (echo install.cmd: could not create unique staging directory& exit /b 1)
set "VI_STAGE=%VI_BASE%\veridger-install-%RANDOM%-%RANDOM%-%RANDOM%"
mkdir "%VI_STAGE%" 2>nul
if errorlevel 1 goto :make_stage_try
if defined VI_ELEVATED ("%VI_ICACLS%" "%VI_STAGE%" /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" >nul) else ("%VI_ICACLS%" "%VI_STAGE%" /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" "*%VI_USER_SID%:(OI)(CI)F" >nul)
if errorlevel 1 (rmdir /s /q "%VI_STAGE%" >nul 2>&1 & echo install.cmd: failed to protect staging directory& exit /b 1)
call :check_no_reparse "%VI_STAGE%" "staging directory" || (rmdir /s /q "%VI_STAGE%" >nul 2>&1 & exit /b 1)
exit /b 0
:read_user_sid
set "VI_SID_FILE=%VI_BASE%\.vi-sid-%RANDOM%-%RANDOM%.tmp"
"%VI_WHOAMI%" /user /fo csv /nh > "%VI_SID_FILE%" 2>nul
if errorlevel 1 (del /f /q "%VI_SID_FILE%" >nul 2>&1 & echo install.cmd: whoami.exe failed& exit /b 1)
for /f "usebackq tokens=2 delims=," %%S in ("%VI_SID_FILE%") do set "VI_USER_SID=%%~S"
del /f /q "%VI_SID_FILE%" >nul 2>&1
if not defined VI_USER_SID (echo install.cmd: cannot read current user SID& exit /b 1)
exit /b 0
:fetch
"%VI_CURL%" -fsSL --proto =https --proto-redir =https --tlsv1.2 --max-redirs 5 "%VI_URL%/%~1" -o "%VI_STAGE%\%~1" || (echo install.cmd: failed to download %~1& exit /b 1)
exit /b 0
:do_download
if not exist "%VI_CURL%" (echo install.cmd: missing %VI_CURL%& exit /b 1)
if /i "%VI_VER%"=="latest" (set "VI_URL=https://github.com/%VI_REPO%/releases/latest/download") else (set "VI_URL=https://github.com/%VI_REPO%/releases/download/%VI_VER%")
echo install.cmd: downloading Veridger release artifacts from %VI_URL% ...
call :fetch SHA256SUMS || exit /b 1
call :fetch SHA256SUMS.sig || exit /b 1
call :verify_sig_and_tag "%VI_VER%" || exit /b 1
for %%F in (ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar) do (call :fetch "%%F" || exit /b 1 & call :verify_staged_hash "%%F" || exit /b 1)
set "VI_SUMS=%VI_STAGE%\SHA256SUMS"
call :lookup_hash_quiet veridger-updater.cmd
if defined VI_EXPECTED (call :fetch veridger-updater.cmd || exit /b 1 & call :verify_staged_hash veridger-updater.cmd || exit /b 1)
exit /b 0
:do_local
if not defined VI_JARS (echo install.cmd: missing --jars directory& exit /b 1)
call :check_no_reparse "%VI_JARS%" "jars directory" || exit /b 1
set "VI_SIGNED="
if exist "%VI_JARS%\SHA256SUMS" set "VI_SIGNED=1"
if exist "%VI_JARS%\SHA256SUMS.sig" set "VI_SIGNED=1"
for %%F in (ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar) do (call :copy_plain "%VI_JARS%\%%F" "%VI_STAGE%\%%F" "%%F" || exit /b 1)
for %%F in (SHA256SUMS SHA256SUMS.sig) do (if exist "%VI_JARS%\%%F" call :copy_plain "%VI_JARS%\%%F" "%VI_STAGE%\%%F" "%%F" || exit /b 1)
if defined VI_UPDATER (call :copy_plain "%VI_UPDATER%" "%VI_STAGE%\veridger-updater.cmd" "veridger-updater.cmd" || exit /b 1) else if exist "%VI_JARS%\veridger-updater.cmd" (call :copy_plain "%VI_JARS%\veridger-updater.cmd" "%VI_STAGE%\veridger-updater.cmd" "veridger-updater.cmd" || exit /b 1) else if exist "%SCRIPT_DIR%veridger-updater.cmd" call :copy_plain "%SCRIPT_DIR%veridger-updater.cmd" "%VI_STAGE%\veridger-updater.cmd" "veridger-updater.cmd" || exit /b 1
if exist "%VI_STAGE%\SHA256SUMS" set "VI_SIGNED=1"
if exist "%VI_STAGE%\SHA256SUMS.sig" set "VI_SIGNED=1"
if not defined VI_SIGNED exit /b 0
set "VI_EXP_TAG=latest"
if defined VI_VER_GIVEN set "VI_EXP_TAG=%VI_VER%"
call :verify_sig_and_tag "%VI_EXP_TAG%" || exit /b 1
for %%F in (ledger-cli.jar ledger-mcp-server.jar ledger-admin-web.jar) do (call :verify_staged_hash "%%F" || exit /b 1)
if exist "%VI_STAGE%\veridger-updater.cmd" call :verify_staged_hash veridger-updater.cmd || exit /b 1
exit /b 0
:verify_sig_and_tag
if not exist "%VI_SSHKEYGEN%" (echo install.cmd: missing %VI_SSHKEYGEN%; add OpenSSH Client optional feature& exit /b 1)
if not exist "%VI_STAGE%\SHA256SUMS" (echo install.cmd: SHA256SUMS is missing& exit /b 1)
if not exist "%VI_STAGE%\SHA256SUMS.sig" (echo install.cmd: SHA256SUMS.sig is missing; unsigned releases are refused& exit /b 1)
set "VI_ALLOWED=%VI_STAGE%\allowed_signers" & set "VI_SIG_OUT=%VI_STAGE%\ssh-keygen.out"
echo veridger-release namespaces="veridger-release" %RELEASE_SIGNING_KEY%>"%VI_ALLOWED%"
"%VI_SSHKEYGEN%" -Y verify -f "%VI_ALLOWED%" -I veridger-release -n veridger-release -s "%VI_STAGE%\SHA256SUMS.sig" < "%VI_STAGE%\SHA256SUMS" > "%VI_SIG_OUT%" 2>&1
if errorlevel 1 (type "%VI_SIG_OUT%" >&2 & echo install.cmd: invalid SHA256SUMS signature& exit /b 1)
del /f /q "%VI_ALLOWED%" "%VI_SIG_OUT%" >nul 2>&1
set "VI_FIRST=" & set /p "VI_FIRST=" < "%VI_STAGE%\SHA256SUMS"
if not "%VI_FIRST:~0,20%"=="# veridger-release v" (echo install.cmd: signed SHA256SUMS first line is not '# veridger-release vX.Y.Z'& exit /b 1)
set "VI_RESOLVED_TAG=%VI_FIRST:~19%"
call :check_tag_syntax "%VI_RESOLVED_TAG%" || (echo install.cmd: invalid release tag in SHA256SUMS& exit /b 1)
if /i not "%~1"=="latest" if not "%VI_RESOLVED_TAG%"=="%~1" (echo install.cmd: signed SHA256SUMS belongs to %VI_RESOLVED_TAG%, not %~1& exit /b 1)
exit /b 0
:verify_staged_hash
set "VI_SUMS=%VI_STAGE%\SHA256SUMS"
call :lookup_hash_quiet "%~1"
if not defined VI_EXPECTED (echo install.cmd: SHA256SUMS missing unique entry for %~1& exit /b 1)
call :compute_sha256 "%VI_STAGE%\%~1" || exit /b 1
if /i not "%VI_ACTUAL%"=="%VI_EXPECTED%" (echo install.cmd: SHA-256 verification failed for %~1& exit /b 1)
exit /b 0
:lookup_hash_quiet
set "VI_TARGET=%~1" & set "VI_EXPECTED=" & set "VI_COUNT=0"
for /f "usebackq tokens=1,2,*" %%A in ("%VI_SUMS%") do (set "VI_CA=%%A" & set "VI_CB=%%B" & set "VI_CC=%%C" & call :match_hash_line)
if not "%VI_COUNT%"=="1" set "VI_EXPECTED="
exit /b 0
:match_hash_line
if defined VI_CC exit /b 0
if "%VI_CB:~0,1%"=="*" set "VI_CB=%VI_CB:~1%"
if not "%VI_CB%"=="%VI_TARGET%" exit /b 0
call :is_sha256 "%VI_CA%" || exit /b 0
set "VI_EXPECTED=%VI_CA%" & set /a VI_COUNT+=1
exit /b 0
:compute_sha256
set "VI_ACTUAL=" & set "VI_HASH_OUT=%VI_STAGE%\hash.tmp"
"%VI_CERTUTIL%" -hashfile "%~1" SHA256 > "%VI_HASH_OUT%" 2>nul
if errorlevel 1 (del /f /q "%VI_HASH_OUT%" >nul 2>&1 & echo install.cmd: certutil failed for %~1& exit /b 1)
for /f "usebackq skip=1 delims=" %%H in ("%VI_HASH_OUT%") do if not defined VI_ACTUAL set "VI_ACTUAL=%%H"
del /f /q "%VI_HASH_OUT%" >nul 2>&1
if not defined VI_ACTUAL (echo install.cmd: certutil produced no hash for %~1& exit /b 1)
set "VI_ACTUAL=%VI_ACTUAL: =%"
call :is_sha256 "%VI_ACTUAL%" || (echo install.cmd: invalid SHA-256 output for %~1& exit /b 1)
exit /b 0
:stage_winsw
call :copy_plain "%VI_WINSW%" "%VI_STAGE%\winsw.exe" "winsw.exe" || exit /b 1
call :compute_sha256 "%VI_STAGE%\winsw.exe" || exit /b 1
for %%H in (05b82d46ad331cc16bdc00de5c6332c1ef818df8ceefcd49c726553209b3a0da 0c21327463a43a61f2efb227ec4afd2467fde91618cc725148c1099001ca91ae b5066b7bbdfba1293e5d15cda3caaea88fbeab35bd5b38c41c913d492aadfc4f 923111c7142b3dc783a3c722b19b8a21bcb78222d7a136ac33f0ca8a29f4cb66 136ee80eb6493f45310716ab764bf958716f2f1ace00d920d45f60e792a24812) do if /i "%VI_ACTUAL%"=="%%H" exit /b 0
echo install.cmd: winsw.exe SHA-256 (%VI_ACTUAL%) does not match WinSW 2.12.0
exit /b 1
:stage_driver
for %%D in ("%VI_DRIVER%") do set "VI_DRV_NAME=%%~nxD"
if /i not "%VI_DRV_NAME:~-4%"==".jar" (echo install.cmd: JDBC driver must end in .jar& exit /b 1)
mkdir "%VI_STAGE%\driver" || exit /b 1
set "VI_STAGE_DRIVER=%VI_STAGE%\driver\%VI_DRV_NAME%"
call :copy_plain "%VI_DRIVER%" "%VI_STAGE_DRIVER%" "JDBC driver" || exit /b 1
call :compute_sha256 "%VI_STAGE_DRIVER%" || exit /b 1
echo install.cmd: the JDBC driver %VI_DRV_NAME% that is installed has SHA-256 %VI_ACTUAL%. Check that it is the one its publisher gives.
exit /b 0
:copy_plain
call :check_no_reparse "%~1" "%~3" || exit /b 1
set "VI_ATTR=" & for %%I in ("%~1") do set "VI_ATTR=%%~aI"
if not defined VI_ATTR (echo install.cmd: %~3 is missing: %~1& exit /b 1)
if /i "%VI_ATTR:~0,1%"=="d" (echo install.cmd: %~3 is not a regular file: %~1& exit /b 1)
copy /b /y "%~1" "%~2" >nul || (echo install.cmd: failed to copy %~3& exit /b 1)
exit /b 0
:check_java_path
set "VI_CHK=%VI_JAVA%"
call :reject_unc_and_bad_chars || (echo install.cmd: --java contains a refused path or character& exit /b 1)
set "VI_NORM=%VI_JAVA:\=/%"
if not "%VI_NORM:~1,1%"==":" (echo install.cmd: --java must be an absolute drive path& exit /b 1)
if /i not "%VI_JAVA:~-8%"=="java.exe" (echo install.cmd: --java must point to java.exe& exit /b 1)
call :check_no_reparse "%VI_JAVA%" "--java" || exit /b 1
set "VI_ATTR=" & for %%I in ("%VI_JAVA%") do set "VI_ATTR=%%~aI"
if not defined VI_ATTR (echo install.cmd: --java does not exist& exit /b 1)
if /i "%VI_ATTR:~0,1%"=="d" (echo install.cmd: --java must be a file, not a directory& exit /b 1)
exit /b 0
:check_no_reparse
set "VI_CHK=%~1"
call :reject_unc_and_bad_chars || (echo install.cmd: %~2 uses a refused path or character& exit /b 1)
set "VI_CUR=%~f1" & set "VI_CHK=%~f1"
call :reject_unc_and_bad_chars || (echo install.cmd: %~2 resolved to a refused path& exit /b 1)
set "VI_NORM=%VI_CUR:\=/%"
if not "%VI_NORM:~1,1%"==":" (echo install.cmd: %~2 must resolve to a drive path& exit /b 1)
:reparse_loop
if not "%VI_CUR:~3,1%"=="" if "%VI_CUR:~-1%"=="\" set "VI_CUR=%VI_CUR:~0,-1%"
set "VI_ATTR=" & for %%I in ("%VI_CUR%") do set "VI_ATTR=%%~aI"
if not defined VI_ATTR (echo install.cmd: %~2 does not exist: %VI_CUR%& exit /b 1)
if not "%VI_ATTR:l=%"=="%VI_ATTR%" (echo install.cmd: %~2 crosses a link or junction: %VI_CUR%& exit /b 1)
for %%I in ("%VI_CUR%\..") do set "VI_NEXT=%%~fI"
if /i "%VI_NEXT%"=="%VI_CUR%" exit /b 0
set "VI_CUR=%VI_NEXT%" & goto :reparse_loop
:reject_unc_and_bad_chars
if not "%VI_CHK:"=%"=="%VI_CHK:"=_%" exit /b 1
set "VI_NORM=%VI_CHK:\=/%"
if "%VI_NORM:~0,2%"=="//" exit /b 1
if not "%VI_CHK:&=%"=="%VI_CHK%" exit /b 1
if not "%VI_CHK:|=%"=="%VI_CHK%" exit /b 1
if not "%VI_CHK:^=%"=="%VI_CHK%" exit /b 1
if not "%VI_CHK:<=%"=="%VI_CHK%" exit /b 1
if not "%VI_CHK:>=%"=="%VI_CHK%" exit /b 1
if not "%VI_CHK:;=%"=="%VI_CHK%" exit /b 1
if not "%VI_CHK:'=%"=="%VI_CHK%" exit /b 1
if not "%VI_CHK:`=%"=="%VI_CHK%" exit /b 1
if not "%VI_CHK:!=%"=="%VI_CHK%" exit /b 1
for /f "tokens=1,2 delims==" %%A in ("x%VI_CHK%x") do if not "%%B"=="" exit /b 1
if defined VI_STAGE (set "VI_PCT_TMP=%VI_STAGE%\.chk-%RANDOM%.tmp") else (call :pick_base || exit /b 1 & set "VI_PCT_TMP=%VI_BASE%\.vi-chk-%RANDOM%.tmp")
set VI_CHK > "%VI_PCT_TMP%"
"%VI_SYS32%\findstr.exe" /l /c:"%%" "%VI_PCT_TMP%" >nul 2>&1
if not errorlevel 1 (del /f /q "%VI_PCT_TMP%" >nul 2>&1 & exit /b 1)
del /f /q "%VI_PCT_TMP%" >nul 2>&1 & exit /b 0
:check_repo
if "%VI_REPO:~0,1%"=="/" exit /b 1
if "%VI_REPO:~-1%"=="/" exit /b 1
if not "%VI_REPO: =%"=="%VI_REPO%" exit /b 1
if not "%VI_REPO:..=%"=="%VI_REPO%" exit /b 1
for /f "delims=abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_.-/" %%X in ("%VI_REPO%") do exit /b 1
for /f "tokens=1-3 delims=/" %%A in ("%VI_REPO%") do (if "%%A"=="" exit /b 1) & (if "%%B"=="" exit /b 1) & (if not "%%C"=="" exit /b 1)
exit /b 0
:check_tag_syntax
set "VI_TAG=%~1"
if not "%VI_TAG:~0,1%"=="v" exit /b 1
for /f "tokens=1-4 delims=." %%A in ("%VI_TAG:~1%") do (if "%%A"=="" exit /b 1) & (if "%%B"=="" exit /b 1) & (if "%%C"=="" exit /b 1) & (if not "%%D"=="" exit /b 1) & (for /f "delims=0123456789" %%X in ("%%A%%B%%C") do exit /b 1)
exit /b 0
:is_sha256
set "VI_H=%~1"
if "%VI_H:~63,1%"=="" exit /b 1
if not "%VI_H:~64,1%"=="" exit /b 1
for /f "delims=0123456789abcdefABCDEF" %%X in ("%VI_H%") do exit /b 1
exit /b 0
