@echo off
rem deploy\install.cmd: the installer of veridger for Windows (a personal PC or a Windows server). Thin on purpose,
rem like deploy/install.sh: it starts only what Java cannot do (optional verified release download, WinSW/sc.exe service
rem management, and registering the least-privilege host updater task) and delegates validation, ACLs, jars, settings,
rem secrets, tokens, driver registration, and schema setup to `java -jar ledger-cli.jar`.
rem Documentation it follows: Spring Boot, "Installing Spring Boot Applications", section "Microsoft Windows Services"
rem (WinSW): https://docs.spring.io/spring-boot/how-to/deployment/installing.html ; the LocalService account:
rem https://learn.microsoft.com/en-us/windows/win32/services/localservice-account ; sc config (obj=):
rem https://learn.microsoft.com/en-us/windows-server/administration/windows-commands/sc-config
rem
rem Non-interactive usage:
rem   deploy\install.cmd --java <java-exe> [--stdin] <jars-dir> <winsw.exe> <driver-jar> <driver-class> <owner-account> <app-account> "<jdbc-url>" ["<name>" ["<more render-deploy options>"]]
rem
rem One-stop interactive/release usage (downloads the release JARs from GitHub Releases, verifies the SSH signature of SHA256SUMS
rem with the pinned release key and then the SHA-256 of each file, and installs nothing if either fails):
rem   deploy\install.cmd --java <java-exe> --download [latest|v17.0.2]
rem The default version is the release this script belongs to; "latest" takes the newest release and verifies it the same way.
rem
rem The Java is required: give --java <path-to-java.exe> as the very first argument, before --stdin, --download and the others:
rem deploy\install.cmd --java "C:\Program Files\Eclipse Adoptium\jdk-25\bin\java.exe" [--stdin] <jars-dir> ... (a path with a space is put
rem in quotes). The installer runs that java and registers the services with it. The PATH is never searched for a java: the script runs
rem with administrator rights, so what it runs comes only from places that administrators alone can change.
rem The path is checked before anything else happens: it has to be an existing java.exe file that only administrators can change (no
rem folder on its way is a link or junction, and no account other than SYSTEM, Administrators and TrustedInstaller owns it or may
rem change it, its folder or the folder of the JDK, or replace a folder above). The names in it (and in the home of the
rem installation) are written into the definitions of the services, so they have letters (of any script: a folder of Korean letters
rem is fine), digits, parentheses (as in "Program Files (x86)") and . _ + - only, and --java also spaces. Every other character (a
rem quote, % & | ^ ! ; and so on) is refused: it would have to be escaped in every file the path is written to.
rem
rem The secret folder (common, admin, mcp) and secrets belong to the installing user with read for LocalService
rem (nothing is handed over). Run it again as the same user. Passwords are never given on a command line.
rem A 1.x installation cannot be upgraded by this release (see the compatibility policy).
rem Set VERIDGER_PG_DUMP to the full path of pg_dump.exe to enable automatic PostgreSQL schema updates.
setlocal EnableExtensions DisableDelayedExpansion
rem Windows PowerShell 5.1 below gets no PSModulePath from the caller: PowerShell 7 hands down a module path of its own, in which
rem 5.1 cannot load its built-in modules (Get-FileHash, for one); without the variable 5.1 takes its default module path.
set "PSModulePath="
rem The accounts that may own and change what an administrator runs: SYSTEM, Administrators and TrustedInstaller. A java.exe and the
rem folders on its way, and the folder the release files are copied to, are accepted only when no other account can change them.
set "VI_TRUSTED=S-1-5-18 S-1-5-32-544 S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464"
set "VI_STAGE_OWNER=S-1-5-32-544"
rem The programs of Windows that this script runs come from the folder of the cmd.exe that runs it (__APPDIR__, which no
rem variable of the caller sets; that is the system folder), never from SystemRoot or the PATH: the script may run with
rem administrator rights, and the environment of its caller chooses no program for it. The programs it starts get the
rem Windows folder above that folder as SystemRoot and windir.
set "__APPDIR__="
set "VI_SYS32=%__APPDIR__:~0,-1%"
if not exist "%VI_SYS32%\WindowsPowerShell\v1.0\powershell.exe" (echo install.cmd: the folder of cmd.exe, %VI_SYS32%, is not the system folder of Windows& exit /b 1)
for %%I in ("%VI_SYS32%\..") do set "SystemRoot=%%~fI"
set "windir=%SystemRoot%"
set "STDIN="
set "DL_DIR="
set "SCRIPT_DIR=%~dp0"
set "VI_SELF=%~f0"
set "JAVA_ARG="
if /i not "%~1"=="--java" goto :args
if "%~2"=="" (echo install.cmd: --java needs the path of java.exe& exit /b 1)
set "VI_JAVA_ARG=%~2"
call :check_java_arg || exit /b 1
set "VI_TRUST_FILE=%VI_JAVA_ARG%"
call :check_trusted_file || exit /b 1
set "JAVA_ARG=%VI_JAVA_ARG:\=/%"
shift
shift
:args
if /i "%~1"=="--download" goto :download_mode
if "%~1"=="" goto :download_mode
if /i "%~1"=="--stdin" (
  set "STDIN=--stdin"
  shift
)
if "%~7"=="" (
  echo install.cmd: arguments are missing: see the header of this file
  exit /b 1
)
set "JARS_ARG=%~1"
set "WINSW_ARG=%~2"
set "DRV_JAR_ARG=%~3"
set "DRV_CLS_ARG=%~4"
set "OWNER_ARG=%~5"
set "APP_ARG=%~6"
set "JDBC_ARG=%~7"
set "NAME=%~8"
set "MORE_ARG=%~9"
goto :run_install

:download_mode
set "VI_VER=%~2"
if "%VI_VER%"=="" set "VI_VER=v17.0.2"
set "DL_DIR="
for /f "usebackq delims=" %%G in (`call "%VI_SYS32%\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -Command "Join-Path ([Environment]::GetFolderPath('CommonApplicationData')) ('veridger-release-' + [guid]::NewGuid().ToString('N'))"`) do set "DL_DIR=%%G"
if not defined DL_DIR (
  echo install.cmd: failed to generate download directory path
  exit /b 1
)
set "VI_DIR=%DL_DIR%"
echo install.cmd: downloading Veridger release (%VI_VER%) and verifying the signature of SHA256SUMS and the SHA-256 of each file ...
set "VI_MODE=download"
call :run_ps || (if exist "%DL_DIR%" rmdir /s /q "%DL_DIR%" & exit /b 1)
set "JARS_ARG=%DL_DIR%"
set /p "WINSW_ARG=Path to winsw.exe: "
set /p "DRV_JAR_ARG=Path to JDBC driver JAR: "
set /p "DRV_CLS_ARG=JDBC driver class [org.postgresql.Driver]: "
if "%DRV_CLS_ARG%"=="" set "DRV_CLS_ARG=org.postgresql.Driver"
set /p "OWNER_ARG=Database DDL owner account [ledger_owner]: "
if "%OWNER_ARG%"=="" set "OWNER_ARG=ledger_owner"
set /p "APP_ARG=Database application account [ledger_app]: "
if "%APP_ARG%"=="" set "APP_ARG=ledger_app"
set /p "JDBC_ARG=JDBC URL (e.g. jdbc:postgresql://127.0.0.1:5432/veridger): "
set /p "NAME=Instance name (empty for default): "
set "MORE_ARG="

