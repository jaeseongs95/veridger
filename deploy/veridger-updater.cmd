@echo off
rem deploy\veridger-updater.cmd: thin Windows host updater invoked by Scheduled Task VeridgerUpdater-<name>.
rem Validates options and non-reparse host paths, then hands off directly to ledger-cli.jar
rem host-update apply, which handles pinned directory handles, monotonic version checks, HTTPS fetch
rem of SHA256SUMS and SHA256SUMS.sig, pinned Ed25519 signature verification, SHA-256 verification,
rem backup, optional schema migration, service restart, health polling, and rollback.
setlocal EnableExtensions DisableDelayedExpansion
set "__APPDIR__="
set "VU_SYSDIR=%__APPDIR__:~0,-1%"
for %%I in ("%VU_SYSDIR%\..") do set "SystemRoot=%%~fI"
set "windir=%SystemRoot%"
set "JVMOPTS=-Duser.timezone=UTC"

rem Pinned Ed25519 release signing public key (fingerprint SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk).
set "RELEASE_SIGNING_KEY=ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing"

set "VU_NAME=veridger"
set "VU_MCP_PORT=8765"
set "VU_ADMIN_PORT=8865"
set "VU_REPO=jaeseongs95/veridger"
set "VU_HEALTH_CEILING=600"
set "VU_LIB="
set "VU_ETC="
set "VU_JAVA="

if "%~1"=="" goto :missing_args
if /i "%~1"=="-h" goto :usage
if /i "%~1"=="--help" goto :usage
set "VU_FIRST=%~1"
if "%VU_FIRST:~0,2%"=="--" goto :parse_named
set "VU_NAME=%~1"
if not "%~2"=="" set "VU_MCP_PORT=%~2"
if not "%~3"=="" set "VU_ADMIN_PORT=%~3"
if not "%~4"=="" set "VU_REPO=%~4"
goto :validated

:missing_args
echo Usage: veridger-updater.cmd --name=^<name^> [--lib=^<dir^>] [--etc=^<dir^>] --mcp-port=^<port^> --admin-port=^<port^> --repo=^<owner/name^> [--health-ceiling=^<seconds^>] [--java=^<path^>]
exit /b 2

:usage
echo Usage: veridger-updater.cmd --name=^<name^> [--lib=^<dir^>] [--etc=^<dir^>] --mcp-port=^<port^> --admin-port=^<port^> --repo=^<owner/name^> [--health-ceiling=^<seconds^>] [--java=^<path^>]
exit /b 0

:parse_named
if "%~1"=="" goto :validated
set "VU_ARG=%~1"
if /i "%VU_ARG%"=="-h" goto :usage
if /i "%VU_ARG%"=="--help" goto :usage
if /i "%VU_ARG%"=="--name" (set "VU_K=VU_NAME" & goto :take_val)
if /i "%VU_ARG%"=="--lib" (set "VU_K=VU_LIB" & goto :take_val)
if /i "%VU_ARG%"=="--etc" (set "VU_K=VU_ETC" & goto :take_val)
if /i "%VU_ARG%"=="--mcp-port" (set "VU_K=VU_MCP_PORT" & goto :take_val)
if /i "%VU_ARG%"=="--admin-port" (set "VU_K=VU_ADMIN_PORT" & goto :take_val)
if /i "%VU_ARG%"=="--repo" (set "VU_K=VU_REPO" & goto :take_val)
if /i "%VU_ARG%"=="--health-ceiling" (set "VU_K=VU_HEALTH_CEILING" & goto :take_val)
if /i "%VU_ARG%"=="--java" (set "VU_K=VU_JAVA" & goto :take_val)
if /i "%VU_ARG:~0,7%"=="--name=" (set "VU_NAME=%VU_ARG:~7%" & goto :next_arg)
if /i "%VU_ARG:~0,6%"=="--lib=" (set "VU_LIB=%VU_ARG:~6%" & goto :next_arg)
if /i "%VU_ARG:~0,6%"=="--etc=" (set "VU_ETC=%VU_ARG:~6%" & goto :next_arg)
if /i "%VU_ARG:~0,11%"=="--mcp-port=" (set "VU_MCP_PORT=%VU_ARG:~11%" & goto :next_arg)
if /i "%VU_ARG:~0,13%"=="--admin-port=" (set "VU_ADMIN_PORT=%VU_ARG:~13%" & goto :next_arg)
if /i "%VU_ARG:~0,7%"=="--repo=" (set "VU_REPO=%VU_ARG:~7%" & goto :next_arg)
if /i "%VU_ARG:~0,17%"=="--health-ceiling=" (set "VU_HEALTH_CEILING=%VU_ARG:~17%" & goto :next_arg)
if /i "%VU_ARG:~0,7%"=="--java=" (set "VU_JAVA=%VU_ARG:~7%" & goto :next_arg)
echo veridger-updater.cmd: unknown option
exit /b 1
:take_val
if "%~2"=="" (echo veridger-updater.cmd: missing value for %VU_ARG%& exit /b 1)
set "%VU_K%=%~2"
shift
:next_arg
shift
goto :parse_named