:run_install
if not defined DL_DIR call :verify_local || exit /b 1
rem no java runs before this line: the checks of the release files above are Windows PowerShell only
if not defined JAVA_ARG (
  echo install.cmd: give the java.exe of a Java 25 with --java ^<path-to-java.exe^> as the first argument; the PATH is not searched
  call :unstage
  exit /b 1
)
set "JAVA=%JAVA_ARG%"
set "JAVA=%JAVA:\=/%"
rem The release files are copied to a folder that only administrators can change and checked there again; every jar that this
rem script runs or installs comes from that copy, so nothing can replace a file between its check and its use.
call :stage || (call :unstage & exit /b 1)
call :install_staged
set "VI_RC=%ERRORLEVEL%"
call :unstage
exit /b %VI_RC%

:install_staged
set "CLIJAR=%JARS_ARG%\ledger-cli.jar" & set "JVMOPTS=-Duser.timezone=UTC"
if "%NAME%"=="" call :ask instance-name NAME abcdefghijklmnopqrstuvwxyz0123456789- || exit /b 1
call :ask mcp-port MCPPORT 0123456789 || exit /b 1
call :ask admin-port ADMINPORT 0123456789 || exit /b 1
set "VI_NAME=%NAME%"
set "VI_MORE=%MORE_ARG%"
set "VI_MCP=%MCPPORT%"
set "VI_ADMIN=%ADMINPORT%"
"%VI_SYS32%\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -Command ^
  "$n = $env:VI_NAME; if ($n -notmatch '^[a-z][a-z0-9-]{0,22}$' -or $n.EndsWith('-')) { exit 1 }" || (echo install.cmd: invalid instance name& exit /b 1)
set "MCPPORT=" & set "ADMINPORT="
rem The two ports are checked by Windows PowerShell, which writes them only when both are valid: for /f reads the output of a
rem command and never its exit code, so a refused value is no output at all. An option given twice, a value that is no number,
rem and a number of more than five digits (which [int] could not hold) or outside 1..65535 are refused.
for /f "usebackq tokens=1,2 delims=:" %%A in (`call "%VI_SYS32%\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -Command "$ErrorActionPreference='Stop'; $m=$env:VI_MCP; $a=$env:VI_ADMIN; $raw=[string]$env:VI_MORE; $mo=[regex]::Matches($raw,'--mcp-port(?:=|\s+)(\S*)'); $ao=[regex]::Matches($raw,'--admin-port(?:=|\s+)(\S*)'); if ($mo.Count -gt 1 -or $ao.Count -gt 1) { exit 1 }; if ($mo.Count -eq 1) { $m=$mo[0].Groups[1].Value }; if ($ao.Count -eq 1) { $a=$ao[0].Groups[1].Value }; foreach ($p in @($m, $a)) { if ($p -notmatch '^[0-9]{1,5}$' -or [int]$p -lt 1 -or [int]$p -gt 65535) { exit 1 } }; Write-Output ($m + ':' + $a)"`) do (set "MCPPORT=%%A" & set "ADMINPORT=%%B")
if not defined MCPPORT (
  echo install.cmd: invalid port value
  exit /b 1
)
if not defined ADMINPORT (
  echo install.cmd: invalid port value
  exit /b 1
)
set "SVC=%NAME%" & set "ADMIN=%NAME%-admin"
set "ACCOUNT=NT AUTHORITY\LocalService"
set "WHOME=C:\ProgramData\%NAME%" & set "HOME=C:/ProgramData/%NAME%"
set RENDER=--platform=windows "--home=%HOME%" "--name=%NAME%" "--java=%JAVA%" "--jdbc-url=%JDBC_ARG%" "--app-account=%APP_ARG%" %MORE_ARG%
set JARCMD="%JAVA%" %JVMOPTS% -jar "%WHOME%\lib\ledger-cli.jar"
set CLI=%JARCMD% --ledger.secrets.home=%HOME%/etc
"%JAVA%" %JVMOPTS% -jar "%JARS_ARG%\ledger-cli.jar" --ledger.secrets.home=C:/nonexistent render-deploy --check %RENDER% || exit /b 1

for %%S in (%SVC% %ADMIN%) do for /f "skip=2 tokens=3" %%A in ('call "%VI_SYS32%\sc.exe" query %%S 2^>nul') do if "%%A"=="4" set "UP=1" & set "UP_%%S=1"
for %%S in (%SVC% %ADMIN%) do if exist "%WHOME%\lib\%%S.exe" "%WHOME%\lib\%%S.exe" stop /stopwait >nul 2>&1
call :steps || goto :fail
echo install.cmd: done. Check the MCP server with: %CLI% mcp-check --url=http://127.0.0.1:%MCPPORT%/mcp
exit /b 0

:steps
"%JAVA%" %JVMOPTS% -jar "%JARS_ARG%\ledger-cli.jar" --ledger.secrets.home=C:/nonexistent prepare-host "--jars=%JARS_ARG%" "--winsw=%WINSW_ARG%" "--driver-jar=%DRV_JAR_ARG%" %RENDER% || exit /b 1
set "VI_LIB=%WHOME%\lib"
set "VI_JAVA=%JAVA%"
"%VI_SYS32%\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -Command ^
  "$ErrorActionPreference='Stop';" ^
  "Add-Type -AssemblyName System.IO.Compression.FileSystem;" ^
  "[System.IO.File]::WriteAllText((Join-Path $env:VI_LIB '.updater-java'), $env:VI_JAVA);" ^
  "$jp = Join-Path $env:VI_LIB 'ledger-cli.jar';" ^
  "if (Test-Path -LiteralPath $jp -PathType Leaf) { $z = [System.IO.Compression.ZipFile]::OpenRead($jp); try { $e = $z.GetEntry('META-INF/MANIFEST.MF'); if ($e) { $sr = New-Object System.IO.StreamReader($e.Open()); try { while ($null -ne ($ln = $sr.ReadLine())) { if ($ln -match '^Implementation-Version:\s*([0-9]+\.[0-9]+\.[0-9]+)') { [System.IO.File]::WriteAllText((Join-Path $env:VI_LIB '.installed-version'), ($Matches[1] + [Environment]::NewLine), [System.Text.UTF8Encoding]::new($false)); break } } } finally { $sr.Dispose() } } } finally { $z.Dispose() } }" || (echo install.cmd: failed to write updater metadata (.updater-java / .installed-version)& exit /b 1)
%CLI% secret-set ledger.jdbc.password --if-absent %STDIN% || exit /b 1
%CLI% token-generate ledger.admin.token --print || exit /b 1
%CLI% token-generate ledger.mcp.token --print "--copy-to=ledger.admin.agent-token" || exit /b 1
for %%D in ("%DRV_JAR_ARG%") do set "DRV_NAME=%%~nxD"
%CLI% driver-register "--jar=%HOME%/etc/drivers/%DRV_NAME%" "--class=%DRV_CLS_ARG%" || exit /b 1
if defined VERIDGER_PG_DUMP (
  if not "%DRV_CLS_ARG%"=="org.postgresql.Driver" (
    echo install.cmd: automatic schema updates require org.postgresql.Driver
    exit /b 1
  )
  %JARCMD% host-update provision "--lib=%WHOME%\lib" "--etc=%WHOME%\etc" "--driver-jar=%DRV_JAR_ARG%" "--pg-dump=%VERIDGER_PG_DUMP%" "--owner-account=%OWNER_ARG%" "--jdbc-url=%JDBC_ARG%" "--app-account=%APP_ARG%" %STDIN% || exit /b 1
  %CLI% setup "--owner-account=%OWNER_ARG%" "--app-account=%APP_ARG%" --stdin < "%WHOME%\lib\schema-update\owner-password" || exit /b 1
) else (
  %CLI% setup "--owner-account=%OWNER_ARG%" "--app-account=%APP_ARG%" %STDIN% || exit /b 1
)
for %%S in (%SVC% %ADMIN%) do "%WHOME%\lib\%%S.exe" uninstall >nul 2>&1 & "%WHOME%\lib\%%S.exe" install && "%VI_SYS32%\sc.exe" config %%S obj= "%ACCOUNT%" >nul || exit /b 1
for %%S in (%SVC% %ADMIN%) do "%WHOME%\lib\%%S.exe" start || exit /b 1
set "UPD_SRC="
if exist "%JARS_ARG%\veridger-updater.cmd" set "UPD_SRC=%JARS_ARG%\veridger-updater.cmd"
if defined UPD_SRC if exist "%JARS_ARG%\SHA256SUMS" (
  set "VI_MODE=updater"
  set "VI_FILE=%UPD_SRC%"
  set "VI_DIR=%JARS_ARG%"
  call :run_ps || exit /b 1
)
if defined UPD_SRC (
  copy /y "%UPD_SRC%" "%WHOME%\lib\veridger-updater.cmd" >nul || exit /b 1
  "%VI_SYS32%\schtasks.exe" /create /f /tn "VeridgerUpdater-%NAME%" /ru SYSTEM /sc MINUTE /mo 1 /tr "\"%WHOME%\lib\veridger-updater.cmd\" %NAME% %MCPPORT% %ADMINPORT% jaeseongs95/veridger" >nul 2>&1 || exit /b 1
  if defined VERIDGER_PG_DUMP type nul > "%WHOME%\lib\.schema-updates" || (echo install.cmd: failed to write the marker of automatic schema updates ^(.schema-updates^)& exit /b 1)
) else if defined VERIDGER_PG_DUMP (
  echo install.cmd: host updater script is required for automatic schema updates
  exit /b 1
)
exit /b 0

:fail
for %%S in (%SVC% %ADMIN%) do if defined UP_%%S ("%WHOME%\lib\%%S.exe" install >nul 2>&1 & "%VI_SYS32%\sc.exe" config %%S obj= "%ACCOUNT%" >nul 2>&1 & "%WHOME%\lib\%%S.exe" start)
exit /b 1

:ask
set "%2="
if not defined VI_STAGE (echo install.cmd: staging folder is not set& exit /b 1)
if not exist "%VI_STAGE%\." (echo install.cmd: staging folder does not exist& exit /b 1)
rem the answer goes to a file, not into a for /f command: a parenthesis in the path of java ("Program Files (x86)") would end that command early;
rem the file is in the folder of the copies of the release files, which only administrators can change
set "VI_ASK=%VI_STAGE%\veridger-ask-%RANDOM%.txt"
"%JAVA%" %JVMOPTS% -jar "%CLIJAR%" --ledger.secrets.home=C:/nonexistent install-default %1 > "%VI_ASK%"
if errorlevel 1 (del "%VI_ASK%" >nul 2>&1 & echo install.cmd: install-default %1 failed& exit /b 1)
set /p "%2=" < "%VI_ASK%"
del "%VI_ASK%" >nul 2>&1
if not defined %2 (
  echo install.cmd: install-default %1 gave no value
  exit /b 1
)
call set "VALUE=%%%2%%"
for /f "delims=%~3" %%X in ("%VALUE%") do echo install.cmd: install-default %1 is not of the form its value has& exit /b 1
exit /b 0

:check_java_arg
"%VI_SYS32%\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -Command "$p = $env:VI_JAVA_ARG -replace '\\','/'; if ($p -notmatch '^[A-Za-z]:(/(?!\.{1,2}(/|$))[\p{L}\p{M}\p{N}._+ ()-]+)+/java\.exe$') { exit 2 }; if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { exit 3 }"
set "VI_RC=%ERRORLEVEL%"
if "%VI_RC%"=="0" exit /b 0
if "%VI_RC%"=="3" (echo install.cmd: --java is not an existing file. Put a path with spaces in quotes& exit /b 1)
if "%VI_RC%"=="2" (echo install.cmd: --java must be the path of java.exe below a drive, with letters, digits, parentheses and . _ + - and spaces in its names and no other character& exit /b 1)
echo install.cmd: --java could not be checked& exit /b 1

:verify_local
set "VI_SIGNED_LOCAL="
set "VI_MODE=local"
set "VI_DIR=%JARS_ARG%"
call :run_ps
if "%ERRORLEVEL%"=="10" (set "VI_SIGNED_LOCAL=1" & exit /b 0)
if not "%ERRORLEVEL%"=="0" exit /b 1
exit /b 0