:validated
call :check_name || (echo veridger-updater.cmd: invalid instance name& exit /b 1)
call :check_port "%VU_MCP_PORT%" || (echo veridger-updater.cmd: invalid mcp-port& exit /b 1)
call :check_port "%VU_ADMIN_PORT%" || (echo veridger-updater.cmd: invalid admin-port& exit /b 1)
call :check_positive "%VU_HEALTH_CEILING%" || (echo veridger-updater.cmd: invalid health-ceiling& exit /b 1)
call :check_repo || (echo veridger-updater.cmd: invalid repo& exit /b 1)

if not defined VU_LIB set "VU_LIB=C:\ProgramData\%VU_NAME%\lib"
if not defined VU_ETC set "VU_ETC=C:\ProgramData\%VU_NAME%\etc"
set "VU_UPD=%VU_ETC%\update"
set "VU_REQ=%VU_UPD%\request.properties"

call :check_no_reparse_ancestors "%VU_LIB%" || exit /b 1
call :check_no_reparse_ancestors "%VU_ETC%" || exit /b 1
call :check_no_reparse_if_present "%VU_UPD%" || exit /b 1
call :check_no_reparse_if_present "%VU_REQ%" || exit /b 1

if not exist "%VU_LIB%\ledger-cli.jar" (echo veridger-updater.cmd: missing ledger-cli.jar& exit /b 1)
call :check_no_reparse_if_present "%VU_LIB%\ledger-cli.jar" || exit /b 1

if not defined VU_JAVA (
  if not exist "%VU_LIB%\.updater-java" (echo veridger-updater.cmd: missing .updater-java& exit /b 1)
  call :check_no_reparse_if_present "%VU_LIB%\.updater-java" || exit /b 1
  set /p "VU_JAVA=" < "%VU_LIB%\.updater-java"
)
if not defined VU_JAVA (echo veridger-updater.cmd: Java path is empty& exit /b 1)
call :check_no_reparse_ancestors "%VU_JAVA%" || exit /b 1
if not exist "%VU_JAVA%" (echo veridger-updater.cmd: Java executable not found& exit /b 1)

"%VU_JAVA%" %JVMOPTS% -jar "%VU_LIB%\ledger-cli.jar" host-update apply --name="%VU_NAME%" --lib="%VU_LIB%" --etc="%VU_ETC%" --mcp-port="%VU_MCP_PORT%" --admin-port="%VU_ADMIN_PORT%" --repo="%VU_REPO%" --health-ceiling="%VU_HEALTH_CEILING%" --java="%VU_JAVA%"
exit /b %ERRORLEVEL%