:check_trusted_file
"%VI_SYS32%\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -Command "$t = $env:VI_TRUSTED -split ' '; $file = [System.IO.Path]::GetFullPath($env:VI_TRUST_FILE); $strict = 0x2 -bor 0x4 -bor 0x10 -bor 0x40 -bor 0x100 -bor 0x10000 -bor 0x40000 -bor 0x80000 -bor 0x10000000 -bor 0x40000000; $above = 0x40 -bor 0x10000 -bor 0x40000 -bor 0x80000 -bor 0x10000000 -bor 0x40000000; $item = $file; $n = 0; while ($item) { $i = Get-Item -LiteralPath $item -Force -ErrorAction Stop; if ($i.Attributes -band [System.IO.FileAttributes]::ReparsePoint) { exit 5 }; $acl = Get-Acl -LiteralPath $item; if ($t -notcontains $acl.GetOwner([System.Security.Principal.SecurityIdentifier]).Value) { exit 4 }; $mask = if ($n -le 2) { $strict } else { $above }; foreach ($r in $acl.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier])) { if ($r.AccessControlType -eq 'Allow' -and -not ($r.PropagationFlags -band [System.Security.AccessControl.PropagationFlags]::InheritOnly) -and $t -notcontains $r.IdentityReference.Value -and (([long]$r.FileSystemRights) -band $mask)) { exit 4 } }; $item = [System.IO.Path]::GetDirectoryName($item); $n++ }"
set "VI_RC=%ERRORLEVEL%"
if "%VI_RC%"=="0" exit /b 0
if "%VI_RC%"=="5" (echo install.cmd: --java is in a link or junction, or is one; give the path of the java.exe itself& exit /b 1)
if "%VI_RC%"=="4" (echo install.cmd: --java can be changed by an account other than SYSTEM, Administrators and TrustedInstaller ^(the file, its folder, the folder of the JDK or a folder above it^); install the JDK in a folder only administrators can change, such as Program Files& exit /b 1)
echo install.cmd: --java could not be checked& exit /b 1

:stage
set "VI_STAGE="
for /f "usebackq delims=" %%G in (`call "%VI_SYS32%\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -Command "Join-Path ([Environment]::GetFolderPath('CommonApplicationData')) ('veridger-install-' + [guid]::NewGuid().ToString('N'))"`) do set "VI_STAGE=%%G"
if not defined VI_STAGE (echo install.cmd: the folder for the release files could not be named& exit /b 1)
set "VI_MODE=stage"
set "VI_DIR=%JARS_ARG%"
set "VI_UPDATER=%SCRIPT_DIR%veridger-updater.cmd"
set "VI_WINSW=%WINSW_ARG%"
set "VI_DRIVER=%DRV_JAR_ARG%"
call :run_ps || exit /b 1
set "JARS_ARG=%VI_STAGE%"
set "WINSW_ARG=%VI_STAGE%\winsw.exe"
for %%D in ("%DRV_JAR_ARG%") do set "DRV_JAR_ARG=%VI_STAGE%\driver\%%~nxD"
exit /b 0

:unstage
if defined VI_STAGE if exist "%VI_STAGE%" rmdir /s /q "%VI_STAGE%"
if defined DL_DIR if exist "%DL_DIR%" rmdir /s /q "%DL_DIR%"
exit /b 0

:run_ps
rem The PowerShell part runs from a new folder that gets an access list of its own when it is made (no inherited entry; full
rem control for SYSTEM and Administrators when elevated, else SYSTEM and the user), checked before the part is written into it:
rem below ProgramData every user could otherwise write into the folder of a script that runs with administrator rights.
"%VI_SYS32%\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -ExecutionPolicy Bypass -Command "$s=[System.IO.File]::ReadAllText($env:VI_SELF,[System.Text.Encoding]::UTF8); $m='#'+'__VERIDGER_INSTALL_PS__'; $i=$s.IndexOf($m); $b=[Environment]::GetFolderPath('LocalApplicationData'); if(-not $b -or -not (Test-Path -LiteralPath $b)){$b=[Environment]::GetFolderPath('CommonApplicationData')}; $d=[System.IO.Path]::Combine($b,'veridger-ps-'+[guid]::NewGuid().ToString('N')); $u=[System.Security.Principal.WindowsIdentity]::GetCurrent(); $o=if((New-Object System.Security.Principal.WindowsPrincipal($u)).IsInRole([System.Security.Principal.WindowsBuiltInRole]::Administrator)){New-Object System.Security.Principal.SecurityIdentifier('S-1-5-32-544')}else{$u.User}; $y=New-Object System.Security.Principal.SecurityIdentifier('S-1-5-18'); $a=New-Object System.Security.AccessControl.DirectorySecurity; $a.SetAccessRuleProtection($true,$false); $a.SetOwner($o); foreach($p in @($y,$o)){$a.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule($p,'FullControl','ContainerInherit,ObjectInherit','None','Allow')))}; if(Test-Path -LiteralPath $d){[Console]::Error.WriteLine('install.cmd: the folder for the PowerShell part exists already'); exit 1}; [System.IO.Directory]::CreateDirectory($d,$a)|Out-Null; $f=[System.IO.Path]::Combine($d,'run.ps1'); try{$c=Get-Acl -LiteralPath $d; if(((Get-Item -LiteralPath $d -Force).Attributes -band [System.IO.FileAttributes]::ReparsePoint) -or -not $c.AreAccessRulesProtected -or $c.GetOwner([System.Security.Principal.SecurityIdentifier]).Value -ne $o.Value -or @($c.GetAccessRules($true,$true,[System.Security.Principal.SecurityIdentifier])|Where-Object{$_.IsInherited -or @($y.Value,$o.Value) -notcontains $_.IdentityReference.Value}).Count -gt 0){[Console]::Error.WriteLine('install.cmd: the folder for the PowerShell part did not get an access list of its own'); exit 1}; [System.IO.File]::WriteAllText($f,$s.Substring($i+$m.Length),[System.Text.Encoding]::UTF8); $global:LASTEXITCODE=0; & $f; exit $LASTEXITCODE} finally{Remove-Item -LiteralPath $d -Recurse -Force -ErrorAction SilentlyContinue}"
exit /b %ERRORLEVEL%
#__VERIDGER_INSTALL_PS__
$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$mode = $env:VI_MODE
$dir = $env:VI_DIR

# The public key that signs the releases of Veridger (fingerprint SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk). The
# private key is a secret of the release workflow and is in no repository. Every installer and updater pins this one key
# and nothing can replace it: no option, no environment variable.
$releaseSigningKey = 'ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing'

# --- begin child process ---
# Invoke-ChildProcess <program> <arguments> <stdin file or $null> <stdout file> <stderr file> <seconds>: runs the program without a
# shell and returns its exit code once it has exited; its output goes to the two files. The wait is the exit of the process itself
# (WaitForExit), never a poll: Start-Process -Wait checks the process tree once a second. A program that outlives <seconds> is
# ended and the call throws. The same block is in install.cmd, install-hook.cmd and veridger-updater.cmd.
function Invoke-ChildProcess($program, $arguments, $stdinFile, $stdoutFile, $stderrFile, $seconds) {
  $utf8 = New-Object System.Text.UTF8Encoding($false)
  $info = New-Object System.Diagnostics.ProcessStartInfo
  $info.FileName = $program
  $info.Arguments = $arguments
  $info.UseShellExecute = $false
  $info.CreateNoWindow = $true
  $info.RedirectStandardInput = $true
  $info.RedirectStandardOutput = $true
  $info.RedirectStandardError = $true
  $info.StandardOutputEncoding = $utf8
  $info.StandardErrorEncoding = $utf8
  # Windows PowerShell writes the standard input through a writer of the console input encoding, which puts its preamble (the
  # UTF-8 byte order mark under code page 65001) into the pipe as it starts the process: the child is started under the same code
  # page without a preamble, so the bytes of the file reach it unchanged
  $consoleInput = [Console]::InputEncoding
  if ($consoleInput.GetPreamble().Length -gt 0) { [Console]::InputEncoding = $utf8 }
  try {
    $process = [System.Diagnostics.Process]::Start($info)
  } finally {
    if ($consoleInput.GetPreamble().Length -gt 0) { [Console]::InputEncoding = $consoleInput }
  }
  try {
    $out = $process.StandardOutput.ReadToEndAsync()
    $err = $process.StandardError.ReadToEndAsync()
    try {
      if ($stdinFile) {
        $bytes = [System.IO.File]::ReadAllBytes($stdinFile)
        $process.StandardInput.BaseStream.Write($bytes, 0, $bytes.Length)
      }
      $process.StandardInput.Close()
    } catch [System.IO.IOException] {
      # the program closed its input before reading all of it; its exit code says what it made of that
      $null = $_
    }
    if (-not $process.WaitForExit([int]$seconds * 1000)) {
      # the whole tree: Kill($true) where the runtime has it (PowerShell 7), else taskkill /T (Windows PowerShell 5.1)
      try {
        $process.Kill($true)
      } catch [System.Management.Automation.MethodException] {
        $null = & (Join-Path ([Environment]::SystemDirectory) 'taskkill.exe') /PID $process.Id /T /F 2>&1
      } catch [System.InvalidOperationException] {
        # it exited in the meantime
        $null = $_
      }
      $null = $process.WaitForExit(10000)
      throw ((Split-Path -Leaf $program) + ' did not finish within ' + $seconds + ' seconds and was ended')
    }
    $process.WaitForExit()
    [System.IO.File]::WriteAllText($stdoutFile, $out.Result, $utf8)
    [System.IO.File]::WriteAllText($stderrFile, $err.Result, $utf8)
    return $process.ExitCode
  } finally {
    $process.Dispose()
  }
}
# --- end child process ---

# Test-ReleaseSignature <SHA256SUMS> <SHA256SUMS.sig>: returns only when the file is signed by the release key in the namespace
# veridger-release; otherwise it throws the reason. No signature, a damaged or forged one, the signature of another key or
# namespace, a changed SHA256SUMS, or no ssh-keygen.exe all fail, and nothing is installed after a failure. ssh-keygen.exe is
# taken from the System32\OpenSSH folder of Windows only (the system folder that Windows names, not a variable of the
# environment), never from the PATH, because these scripts run with administrator rights. The bytes of SHA256SUMS go to
# ssh-keygen unchanged (a redirected file, not a PowerShell pipeline). The files ssh-keygen needs and writes live in $work,
# an ACL-protected folder (never the shared %TEMP% folder).
function Test-ReleaseSignature($sumsFile, $sigFile) {
  $sshKeygen = Join-Path ([Environment]::SystemDirectory) 'OpenSSH\ssh-keygen.exe'
  if (-not (Test-Path -LiteralPath $sshKeygen -PathType Leaf)) {
    throw 'ssh-keygen.exe was not found in the System32\OpenSSH folder of Windows. It is part of the OpenSSH Client, an optional feature of Windows (Settings, Apps, Optional features). Add it and run this again. The PATH is not searched.'
  }
  if (-not (Test-Path -LiteralPath $sigFile -PathType Leaf) -or (Get-Item -LiteralPath $sigFile).Length -eq 0) {
    throw 'The release is not signed: SHA256SUMS.sig is missing or empty, and an unsigned release is not installed.'
  }
  if (-not $work) { throw 'Verification work folder is missing' }
  $allowed = Join-Path $work 'allowed-signers'
  $stdout = Join-Path $work 'ssh-keygen.out'
  $stderr = Join-Path $work 'ssh-keygen.err'
  try {
    [System.IO.File]::WriteAllText($allowed, ('veridger-release namespaces="veridger-release" ' + $releaseSigningKey + [char]10), [System.Text.UTF8Encoding]::new($false))
    $arguments = '-Y verify -f "' + $allowed + '" -I veridger-release -n veridger-release -s "' + $sigFile + '"'
    $exitCode = Invoke-ChildProcess $sshKeygen $arguments $sumsFile $stdout $stderr 120
    if ($exitCode -ne 0) {
      $detail = ''
      foreach ($file in @($stderr, $stdout)) {
        if (-not $detail) { $first = Get-Content -LiteralPath $file -TotalCount 1 -ErrorAction SilentlyContinue; if ($first) { $detail = [string]$first } }
      }
      throw ('The signature of SHA256SUMS is not valid for the Veridger release key: the release is not installed (ssh-keygen said: ' + $detail + '; OpenSSH 8.0 or newer is required).')
    }
  } finally {
    Remove-Item -LiteralPath $allowed, $stdout, $stderr -Force -ErrorAction SilentlyContinue
  }
}

# Test-ReleaseVersion <SHA256SUMS> <expected tag, or latest>: the first line of a signed SHA256SUMS is "# veridger-release vX.Y.Z".
# It binds the signature to one release, so that the signed files of an older release cannot be put into a newer one. It must
# name the expected tag; with 'latest' it must name a release, whichever. Returns the tag, or throws the reason.
function Test-ReleaseVersion($sumsFile, $expected) {
  $reader = New-Object System.IO.StreamReader($sumsFile)
  try { $first = $reader.ReadLine() } finally { $reader.Dispose() }
  if ($null -eq $first -or -not ($first -match '^# veridger-release (v[0-9]+\.[0-9]+\.[0-9]+)$')) {
    throw 'The signed SHA256SUMS does not name its release (its first line is not ''# veridger-release vX.Y.Z''): the release is not installed.'
  }
  $tag = $Matches[1]
  if ($expected -ne 'latest' -and $tag -ne $expected) {
    throw ('The signed SHA256SUMS belongs to release ' + $tag + ', not to ' + $expected + ': the release is not installed.')
  }
  return $tag
}