:check_no_reparse_ancestors
set "VU_CHK=%~1"
if not "%VU_CHK:"=%"=="%VU_CHK:"=_%" (echo veridger-updater.cmd: refused path& exit /b 1)
set "VU_NORM=%VU_CHK:\=/%"
if "%VU_NORM:~0,2%"=="//" (echo veridger-updater.cmd: refused UNC path& exit /b 1)
if not "%VU_NORM:~1,1%"==":" (echo veridger-updater.cmd: expected absolute drive path& exit /b 1)
set "VU_CUR=%~f1"
:vu_anc_loop
if not "%VU_CUR:~3,1%"=="" if "%VU_CUR:~-1%"=="\" set "VU_CUR=%VU_CUR:~0,-1%"
if not exist "%VU_CUR%" exit /b 0
set "VU_ATTR="
for %%I in ("%VU_CUR%") do set "VU_ATTR=%%~aI"
if defined VU_ATTR if not "%VU_ATTR:l=%"=="%VU_ATTR%" (echo veridger-updater.cmd: refused reparse point: %VU_CUR%& exit /b 1)
for %%I in ("%VU_CUR%\..") do set "VU_NEXT=%%~fI"
if /i "%VU_NEXT%"=="%VU_CUR%" exit /b 0
set "VU_CUR=%VU_NEXT%"
goto :vu_anc_loop

:check_no_reparse_if_present
set "VU_CHK=%~1"
if not "%VU_CHK:"=%"=="%VU_CHK:"=_%" (echo veridger-updater.cmd: refused path& exit /b 1)
set "VU_NORM=%VU_CHK:\=/%"
if "%VU_NORM:~0,2%"=="//" (echo veridger-updater.cmd: refused UNC path& exit /b 1)
if not "%VU_NORM:~1,1%"==":" (echo veridger-updater.cmd: expected absolute drive path& exit /b 1)
if not exist "%~1" exit /b 0
set "VU_ATTR="
for %%I in ("%~1") do set "VU_ATTR=%%~aI"
if defined VU_ATTR if not "%VU_ATTR:l=%"=="%VU_ATTR%" (echo veridger-updater.cmd: refused reparse point: %~1& exit /b 1)
exit /b 0

:check_name
if "%VU_NAME%"=="" exit /b 1
for /f "delims=abcdefghijklmnopqrstuvwxyz" %%X in ("%VU_NAME:~0,1%") do exit /b 1
if /i "%VU_NAME:~-6%"=="-admin" exit /b 1
if "%VU_NAME:~-1%"=="-" exit /b 1
if not "%VU_NAME:~23,1%"=="" exit /b 1
for /f "delims=abcdefghijklmnopqrstuvwxyz0123456789-" %%X in ("%VU_NAME%") do exit /b 1
exit /b 0

:check_port
set "VU_P=%~1"
call :check_positive "%VU_P%" || exit /b 1
if not "%VU_P:~5,1%"=="" exit /b 1
if %VU_P% GTR 65535 exit /b 1
exit /b 0

:check_positive
set "VU_N=%~1"
if "%VU_N%"=="" exit /b 1
if "%VU_N:~0,1%"=="0" exit /b 1
for /f "delims=0123456789" %%X in ("%VU_N%") do exit /b 1
if %VU_N% LSS 1 exit /b 1
exit /b 0

:check_repo
if "%VU_REPO:~0,1%"=="/" exit /b 1
if "%VU_REPO:~-1%"=="/" exit /b 1
if not "%VU_REPO: =%"=="%VU_REPO%" exit /b 1
if not "%VU_REPO:..=%"=="%VU_REPO%" exit /b 1
for /f "delims=abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_.-/" %%X in ("%VU_REPO%") do exit /b 1
for /f "tokens=1-3 delims=/" %%A in ("%VU_REPO%") do (
  if "%%A"=="" exit /b 1
  if "%%B"=="" exit /b 1
  if not "%%C"=="" exit /b 1
)
exit /b 0