function Invoke-HttpsDownload($url, $dest) {
  $allowed = @('github.com', 'objects.githubusercontent.com', 'release-assets.githubusercontent.com')
  $cur = [Uri]$url
  for ($hop = 0; $hop -le 3; $hop++) {
    if ($cur.Scheme -ne 'https' -or $cur.UserInfo -or ($cur.Port -ne 443 -and -not $cur.IsDefaultPort) -or ($allowed -notcontains $cur.Host.ToLowerInvariant())) { throw ('Disallowed download URI: ' + $cur.Host) }
    $req = [System.Net.HttpWebRequest]::Create($cur)
    $req.AllowAutoRedirect = $false
    $req.Timeout = 30000
    $req.ReadWriteTimeout = 60000
    $req.UserAgent = 'Veridger-Installer'
    $resp = $null
    try {
      $resp = [System.Net.HttpWebResponse]$req.GetResponse()
    } catch [System.Net.WebException] {
      if ($_.Exception.Response) { $resp = [System.Net.HttpWebResponse]$_.Exception.Response } else { throw }
    }
    try {
      $code = [int]$resp.StatusCode
      if ($code -ge 300 -and $code -lt 400) {
        $loc = $resp.Headers['Location']
        if (-not $loc) { throw 'Redirect missing Location' }
        $cur = [Uri]::new($cur, $loc)
        continue
      }
      if ($code -lt 200 -or $code -ge 300) { throw ('HTTP ' + $code + ' downloading ' + $cur.Host) }
      $inStream = $resp.GetResponseStream()
      $outStream = [System.IO.File]::Create($dest)
      try { $inStream.CopyTo($outStream) } finally { $outStream.Dispose(); $inStream.Dispose() }
      return
    } finally {
      if ($resp) { $resp.Dispose() }
    }
  }
  throw 'Too many redirects'
}

# Get-Sha256Entries <SHA256SUMS>: the digests of the manifest by file name (a name twice is an error; other lines are no entries).
function Get-Sha256Entries($sumsFile) {
  $sums = @{}
  foreach ($l in Get-Content -LiteralPath $sumsFile) {
    if ($l -match '^([0-9a-fA-F]{64})\s+\*?([A-Za-z0-9._-]+)$') {
      $k = $Matches[2]
      if ($sums.ContainsKey($k)) { throw ('Duplicate SHA256SUMS entry: ' + $k) }
      $sums[$k] = $Matches[1].ToLowerInvariant()
    }
  }
  return $sums
}

# Test-Sha256Entries <SHA256SUMS> <directory> <names>: every name has exactly one entry in the manifest and the file matches it.
function Test-Sha256Entries($sumsFile, $where, $names) {
  $sums = Get-Sha256Entries $sumsFile
  foreach ($f in $names) {
    if (-not $sums.ContainsKey($f)) { throw ('SHA256SUMS missing entry for ' + $f) }
    $actual = (Get-FileHash -LiteralPath (Join-Path $where $f) -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actual -ne $sums[$f]) { throw ('SHA-256 mismatch for ' + $f) }
  }
}

$serverJars = @('ledger-cli.jar', 'ledger-mcp-server.jar', 'ledger-admin-web.jar')

# The executables of WinSW 2.12.0 (https://github.com/winsw/winsw/releases/tag/v2.12.0), the version whose configuration the
# services are rendered for, by their SHA-256. WinSW is not signed, so its file is taken only when it is one of these.
$winswVersion = '2.12.0'
$winswSha256 = @{
  '05b82d46ad331cc16bdc00de5c6332c1ef818df8ceefcd49c726553209b3a0da' = 'WinSW-x64.exe'
  '0c21327463a43a61f2efb227ec4afd2467fde91618cc725148c1099001ca91ae' = 'WinSW-x86.exe'
  'b5066b7bbdfba1293e5d15cda3caaea88fbeab35bd5b38c41c913d492aadfc4f' = 'WinSW.NET461.exe'
  '923111c7142b3dc783a3c722b19b8a21bcb78222d7a136ac33f0ca8a29f4cb66' = 'WinSW.NET4.exe'
  '136ee80eb6493f45310716ab764bf958716f2f1ace00d920d45f60e792a24812' = 'WinSW.NET2.exe'
}

# Test-PlainItem <path>: the item and every folder above it up to the drive root are there and are no symbolic link or junction
# (a reparse point), or the reason is thrown.
function Test-PlainItem($path) {
  $cur = [System.IO.Path]::GetFullPath($path)
  while ($cur) {
    $item = Get-Item -LiteralPath $cur -Force
    if ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) { throw ($cur + ' is a link or junction: the release files are not taken from it') }
    $cur = [System.IO.Path]::GetDirectoryName($cur)
  }
}

# New-WorkFolderSecurity <isAdmin> <userSid>: builds a protected DirectorySecurity granting FullControl to SYSTEM and
# BUILTIN\Administrators (S-1-5-32-544) only when elevated (excluding the personal user SID so standard-privilege processes
# under a split token cannot tamper with it), or SYSTEM and the invoking user SID when standard-user.
function New-WorkFolderSecurity([bool]$isAdmin, [System.Security.Principal.SecurityIdentifier]$userSid) {
  $owner = if ($isAdmin) { New-Object System.Security.Principal.SecurityIdentifier('S-1-5-32-544') } else { $userSid }
  $system = New-Object System.Security.Principal.SecurityIdentifier('S-1-5-18')
  $security = New-Object System.Security.AccessControl.DirectorySecurity
  $security.SetAccessRuleProtection($true, $false)
  $security.SetOwner($owner)
  foreach ($sid in @($system, $owner)) {
    $security.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule($sid, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow')))
  }
  return [pscustomobject]@{ Owner = $owner; Security = $security }
}

# Test-IsolatedFolder <path> <expectedOwnerSid>: the folder is no reparse point, its access list is protected (no inherited
# entry), its owner is the expected one and its entries match exactly SYSTEM and that owner; otherwise the reason is thrown.
function Test-IsolatedFolder($path, $expectedOwnerSid) {
  Test-PlainItem $path
  $acl = Get-Acl -LiteralPath $path
  $expected = @('S-1-5-18', $expectedOwnerSid)
  if (-not $acl.AreAccessRulesProtected) { throw ($path + ' inherits access entries: the release files are not copied into it') }
  if ($acl.GetOwner([System.Security.Principal.SecurityIdentifier]).Value -ne $expectedOwnerSid) { throw ($path + ' has another owner: the release files are not copied into it') }
  $seen = @()
  foreach ($rule in $acl.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier])) {
    if ($rule.IsInherited -or $rule.AccessControlType -ne 'Allow' -or $expected -notcontains $rule.IdentityReference.Value) {
      throw ($path + ' gives access to ' + $rule.IdentityReference.Value + ': the release files are not copied into it')
    }
    $seen += $rule.IdentityReference.Value
  }
  foreach ($sidVal in $expected) {
    if ($seen -notcontains $sidVal) { throw ($path + ' is missing access entry ' + $sidVal + ': the release files are not copied into it') }
  }
}

# New-IsolatedFolder <path>: creates a fresh folder at <path> with an explicit, non-inherited ACL (SYSTEM and Administrators
# when elevated, SYSTEM and current user when standard-user), refusing any pre-existing entry including broken links and
# verifying the resulting ACL.
function New-IsolatedFolder($path) {
  if (Get-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue) { throw ($path + ' exists already: the isolated folder could not be made') }
  $parent = Split-Path -Parent $path
  Test-PlainItem $parent
  $identity = [System.Security.Principal.WindowsIdentity]::GetCurrent()
  $principal = New-Object System.Security.Principal.WindowsPrincipal($identity)
  $isAdmin = $principal.IsInRole([System.Security.Principal.WindowsBuiltInRole]::Administrator)
  $spec = New-WorkFolderSecurity $isAdmin $identity.User
  $null = [System.IO.Directory]::CreateDirectory($path, $spec.Security)
  try {
    Test-IsolatedFolder $path $spec.Owner.Value
  } catch {
    $created = Get-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue
    if ($created -and -not ($created.Attributes -band [System.IO.FileAttributes]::ReparsePoint)) {
      Remove-Item -LiteralPath $path -Recurse -Force -ErrorAction SilentlyContinue
    }
    throw
  }
  return $path
}

# New-VerifyWorkFolder: creates a fresh folder below ProgramData with an access list of its own (SYSTEM and Administrators
# when elevated, SYSTEM and the current account when standard-user), so verification never writes into a shared temp folder.
function New-VerifyWorkFolder {
  $parent = [Environment]::GetFolderPath('CommonApplicationData')
  $path = Join-Path $parent ('veridger-verify-' + [guid]::NewGuid().ToString('N'))
  return (New-IsolatedFolder $path)
}

# New-StagingFolder <path>: creates the folder with an access list of its own (no inherited entry) that gives full control to SYSTEM
# and to the owner (Administrators) only, and checks the result: a folder that was there already, a link or junction, another owner
# or any other entry is refused. A process of the user without administrator rights can then neither write to it nor change it.
function New-StagingFolder($path) {
  if (Get-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue) { throw ($path + ' exists already: the release files are not copied into a folder that was there before') }
  $parent = Split-Path -Parent $path
  Test-PlainItem $parent
  $owner = New-Object System.Security.Principal.SecurityIdentifier($env:VI_STAGE_OWNER)
  $system = New-Object System.Security.Principal.SecurityIdentifier('S-1-5-18')
  $security = New-Object System.Security.AccessControl.DirectorySecurity
  $security.SetAccessRuleProtection($true, $false)
  $security.SetOwner($owner)
  foreach ($sid in @($system, $owner)) {
    $security.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule($sid, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow')))
  }
  $null = [System.IO.Directory]::CreateDirectory($path, $security)
  try {
    Test-StagingFolder $path
  } catch {
    $created = Get-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue
    if ($created -and -not ($created.Attributes -band [System.IO.FileAttributes]::ReparsePoint)) {
      Remove-Item -LiteralPath $path -Recurse -Force -ErrorAction SilentlyContinue
    }
    throw
  }
}

# Copy-PlainFile <source> <destination>: copies a file that is there, is a file and is no link or junction, or throws the reason.
function Copy-PlainFile($source, $destination) {
  if (-not $source -or -not (Get-Item -LiteralPath $source -Force -ErrorAction SilentlyContinue)) { throw ('The file ' + $source + ' is missing') }
  Test-PlainItem $source
  if (-not (Test-Path -LiteralPath $source -PathType Leaf)) { throw ($source + ' is not a file') }
  Copy-Item -LiteralPath $source -Destination $destination
}

# Test-StagingFolder <path>: the folder is no reparse point, its access list is its own, its owner is the expected one and every
# entry is one of SYSTEM or that owner; otherwise the reason is thrown.
function Test-StagingFolder($path) {
  Test-IsolatedFolder $path $env:VI_STAGE_OWNER
}

try {
if ($mode -eq 'stage') {
  # The release files (the jars, the host updater, SHA256SUMS and its signature) are copied to the folder of $env:VI_STAGE, which
  # only administrators can change, and checked there again: the installer runs and installs only these copies.
  $stage = $env:VI_STAGE
  New-StagingFolder $stage
  try {
    Test-PlainItem $dir
    $names = @($serverJars) + @('SHA256SUMS', 'SHA256SUMS.sig', 'veridger-updater.cmd')
    foreach ($f in $names) {
      $source = Join-Path $dir $f
      if ($f -eq 'veridger-updater.cmd' -and -not (Get-Item -LiteralPath $source -Force -ErrorAction SilentlyContinue) -and $env:VI_UPDATER) { $source = $env:VI_UPDATER }
      if (-not (Get-Item -LiteralPath $source -Force -ErrorAction SilentlyContinue)) {
        if ($serverJars -contains $f) { throw ($f + ' is missing in ' + $dir) }
        continue
      }
      Test-PlainItem $source
      if (-not (Test-Path -LiteralPath $source -PathType Leaf)) { throw ($source + ' is not a file') }
      Copy-Item -LiteralPath $source -Destination (Join-Path $stage $f)
    }
    $sumsPath = Join-Path $stage 'SHA256SUMS'
    $sigPath = Join-Path $stage 'SHA256SUMS.sig'
    # a downloaded release or a local directory that carried a manifest/signature at :verify_local cannot downgrade to unsigned
    if ($env:DL_DIR -or $env:VI_SIGNED_LOCAL -eq '1' -or (Test-Path -LiteralPath $sumsPath) -or (Test-Path -LiteralPath $sigPath)) {
      if (-not (Test-Path -LiteralPath $sumsPath -PathType Leaf)) { throw ($dir + ' has no SHA256SUMS: the release is not installed') }
      $work = $stage
      Test-ReleaseSignature $sumsPath $sigPath
      $expected = if ($env:VI_VER -and $env:DL_DIR) { $env:VI_VER } else { 'latest' }
      $null = Test-ReleaseVersion $sumsPath $expected
      $stagedNames = $serverJars
      if (Test-Path -LiteralPath (Join-Path $stage 'veridger-updater.cmd') -PathType Leaf) { $stagedNames += 'veridger-updater.cmd' }
      Test-Sha256Entries $sumsPath $stage $stagedNames
      Write-Host 'The copies of the release files passed the signature and SHA-256 verification again.'
    }
    # WinSW runs the services: its copy has to be one of the executables of the version the services are rendered for
    if (-not $env:VI_WINSW) { throw 'The path of winsw.exe is missing' }
    $winsw = Join-Path $stage 'winsw.exe'
    Copy-PlainFile $env:VI_WINSW $winsw
    $winswHash = (Get-FileHash -LiteralPath $winsw -Algorithm SHA256).Hash.ToLowerInvariant()
    if (-not $winswSha256.ContainsKey($winswHash)) {
      throw ('winsw.exe is not one of the executables of WinSW ' + $winswVersion + ' (its SHA-256 is ' + $winswHash + '): download WinSW-x64.exe of release v' + $winswVersion + ' from https://github.com/winsw/winsw/releases')
    }
    Write-Host ('winsw.exe is ' + $winswSha256[$winswHash] + ' of WinSW ' + $winswVersion + '.')
    # The JDBC driver is yours and no signature of Veridger covers it: its copy is installed, and its SHA-256 is shown so that
    # you can compare it with the one its publisher gives.
    if (-not $env:VI_DRIVER) { throw 'The path of the JDBC driver jar is missing' }
    $driverName = Split-Path -Leaf $env:VI_DRIVER
    if ($driverName -notmatch '^[\p{L}\p{M}\p{N}._+-]+\.jar$') { throw ('The name of the JDBC driver jar has a character that is refused, or does not end in .jar: ' + $driverName) }
    $driverFolder = Join-Path $stage 'driver'
    $null = New-Item -ItemType Directory -Path $driverFolder
    $driver = Join-Path $driverFolder $driverName
    Copy-PlainFile $env:VI_DRIVER $driver
    $driverHash = (Get-FileHash -LiteralPath $driver -Algorithm SHA256).Hash.ToLowerInvariant()
    Write-Host ('The JDBC driver ' + $driverName + ' that is installed has SHA-256 ' + $driverHash + '. Check that it is the one its publisher gives.')
  } catch {
    Remove-Item -LiteralPath $stage -Recurse -Force -ErrorAction SilentlyContinue
    throw
  }
  exit 0
}

if ($mode -eq 'local') {
  # A directory of release files that was given as the jars directory is verified when it carries SHA256SUMS or its signature:
  # both must be there, the signature must be valid, and the files must match. Exit 10 signals to :stage that this directory
  # was identified as a signed release so removal of SHA256SUMS/SHA256SUMS.sig before :stage cannot downgrade it to unsigned.
  # A directory of jars that you built yourself has neither and is used from its staged copy (exit 0).
  Test-PlainItem $dir
  $sumsPath = Join-Path $dir 'SHA256SUMS'
  $sigPath = Join-Path $dir 'SHA256SUMS.sig'
  $sumsEntry = Get-Item -LiteralPath $sumsPath -Force -ErrorAction SilentlyContinue
  $sigEntry = Get-Item -LiteralPath $sigPath -Force -ErrorAction SilentlyContinue
  if (-not $sumsEntry -and -not $sigEntry) { exit 0 }
  if ($sumsEntry) { Test-PlainItem $sumsPath }
  if ($sigEntry) { Test-PlainItem $sigPath }
  if (-not (Test-Path -LiteralPath $sumsPath -PathType Leaf)) { throw ($dir + ' holds SHA256SUMS.sig but no SHA256SUMS') }
  $work = New-VerifyWorkFolder
  try {
    Test-ReleaseSignature $sumsPath $sigPath
  } finally {
    Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
  }
  $null = Test-ReleaseVersion $sumsPath 'latest'
  $localNames = $serverJars
  if (Test-Path -LiteralPath (Join-Path $dir 'veridger-updater.cmd') -PathType Leaf) { $localNames += 'veridger-updater.cmd' }
  Test-Sha256Entries $sumsPath $dir $localNames
  Write-Host 'Signature and SHA-256 verification passed.'
  exit 10
}

if ($mode -eq 'updater') {
  # The host updater that is to be installed beside a verified release has to be the one of that release (a directory of jars
  # of your own has no SHA256SUMS and is not asked).
  $updaterFile = $env:VI_FILE
  Test-Sha256Entries (Join-Path $dir 'SHA256SUMS') (Split-Path -Parent $updaterFile) @((Split-Path -Leaf $updaterFile))
  exit 0
}

$ver = $env:VI_VER
$base = if ($ver -eq 'latest') { 'https://github.com/jaeseongs95/veridger/releases/latest/download' } elseif ($ver -match '^v[0-9]+\.[0-9]+\.[0-9]+$') { 'https://github.com/jaeseongs95/veridger/releases/download/' + $ver } else { throw 'Invalid version tag' }
$null = New-IsolatedFolder $dir
try {
  foreach ($f in @('SHA256SUMS', 'SHA256SUMS.sig')) { Invoke-HttpsDownload ($base + '/' + $f) (Join-Path $dir $f) }
  $work = $dir
  Test-ReleaseSignature (Join-Path $dir 'SHA256SUMS') (Join-Path $dir 'SHA256SUMS.sig')
  $releaseTag = Test-ReleaseVersion (Join-Path $dir 'SHA256SUMS') $ver
  Write-Host ('The signature is valid for release ' + $releaseTag + '.')
  foreach ($f in $serverJars) { Invoke-HttpsDownload ($base + '/' + $f) (Join-Path $dir $f) }
  # the signed SHA256SUMS says whether the release has the host updater: if it lists it, it has to be downloaded and to match
  $toCheck = $serverJars
  if ((Get-Sha256Entries (Join-Path $dir 'SHA256SUMS')).ContainsKey('veridger-updater.cmd')) {
    Invoke-HttpsDownload ($base + '/veridger-updater.cmd') (Join-Path $dir 'veridger-updater.cmd')
    $toCheck += 'veridger-updater.cmd'
  }
  Test-Sha256Entries (Join-Path $dir 'SHA256SUMS') $dir $toCheck
  Write-Host 'Signature and SHA-256 verification passed.'
} catch {
  Remove-Item -LiteralPath $dir -Recurse -Force -ErrorAction SilentlyContinue
  throw
}
} catch {
  [Console]::Error.WriteLine($_.Exception.Message)
  exit 1
}
