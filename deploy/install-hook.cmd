@echo off
rem deploy\install-hook.cmd: one-stop Veridger client hook installer for Codex, Claude Code, and Gemini/Antigravity on
rem Windows. Downloads ledger-client-hook.jar, ledger-hook-resident.jar and ledger-cli.jar from GitHub Releases (or uses --jars=<dir>),
rem verifies the SSH signature of SHA256SUMS with the pinned release key and then every artifact against it (nothing is
rem installed when either fails), stops any running resident hook before copying into a
rem versioned directory under %LOCALAPPDATA%\Programs\veridger-hook (preserving prior versions as rollback backup),
rem safely merges PreToolUse entries using PowerShell 5.1-compatible JSON (UTF-8 without BOM), starts the resident hook
rem program (a server: it runs until it is stopped, so an installation or an update leaves it running), registers a Scheduled Task
rem of the current user that starts it at every logon (the resident program is gone after a restart of the PC; --no-autostart does
rem not register the task and removes the one of an earlier installation), puts the ledger-cli command on this PC (ledger-cli.jar in
rem %LOCALAPPDATA%\Programs\veridger-cli\<version>, and the command ledger-cli.cmd in %LOCALAPPDATA%\Microsoft\WindowsApps, a folder that
rem the PATH of every user has, or in the folder of --cli-bin: it runs that jar with the Java of this installation, which the files of an
rem attachment need: ledger-cli attachments-upload and attachments-download), and runs a live smoke test on
rem mcp__veridger__ledger_ledger_whoami. The smoke test runs the command that is stored in the configuration of each host, in the
rem shell in which that host runs it (Codex: PowerShell, and cmd.exe, which it uses when it finds no PowerShell; Claude Code: Git Bash,
rem or PowerShell when Git Bash is not installed; Antigravity: cmd.exe), so a stored command that its host cannot run fails the
rem installation here.
rem
rem Usage:
rem   deploy\install-hook.cmd [--version=latest|v17.0.2] [--jars=<local-dir>] [--hosts=codex,claude,antigravity] [--java=<path>] [--no-autostart] [--cli-bin=<dir>]
rem The default version is the release this script belongs to; --version=latest takes the newest release and verifies it the same way.
setlocal EnableExtensions DisableDelayedExpansion
rem Windows PowerShell 5.1 below gets no PSModulePath from the caller: PowerShell 7 hands down a module path of its own, in which
rem 5.1 cannot load its built-in modules (Get-FileHash, for one); without the variable 5.1 takes its default module path.
set "PSModulePath="
rem The programs of Windows that this script runs come from the folder of the cmd.exe that runs it (__APPDIR__, which no
rem variable of the caller sets; that is the system folder), never from SystemRoot or the PATH: the script may run with
rem administrator rights, and the environment of its caller chooses no program for it. The programs it starts get the
rem Windows folder above that folder as SystemRoot and windir.
set "__APPDIR__="
set "VH_SYS32=%__APPDIR__:~0,-1%"
if not exist "%VH_SYS32%\WindowsPowerShell\v1.0\powershell.exe" (echo install-hook.cmd: the folder of cmd.exe, %VH_SYS32%, is not the system folder of Windows& exit /b 1)
for %%I in ("%VH_SYS32%\..") do set "SystemRoot=%%~fI"
set "windir=%SystemRoot%"
set "VH_VER=v17.0.2"
set "VH_VER_GIVEN="
set "VH_REPO=jaeseongs95/veridger"
set "VH_JARS="
set "VH_HOSTS=codex,claude,antigravity"
set "VH_JAVA="
set "VH_AUTOSTART=1"
set "VH_CLIBIN="
set "VH_SELF=%~f0"

:parse
if "%~1"=="" goto :parsed
set "A=%~1"
if /i "%A%"=="--version" goto :opt_version
if /i "%A%"=="--repo" goto :opt_repo
if /i "%A%"=="--jars" goto :opt_jars
if /i "%A%"=="--java" goto :opt_java
if /i "%A%"=="--hosts" goto :opt_hosts
if /i "%A%"=="--no-autostart" goto :opt_noautostart
if /i "%A%"=="--cli-bin" goto :opt_clibin
if /i "%A:~0,10%"=="--version=" goto :eq_version
if /i "%A:~0,7%"=="--repo=" goto :eq_repo
if /i "%A:~0,7%"=="--jars=" goto :eq_jars
if /i "%A:~0,8%"=="--hosts=" goto :eq_hosts
if /i "%A:~0,7%"=="--java=" goto :eq_java
if /i "%A:~0,10%"=="--cli-bin=" goto :eq_clibin
echo install-hook.cmd: unknown option
exit /b 1

:opt_version
if "%~2"=="" goto :missing
set "VH_VER=%~2"
set "VH_VER_GIVEN=1"
shift
shift
goto :parse

:opt_repo
if "%~2"=="" goto :missing
set "VH_REPO=%~2"
shift
shift
goto :parse

:opt_jars
if "%~2"=="" goto :missing
set "VH_JARS=%~2"
shift
shift
goto :parse

:opt_java
if "%~2"=="" goto :missing
set "VH_JAVA=%~2"
shift
shift
goto :parse

:opt_noautostart
set "VH_AUTOSTART=0"
shift
goto :parse

:opt_clibin
if "%~2"=="" goto :missing
set "VH_CLIBIN=%~2"
shift
shift
goto :parse

:opt_hosts
shift
set "VH_HOSTS="
:parse_hosts
if "%~1"=="" goto :hosts_done
set "H=%~1"
if "%H:~0,2%"=="--" goto :hosts_done
if defined VH_HOSTS set "VH_HOSTS=%VH_HOSTS%,%H%"
if not defined VH_HOSTS set "VH_HOSTS=%H%"
shift
goto :parse_hosts
:hosts_done
if not defined VH_HOSTS goto :missing
goto :parse

:eq_version
set "VH_VER=%A:~10%"
set "VH_VER_GIVEN=1"
shift
goto :parse

:eq_repo
set "VH_REPO=%A:~7%"
shift
goto :parse

:eq_jars
set "VH_JARS=%A:~7%"
shift
goto :parse

:eq_hosts
set "VH_HOSTS=%A:~8%"
shift
goto :parse

:eq_java
set "VH_JAVA=%A:~7%"
shift
goto :parse

:eq_clibin
set "VH_CLIBIN=%A:~10%"
shift
goto :parse

:missing
echo install-hook.cmd: missing value for option
exit /b 1

:parsed
rem The PowerShell part runs from a new folder that gets an access list of its own when it is made (no inherited entry; full
rem control for SYSTEM and Administrators when elevated, else SYSTEM and the user), checked before the part is written into it:
rem below ProgramData every user could otherwise write into the folder of a script that runs with administrator rights.
"%VH_SYS32%\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -ExecutionPolicy Bypass -Command "$s=[System.IO.File]::ReadAllText($env:VH_SELF,[System.Text.Encoding]::UTF8); $m='#'+'__VERIDGER_HOOK_PS__'; $i=$s.IndexOf($m); $b=[Environment]::GetFolderPath('LocalApplicationData'); if(-not $b -or -not (Test-Path -LiteralPath $b)){$b=[Environment]::GetFolderPath('CommonApplicationData')}; $d=[System.IO.Path]::Combine($b,'veridger-ps-'+[guid]::NewGuid().ToString('N')); $u=[System.Security.Principal.WindowsIdentity]::GetCurrent(); $o=if((New-Object System.Security.Principal.WindowsPrincipal($u)).IsInRole([System.Security.Principal.WindowsBuiltInRole]::Administrator)){New-Object System.Security.Principal.SecurityIdentifier('S-1-5-32-544')}else{$u.User}; $y=New-Object System.Security.Principal.SecurityIdentifier('S-1-5-18'); $a=New-Object System.Security.AccessControl.DirectorySecurity; $a.SetAccessRuleProtection($true,$false); $a.SetOwner($o); foreach($p in @($y,$o)){$a.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule($p,'FullControl','ContainerInherit,ObjectInherit','None','Allow')))}; if(Test-Path -LiteralPath $d){[Console]::Error.WriteLine('install-hook.cmd: the folder for the PowerShell part exists already'); exit 1}; [System.IO.Directory]::CreateDirectory($d,$a)|Out-Null; $f=[System.IO.Path]::Combine($d,'run.ps1'); try{$c=Get-Acl -LiteralPath $d; if(((Get-Item -LiteralPath $d -Force).Attributes -band [System.IO.FileAttributes]::ReparsePoint) -or -not $c.AreAccessRulesProtected -or $c.GetOwner([System.Security.Principal.SecurityIdentifier]).Value -ne $o.Value -or @($c.GetAccessRules($true,$true,[System.Security.Principal.SecurityIdentifier])|Where-Object{$_.IsInherited -or @($y.Value,$o.Value) -notcontains $_.IdentityReference.Value}).Count -gt 0){[Console]::Error.WriteLine('install-hook.cmd: the folder for the PowerShell part did not get an access list of its own'); exit 1}; [System.IO.File]::WriteAllText($f,$s.Substring($i+$m.Length),[System.Text.Encoding]::UTF8); $global:LASTEXITCODE=0; & $f; exit $LASTEXITCODE} finally{Remove-Item -LiteralPath $d -Recurse -Force -ErrorAction SilentlyContinue}"
exit /b %ERRORLEVEL%
#__VERIDGER_HOOK_PS__
$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$ver = $env:VH_VER
$repo = $env:VH_REPO
$jars = $env:VH_JARS
$hostsCsv = $env:VH_HOSTS
$java = $env:VH_JAVA
$autostart = ($env:VH_AUTOSTART -ne '0')
# the folder of the command ledger-cli.cmd: Microsoft\WindowsApps of the user is on the PATH of every user, so nothing of the PATH is changed
$cliBin = if ($env:VH_CLIBIN) { $env:VH_CLIBIN } else { Join-Path $env:LOCALAPPDATA 'Microsoft\WindowsApps' }

if ($ver -ne 'latest' -and $ver -notmatch '^v[0-9]+\.[0-9]+\.[0-9]+$') { throw 'Invalid --version tag (expected latest or vX.Y.Z)' }
if (-not $java) {
  $cmd = Get-Command java.exe -ErrorAction SilentlyContinue
  if (-not $cmd) { throw 'Java 25 is required (pass --java=<path>)' }
  $java = $cmd.Source
}
foreach ($requested in ($hostsCsv.Split(',') | ForEach-Object { $_.Trim().ToLowerInvariant() } | Where-Object { $_ })) {
  if (@('codex', 'claude', 'antigravity', 'gemini') -notcontains $requested) { throw ('Unknown host: ' + $requested + ' (expected codex, claude, antigravity or gemini)') }
}
$utf8NoBom = [System.Text.UTF8Encoding]::new($false)
$tmp = $null
$work = $null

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

# New-HookWorkFolder: creates an isolated work folder with an explicit, non-inherited ACL (SYSTEM and Administrators when
# elevated, SYSTEM and current user when standard-user), never in shared %TEMP%. Elevated runs use %ProgramData%;
# standard-user runs use %LOCALAPPDATA%.
function New-HookWorkFolder {
  $identity = [System.Security.Principal.WindowsIdentity]::GetCurrent()
  $principal = New-Object System.Security.Principal.WindowsPrincipal($identity)
  $isAdmin = $principal.IsInRole([System.Security.Principal.WindowsBuiltInRole]::Administrator)
  $parent = if ($isAdmin) { [Environment]::GetFolderPath('CommonApplicationData') } else { $env:LOCALAPPDATA }
  if (-not $parent) { throw 'Cannot determine isolated work folder parent directory' }
  $parentEntry = Get-Item -LiteralPath $parent -Force -ErrorAction SilentlyContinue
  if ($parentEntry) {
    Test-PlainItem $parent
    if (-not $parentEntry.PSIsContainer) { throw ($parent + ' is not a directory: refusing work folder') }
  } else {
    $anc = [System.IO.Path]::GetDirectoryName([System.IO.Path]::GetFullPath($parent))
    while ($anc -and -not (Get-Item -LiteralPath $anc -Force -ErrorAction SilentlyContinue)) {
      $anc = [System.IO.Path]::GetDirectoryName($anc)
    }
    if ($anc) { Test-PlainItem $anc }
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
    Test-PlainItem $parent
  }
  $path = Join-Path $parent ('veridger-hook-work-' + [guid]::NewGuid().ToString('N'))
  if (Get-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue) { throw ($path + ' exists already: the hook work folder could not be made') }
  $spec = New-WorkFolderSecurity $isAdmin $identity.User
  $null = [System.IO.Directory]::CreateDirectory($path, $spec.Security)
  try {
    Test-PlainItem $path
    $acl = Get-Acl -LiteralPath $path
    if (-not $acl.AreAccessRulesProtected) { throw ($path + ' inherits access entries: refusing work folder') }
    if ($acl.GetOwner([System.Security.Principal.SecurityIdentifier]).Value -ne $spec.Owner.Value) { throw ($path + ' has another owner: refusing work folder') }
    $expectedSids = @('S-1-5-18', $spec.Owner.Value)
    $seenSids = @()
    foreach ($rule in $acl.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier])) {
      if ($rule.IsInherited -or $rule.AccessControlType -ne 'Allow' -or $expectedSids -notcontains $rule.IdentityReference.Value) {
        throw ($path + ' gives access to ' + $rule.IdentityReference.Value + ': refusing work folder')
      }
      $seenSids += $rule.IdentityReference.Value
    }
    foreach ($sidVal in $expectedSids) {
      if ($seenSids -notcontains $sidVal) { throw ($path + ' is missing access entry ' + $sidVal + ': refusing work folder') }
    }
  } catch {
    $created = Get-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue
    if ($created -and -not ($created.Attributes -band [System.IO.FileAttributes]::ReparsePoint)) {
      Remove-Item -LiteralPath $path -Recurse -Force -ErrorAction SilentlyContinue
    }
    throw
  }
  return $path
}

function Invoke-HttpsDownload($url, $dest) {
  $allowed = @('github.com', 'objects.githubusercontent.com', 'release-assets.githubusercontent.com')
  $cur = [Uri]$url
  for ($hop = 0; $hop -le 3; $hop++) {
    if ($cur.Scheme -ne 'https' -or $cur.UserInfo -or ($cur.Port -ne 443 -and -not $cur.IsDefaultPort) -or ($allowed -notcontains $cur.Host.ToLowerInvariant())) {
      throw ('Disallowed download URI: ' + $cur.Host)
    }
    $req = [System.Net.HttpWebRequest]::Create($cur)
    $req.AllowAutoRedirect = $false
    $req.Timeout = 30000
    $req.ReadWriteTimeout = 60000
    $req.UserAgent = 'Veridger-Hook-Installer'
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

# Test-Sha256Entries <SHA256SUMS> <directory> <names>: every name has exactly one entry in the manifest and the file matches it.
function Test-Sha256Entries($sumsFile, $dir, $names) {
  $sums = @{}
  foreach ($l in Get-Content -LiteralPath $sumsFile) {
    if ($l -match '^([0-9a-fA-F]{64})\s+\*?([A-Za-z0-9._-]+)$') {
      $k = $Matches[2]
      if ($sums.ContainsKey($k)) { throw ('Duplicate SHA256SUMS entry: ' + $k) }
      $sums[$k] = $Matches[1].ToLowerInvariant()
    }
  }
  foreach ($f in $names) {
    if (-not $sums.ContainsKey($f)) { throw ('SHA256SUMS missing entry for ' + $f) }
    $actual = (Get-FileHash -LiteralPath (Join-Path $dir $f) -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actual -ne $sums[$f]) { throw ('SHA-256 mismatch for ' + $f) }
  }
}

# A directory of release files that was given with --jars is verified when it carries SHA256SUMS or its signature: both must be
# there, the signature must be valid, and the files must match. A directory of jars that you built yourself has neither and is
# used as it is (a build of your own is not signed).
function Test-LocalRelease($dir, $names) {
  $sumsPath = Join-Path $dir 'SHA256SUMS'
  $sigPath = Join-Path $dir 'SHA256SUMS.sig'
  if (-not (Test-Path -LiteralPath $sumsPath) -and -not (Test-Path -LiteralPath $sigPath)) { return }
  if (-not (Test-Path -LiteralPath $sumsPath -PathType Leaf)) { throw ($dir + ' holds SHA256SUMS.sig but no SHA256SUMS') }
  Test-ReleaseSignature $sumsPath $sigPath
  # without --version the directory may be of any release; with it, of that release only
  $expectedTag = if ($env:VH_VER_GIVEN) { $ver } else { 'latest' }
  $null = Test-ReleaseVersion $sumsPath $expectedTag
  Test-Sha256Entries $sumsPath $dir $names
}

try {
  $work = New-HookWorkFolder
  if (-not $jars) {
    if ($repo -notmatch '^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$') { throw 'Invalid --repo' }
    $base = if ($ver -eq 'latest') { 'https://github.com/' + $repo + '/releases/latest/download' } else { 'https://github.com/' + $repo + '/releases/download/' + $ver }
    $tmp = Join-Path $work 'download'
    New-Item -ItemType Directory -Force -Path $tmp | Out-Null
    Write-Host ('Downloading Veridger hook JARs from ' + $base + ' ...')
    foreach ($f in @('SHA256SUMS', 'SHA256SUMS.sig')) {
      Invoke-HttpsDownload ($base + '/' + $f) (Join-Path $tmp $f)
    }
    Test-ReleaseSignature (Join-Path $tmp 'SHA256SUMS') (Join-Path $tmp 'SHA256SUMS.sig')
    $releaseTag = Test-ReleaseVersion (Join-Path $tmp 'SHA256SUMS') $ver
    Write-Host ('The signature is valid for release ' + $releaseTag + '.')
    foreach ($f in @('ledger-client-hook.jar', 'ledger-hook-resident.jar', 'ledger-cli.jar')) {
      Invoke-HttpsDownload ($base + '/' + $f) (Join-Path $tmp $f)
    }
    Test-Sha256Entries (Join-Path $tmp 'SHA256SUMS') $tmp @('ledger-client-hook.jar', 'ledger-hook-resident.jar', 'ledger-cli.jar')
    $jars = $tmp
  } else {
    Test-PlainItem $jars
    $stage = Join-Path $work 'local-stage'
    New-Item -ItemType Directory -Force -Path $stage | Out-Null
    foreach ($f in @('ledger-client-hook.jar', 'ledger-hook-resident.jar', 'ledger-cli.jar', 'SHA256SUMS', 'SHA256SUMS.sig')) {
      $src = Join-Path $jars $f
      $entry = Get-Item -LiteralPath $src -Force -ErrorAction SilentlyContinue
      if (-not $entry) { continue }
      Test-PlainItem $src
      if (-not (Test-Path -LiteralPath $src -PathType Leaf)) { throw ($src + ' is not a file') }
      Copy-Item -LiteralPath $src -Destination (Join-Path $stage $f)
    }
    # the jar of the ledger-cli command is checked too when the directory has it (the directory of a release always has)
    $verified = @('ledger-client-hook.jar', 'ledger-hook-resident.jar')
    if (Test-Path -LiteralPath (Join-Path $stage 'ledger-cli.jar') -PathType Leaf) { $verified += 'ledger-cli.jar' }
    Test-LocalRelease $stage $verified
    $jars = $stage
  }
  # jars of your own (--jars) without a --version of a release are installed as 'local', not as the version of this script
  $tag = if ($tmp) { $releaseTag.TrimStart('v') } elseif ($ver -eq 'latest' -or -not $env:VH_VER_GIVEN) { 'local' } else { $ver.TrimStart('v') }
  $dest = Join-Path (Join-Path $env:LOCALAPPDATA 'Programs\veridger-hook') $tag
  New-Item -ItemType Directory -Force -Path $dest | Out-Null
  $jarPath = Join-Path $dest 'ledger-client-hook.jar'
  if (Test-Path -LiteralPath $jarPath) { try { & $java -jar $jarPath stop | Out-Null } catch { Write-Warning ('install-hook.cmd: could not stop existing resident hook: ' + $_.Exception.Message) } }
  $srcClient = Join-Path $jars 'ledger-client-hook.jar'
  $srcResident = Join-Path $jars 'ledger-hook-resident.jar'
  try { & $java -jar $srcClient stop | Out-Null } catch { Write-Warning ('install-hook.cmd: could not stop resident hook before copy: ' + $_.Exception.Message) }
  Copy-Item -Force -LiteralPath $srcClient -Destination $jarPath
  Copy-Item -Force -LiteralPath $srcResident -Destination (Join-Path $dest 'ledger-hook-resident.jar')

  $jvm = '-XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable'
  $flatMatcher = '^mcp__[A-Za-z0-9_-]+__(?:[A-Za-z0-9_-]+_)?(?:ledger_(issue_save|spec_save|task_save|criterion_save|transition|record_deliverable|record_case|record_verification|link|correct|batch|review|review_correct|whoami|adr_save|test_case_save|test_sync|test_results|rule_propose|rules_ack|rule_drafts|rule_decide|rules_publish|get|issue|spec|task|criterion|history|search|issues|specs|tasks|criteria|attention|stats|projects|codes|adr|adrs|verifications|verification|tests|rules)|artifact_(begin|chunk|finish|status|read))$'
  $agyMatcher = '^(call_mcp_tool|mcp:[A-Za-z0-9._-]+[:/_](?:[A-Za-z0-9._-]+[:/_])?(?:ledger_(issue_save|spec_save|task_save|criterion_save|transition|record_deliverable|record_case|record_verification|link|correct|batch|review|review_correct|whoami|adr_save|test_case_save|test_sync|test_results|rule_propose|rules_ack|rule_drafts|rule_decide|rules_publish|get|issue|spec|task|criterion|history|search|issues|specs|tasks|criteria|attention|stats|projects|codes|adr|adrs|verifications|verification|tests|rules)|artifact_(begin|chunk|finish|status|read)))$'
  $hosts = $hostsCsv.Split(',') | ForEach-Object { $_.Trim().ToLowerInvariant() } | Where-Object { $_ }
  $javaFwd = $java.Replace('\', '/')
  $jarFwd = $jarPath.Replace('\', '/')

  function Set-JsonProp($obj, $key, $val) {
    if ($obj.PSObject.Properties[$key]) { $obj.$key = $val } else { $obj | Add-Member -NotePropertyName $key -NotePropertyValue $val }
  }
  function Test-JsonObj($val) {
    return ($null -ne $val) -and ($val.GetType().FullName -eq 'System.Management.Automation.PSCustomObject')
  }
  function Load-JsonObj($file) {
    if (-not (Test-Path -LiteralPath $file)) { return [pscustomobject]@{} }
    $raw = [System.IO.File]::ReadAllText($file, [System.Text.Encoding]::UTF8)
    if ($raw.Length -gt 0 -and $raw[0] -eq [char]0xFEFF) { $raw = $raw.Substring(1) }
    if ([string]::IsNullOrWhiteSpace($raw)) { return [pscustomobject]@{} }
    $parsed = ConvertFrom-Json -InputObject $raw
    if (Test-JsonObj $parsed) { return $parsed }
    throw ($file + ': expected top-level JSON object')
  }
  function Write-JsonAtomic($file, $doc) {
    $dir = Split-Path $file -Parent
    if (-not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
    $tmpFile = Join-Path $dir ((Split-Path $file -Leaf) + '.' + [guid]::NewGuid().ToString('N') + '.tmp')
    try {
      # the bytes reach the disk (Flush with flushToDisk) before the file takes the place of the configuration
      $bytes = $utf8NoBom.GetBytes((($doc | ConvertTo-Json -Depth 12) + [Environment]::NewLine))
      $stream = New-Object System.IO.FileStream($tmpFile, [System.IO.FileMode]::CreateNew, [System.IO.FileAccess]::Write, [System.IO.FileShare]::None)
      try { $stream.Write($bytes, 0, $bytes.Length); $stream.Flush($true) } finally { $stream.Dispose() }
      if (Test-Path -LiteralPath $file) {
        [System.IO.File]::Replace($tmpFile, $file, [NullString]::Value)
      } else {
        [System.IO.File]::Move($tmpFile, $file)
      }
    } finally {
      if (Test-Path -LiteralPath $tmpFile) { Remove-Item -Force -LiteralPath $tmpFile -ErrorAction SilentlyContinue }
    }
  }
  # The text of a stored hook command: the script of a PowerShell -EncodedCommand decoded, else the command as it is. An encoded
  # part that is no base64 is kept as it is, with a warning, so one damaged entry does not stop the reading of the others.
  function Get-HookCommandText($command) {
    if ($command -match '^(?:[A-Za-z]:\\[^\s"]+?\\)?powershell\.exe -NoProfile -NonInteractive -EncodedCommand ([A-Za-z0-9+/=]+)$') {
      try {
        return [Text.Encoding]::Unicode.GetString([Convert]::FromBase64String($Matches[1]))
      } catch [System.FormatException] {
        Write-Warning ('install-hook.cmd: skipped unreadable encoded hook command: ' + $_.Exception.Message)
      }
    }
    return $command
  }
  function Update-PreToolUse($file, $client, $cmdText) {
    $dir = Split-Path $file -Parent
    if (-not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
    $doc = Load-JsonObj $file
    # "hooks" is an object and its "PreToolUse" an array when they have a value (null is no value): any other value is refused,
    # not replaced
    $hooksObj = [pscustomobject]@{}
    if ($doc.PSObject.Properties['hooks'] -and $null -ne $doc.hooks) {
      if (-not (Test-JsonObj $doc.hooks)) { throw ($file + ': expected "hooks" to be a JSON object') }
      $hooksObj = $doc.hooks
    }
    $existing = @()
    if ($hooksObj.PSObject.Properties['PreToolUse'] -and $null -ne $hooksObj.PreToolUse) {
      if ($hooksObj.PreToolUse -isnot [array]) { throw ($file + ': expected "hooks.PreToolUse" to be a JSON array') }
      $existing = @($hooksObj.PreToolUse)
    }
    if (Test-Path -LiteralPath $file) { Copy-Item -Force -LiteralPath $file -Destination ($file + '.bak') }
    $kept = @($existing | Where-Object {
      $keep = $true
      if ($_ -and $_.PSObject.Properties['hooks'] -and $_.hooks) {
        foreach ($h in @($_.hooks)) {
          if ($h -and $h.PSObject.Properties['command']) {
            $oldCommand = Get-HookCommandText ([string]$h.command)
            if ($oldCommand -like '*ledger-client-hook.jar*') { $keep = $false }
          }
        }
      }
      $keep
    })
    $kept += [pscustomobject]@{ matcher = $flatMatcher; hooks = @([pscustomobject]@{ type = 'command'; command = $cmdText; timeout = 10 }) }
    Set-JsonProp $hooksObj 'PreToolUse' $kept
    Set-JsonProp $doc 'hooks' $hooksObj
    Write-JsonAtomic $file $doc
    Write-Host ('Updated ' + $client + ' hook config: ' + $file)
  }

  # A command that works in any shell: an explicit System32 Windows PowerShell invocation of the Java call (no quoted path in
  # front for PowerShell to read as a string, and an absolute path in the system folder so cmd.exe never resolves powershell.exe
  # from an untrusted working directory). cmd.exe, PowerShell and Git Bash all run it. Codex runs a hook command in the shell of
  # the session, which on Windows is PowerShell (pwsh, else powershell) and cmd.exe only when it finds no PowerShell
  # (openai/codex@ae78265f08244e7543e783f217a8b07102653208, codex-rs/shell-command/src/shell_detect.rs, default_user_shell_from_path,
  # and codex-rs/hooks/src/engine/command_runner.rs, build_command; read 2026-12-01); Claude Code runs a command in PowerShell
  # when Git Bash is not installed (the hooks reference of Claude Code, field "shell").
  function New-PowerShellHookCommand($client) {
    $psExe = Join-Path ([Environment]::SystemDirectory) 'WindowsPowerShell\v1.0\powershell.exe'
    $script = "& '" + $javaFwd.Replace("'", "''") + "' " + $jvm + " -jar '" + $jarFwd.Replace("'", "''") + "' " + $client + "; exit `$LASTEXITCODE"
    return $psExe + ' -NoProfile -NonInteractive -EncodedCommand ' + [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($script))
  }
  # A word for bash: in double quotes, the form that is read everywhere, unless the path has a character that bash reads inside
  # double quotes ($ ` \ "), and then in single quotes.
  function ConvertTo-BashWord($text) {
    if ($text -match '[$`\\"]') { return "'" + $text.Replace("'", "'\''") + "'" }
    return '"' + $text + '"'
  }
  # One argument of a command line of Windows (the rules of CommandLineToArgvW), for a program that is given a command to run.
  function ConvertTo-ArgvWord($text) {
    $word = New-Object System.Text.StringBuilder
    [void]$word.Append('"')
    $slashes = 0
    foreach ($ch in $text.ToCharArray()) {
      if ($ch -eq [char]92) { $slashes++; continue }
      if ($ch -eq [char]34) { [void]$word.Append([char]92, $slashes * 2 + 1); [void]$word.Append('"'); $slashes = 0; continue }
      if ($slashes -gt 0) { [void]$word.Append([char]92, $slashes); $slashes = 0 }
      [void]$word.Append($ch)
    }
    if ($slashes -gt 0) { [void]$word.Append([char]92, $slashes * 2) }
    [void]$word.Append('"')
    return $word.ToString()
  }
  # The bash.exe of Git for Windows that Claude Code runs hook commands in. CLAUDE_CODE_GIT_BASH_PATH names it when that is a file
  # named bash.exe, sh.exe, bash or sh (the case of the name does not matter). A variable that names no file, or a file of another
  # name, is ignored: Claude Code goes on as if the variable were not set and finds Git Bash itself, and so does this function,
  # in the way of Claude Code: the Git on the PATH, then the usual folders of Git for Windows. $null when there is none.
  # Source: https://code.claude.com/docs/en/env-vars (CLAUDE_CODE_GIT_BASH_PATH), read 2026-12-01. A Claude Code before v2.1.219
  # does not ignore such a variable: it exits at startup when the path does not exist, and runs any existing file as the shell.
  function Find-GitBash {
    $explicit = $env:CLAUDE_CODE_GIT_BASH_PATH
    if ($explicit) {
      if ((Test-Path -LiteralPath $explicit -PathType Leaf) -and (@('bash.exe', 'sh.exe', 'bash', 'sh') -contains (Split-Path -Leaf $explicit).ToLowerInvariant())) { return $explicit }
      Write-Warning ('CLAUDE_CODE_GIT_BASH_PATH (' + $explicit + ') is not an existing file named bash.exe, sh.exe, bash or sh: Claude Code v2.1.219 and later ignore it and find Git Bash as if it were not set, and so does this installer; before v2.1.219 Claude Code exits at startup when the path does not exist and runs any existing file as its shell, so correct or remove the variable.')
    }
    $git = Get-Command git.exe -ErrorAction SilentlyContinue
    $candidates = @()
    if ($git) {
      $root = Split-Path -Parent (Split-Path -Parent $git.Source)
      $candidates += (Join-Path $root 'bin\bash.exe')
    }
    foreach ($base in @($env:ProgramFiles, ${env:ProgramFiles(x86)}, (Join-Path $env:LOCALAPPDATA 'Programs'))) {
      if ($base) { $candidates += (Join-Path $base 'Git\bin\bash.exe') }
    }
    foreach ($candidate in $candidates) {
      if (Test-Path -LiteralPath $candidate -PathType Leaf) { return $candidate }
    }
    return $null
  }

  $gitBash = $null
  # the configurations written so far: the message of a failed start names them
  $configured = @()
  if ($hosts -contains 'claude') { $gitBash = Find-GitBash }
  if ($hosts -contains 'codex') {
    Update-PreToolUse (Join-Path $env:USERPROFILE '.codex\hooks.json') 'codex' (New-PowerShellHookCommand 'codex')
    $configured += ('codex: ' + (Join-Path $env:USERPROFILE '.codex\hooks.json'))
  }
  if ($hosts -contains 'claude') {
    $claudeCommand = if ($gitBash) { (ConvertTo-BashWord $javaFwd) + ' ' + $jvm + ' -jar ' + (ConvertTo-BashWord $jarFwd) + ' claude' } else { New-PowerShellHookCommand 'claude' }
    Update-PreToolUse (Join-Path $env:USERPROFILE '.claude\settings.json') 'claude' $claudeCommand
    $configured += ('claude: ' + (Join-Path $env:USERPROFILE '.claude\settings.json'))
  }
  if (($hosts -contains 'antigravity') -or ($hosts -contains 'gemini')) {
    $agyFile = Join-Path $env:USERPROFILE '.gemini\config\hooks.json'
    $dir = Split-Path $agyFile -Parent
    if (-not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
    $doc = Load-JsonObj $agyFile
    if (Test-Path -LiteralPath $agyFile) { Copy-Item -Force -LiteralPath $agyFile -Destination ($agyFile + '.bak') }
    foreach ($old in @('pg-ledger-host-attestation', 'agent-ledger-host-attestation')) {
      if ($doc.PSObject.Properties[$old]) { $doc.PSObject.Properties.Remove($old) }
    }
    $agyCommand = if ($javaFwd.Contains('%') -or $jarFwd.Contains('%')) {
      New-PowerShellHookCommand 'antigravity'
    } else {
      '"' + $javaFwd + '" ' + $jvm + ' -jar "' + $jarFwd + '" antigravity'
    }
    Set-JsonProp $doc 'veridger-host-attestation' ([pscustomobject]@{
      enabled = $true
      PreToolUse = @([pscustomobject]@{
        matcher = $agyMatcher
        hooks = @([pscustomobject]@{ type = 'command'; command = $agyCommand; timeout = 10 })
      })
    })
    Write-JsonAtomic $agyFile $doc
    Write-Host ('Updated antigravity hook config: ' + $agyFile)
    $configured += ('antigravity: ' + $agyFile)
  }

  # The resident program is a server: start it here and wait until it is ready, so that the first call of a host finds it running.
  # It keeps running until 'java -jar ledger-client-hook.jar stop', a client of another build, or the end of its process (a
  # restart of the PC: the first call after that starts it again). A start that fails stops the installation; the hook jars and
  # the configurations of the hosts are in place by then, so the message says what was done, what was not, and what to run.
  & $java -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable -jar $jarPath start
  if ($LASTEXITCODE -ne 0) {
    $lines = @(('The resident hook program could not be started (exit code ' + $LASTEXITCODE + '; the message of the hook is above).'),
      ('Done before the failure: the hook jars were installed in ' + $dest + ', and the hook was written into the configuration of these hosts:'))
    $lines += @($configured | ForEach-Object { '  ' + $_ })
    $lines += @('Not done: the Scheduled Task that starts the program at logon, the ledger-cli command and the smoke test.',
      'The program may still be starting; its log is resident.log in its state folder under .veridger\resident of your user folder.',
      'Run this installer again with the same options: it does the remaining steps.')
    # written as lines of their own: the console breaks the text of an error at its width, inside the paths
    foreach ($line in $lines) { Write-Host ('install-hook.cmd: ' + $line) }
    throw 'The resident hook program could not be started: the lines above say what was done and what to run.'
  }

  # The resident program does not survive a restart of the PC. A Scheduled Task of the current user starts it at every logon:
  # the least privilege of the user, no window, no time limit, one instance. The task runs 'start', which returns when
  # the program is ready (and does nothing when it runs already). A task that cannot be registered is a warning, not a failure:
  # without it the first call of a host after a restart starts the program, as before. It names the jar of this installation, so
  # every installation or update registers it again; --no-autostart removes it.
  $taskName = 'Veridger Hook Resident'
  $schtasksExe = Join-Path ([Environment]::SystemDirectory) 'schtasks.exe'
  function Invoke-Schtasks([string[]]$schtasksArguments) {
    $saved = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try { $text = & $schtasksExe @schtasksArguments 2>&1 | Out-String } finally { $ErrorActionPreference = $saved }
    $code = $LASTEXITCODE
    $global:LASTEXITCODE = 0
    return [pscustomobject]@{ ExitCode = $code; Text = $text.Trim() }
  }
  function Register-HookAutostart {
    $javaFull = (Resolve-Path -LiteralPath $java).ProviderPath
    $javaw = Join-Path (Split-Path -Parent $javaFull) 'javaw.exe'
    $launcher = if (Test-Path -LiteralPath $javaw -PathType Leaf) { $javaw } else { $javaFull }
    $user = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
    $arguments = $jvm + ' -jar "' + $jarPath + '" start'
    $task = '<?xml version="1.0" encoding="UTF-16"?>' + [Environment]::NewLine +
      '<Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">' + [Environment]::NewLine +
      '  <RegistrationInfo><Description>Starts the resident program of the Veridger client hook at logon.</Description></RegistrationInfo>' + [Environment]::NewLine +
      '  <Triggers><LogonTrigger><Enabled>true</Enabled><UserId>' + [System.Security.SecurityElement]::Escape($user) + '</UserId></LogonTrigger></Triggers>' + [Environment]::NewLine +
      '  <Principals><Principal id="Author"><UserId>' + [System.Security.SecurityElement]::Escape($user) + '</UserId><LogonType>InteractiveToken</LogonType><RunLevel>LeastPrivilege</RunLevel></Principal></Principals>' + [Environment]::NewLine +
      '  <Settings><MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy><DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries><StopIfGoingOnBatteries>false</StopIfGoingOnBatteries><AllowHardTerminate>true</AllowHardTerminate><StartWhenAvailable>true</StartWhenAvailable><ExecutionTimeLimit>PT0S</ExecutionTimeLimit><Hidden>true</Hidden><Enabled>true</Enabled></Settings>' + [Environment]::NewLine +
      '  <Actions Context="Author"><Exec><Command>' + [System.Security.SecurityElement]::Escape($launcher) + '</Command><Arguments>' + [System.Security.SecurityElement]::Escape($arguments) + '</Arguments></Exec></Actions>' + [Environment]::NewLine +
      '</Task>' + [Environment]::NewLine
    $taskFile = Join-Path $work 'scheduled-task.xml'
    try {
      [System.IO.File]::WriteAllText($taskFile, $task, [System.Text.Encoding]::Unicode)
      $result = Invoke-Schtasks @('/Create', '/TN', $taskName, '/XML', $taskFile, '/F')
    } finally {
      Remove-Item -LiteralPath $taskFile -Force -ErrorAction SilentlyContinue
    }
    if ($result.ExitCode -eq 0) {
      Write-Host ('Registered the Scheduled Task "' + $taskName + '": the resident hook program starts at every logon of ' + $user + '.')
    } else {
      Write-Warning ('The Scheduled Task "' + $taskName + '" could not be registered (schtasks said: ' + $result.Text + '). The resident program is started by the first call of a host after a restart of the PC.')
    }
  }
  function Unregister-HookAutostart {
    $result = Invoke-Schtasks @('/Query', '/TN', $taskName)
    if ($result.ExitCode -ne 0) { return }
    $result = Invoke-Schtasks @('/Delete', '/TN', $taskName, '/F')
    if ($result.ExitCode -eq 0) { Write-Host ('Removed the Scheduled Task "' + $taskName + '".') }
    else { Write-Warning ('The Scheduled Task "' + $taskName + '" could not be removed (schtasks said: ' + $result.Text + ').') }
  }
  if ($autostart) { Register-HookAutostart } else { Unregister-HookAutostart }

  # The ledger-cli command: the files of an attachment travel with ledger-cli attachments-upload and attachments-download (the
  # instructions of the server say so), and a client PC has no other way to get that command: the jar is installed beside the hook, in
  # the folder of its own version, and the command is a small batch file that runs it with the Java of this installation. It is written
  # into Microsoft\WindowsApps of the user (on the PATH of every user, so no PATH is edited) or into the folder of --cli-bin, in the
  # OEM code page of the console (cmd.exe reads a batch file in it). A file of that name that this installer did not write is kept as
  # ledger-cli.cmd.backup. A directory of your own jars (--jars) that has no ledger-cli.jar installs no command.
  function Install-CliCommand {
    $sourceCli = Join-Path $jars 'ledger-cli.jar'
    if (-not (Test-Path -LiteralPath $sourceCli -PathType Leaf)) {
      Write-Host ('install-hook.cmd: no ledger-cli.jar in ' + $jars + ': the ledger-cli command is not installed.')
      return
    }
    $cliDest = Join-Path (Join-Path $env:LOCALAPPDATA 'Programs\veridger-cli') $tag
    New-Item -ItemType Directory -Force -Path $cliDest | Out-Null
    New-Item -ItemType Directory -Force -Path $cliBin | Out-Null
    $cliJar = Join-Path $cliDest 'ledger-cli.jar'
    Copy-Item -Force -LiteralPath $sourceCli -Destination $cliJar
    $cmdFile = Join-Path $cliBin 'ledger-cli.cmd'
    $marker = 'rem Written by deploy\install-hook.cmd'
    if ((Test-Path -LiteralPath $cmdFile -PathType Leaf) -and -not (Select-String -LiteralPath $cmdFile -SimpleMatch -Pattern $marker -Quiet)) {
      Move-Item -Force -LiteralPath $cmdFile -Destination ($cmdFile + '.backup')
      Write-Host ('The file ' + $cmdFile + ' was not written by this installer: kept as ' + $cmdFile + '.backup.')
    }
    $javaFull = (Resolve-Path -LiteralPath $java).ProviderPath
    # a percent sign is doubled in a batch file; a double quote cannot be in a path of Windows
    $javaWord = '"' + $javaFull.Replace('%', '%%') + '"'
    $jarWord = '"' + $cliJar.Replace('%', '%%') + '"'
    $lines = @('@echo off', ($marker + ': runs the ledger-cli.jar of the installation ' + $tag + ' with the Java of that installation. The next run of the installer replaces this file.'),
      ($javaWord + ' -jar ' + $jarWord + ' %*'), 'exit /b %ERRORLEVEL%')
    $oem = [System.Text.Encoding]::GetEncoding([System.Globalization.CultureInfo]::CurrentCulture.TextInfo.OEMCodePage)
    [System.IO.File]::WriteAllText($cmdFile, (($lines -join "`r`n") + "`r`n"), $oem)
    Write-Host ('Installed the ledger-cli command (' + $cmdFile + ', which runs ' + $cliJar + ').')
    $folders = @(($env:PATH -split ';') | Where-Object { $_ } | ForEach-Object { $_.TrimEnd('\') })
    if ($folders -notcontains $cliBin.TrimEnd('\')) {
      Write-Warning ('The folder ' + $cliBin + ' is not on your PATH: add it to the PATH of your user to run ledger-cli by its name.')
    }
  }
  Install-CliCommand

  # The smoke test runs the command that is STORED in the configuration of the host, in the shell in which that host runs
  # it, not Java directly: a stored command that its host cannot run (a quoted path in front of PowerShell, for one) fails here
  # and not at the first write of the user. cmd.exe runs it as 'cmd.exe /d /s /c "<command>"' (Codex gets to cmd.exe only when it
  # finds no PowerShell, as 'cmd.exe /c "<command>"', or when it has no session shell, as '%COMSPEC% /C "<command>"'),
  # PowerShell as -EncodedCommand of the command text, Git Bash as 'bash -c <command>'. The PowerShell of Codex is the 'codexps'
  # kind: pwsh (else powershell) with '-NoProfile -Command "<command>" plus the lines that map the exit code' as Codex builds it
  # (openai/codex@ae78265f08244e7543e783f217a8b07102653208, codex-rs/hooks/src/engine/command_runner.rs build_command,
  # codex-rs/core/src/shell.rs derive_exec_args; read 2026-12-01).
  function Get-StoredHookCommand($file, $client) {
    $doc = Load-JsonObj $file
    $entries = @()
    if ($client -eq 'antigravity') {
      if ($doc.PSObject.Properties['veridger-host-attestation'] -and $doc.'veridger-host-attestation'.PSObject.Properties['PreToolUse']) { $entries = @($doc.'veridger-host-attestation'.PreToolUse) }
    } elseif ($doc.PSObject.Properties['hooks'] -and $doc.hooks.PSObject.Properties['PreToolUse']) {
      $entries = @($doc.hooks.PreToolUse)
    }
    foreach ($entry in $entries) {
      foreach ($h in @($entry.hooks)) {
        if ($h -and $h.PSObject.Properties['command']) {
          $text = [string]$h.command
          if ((Get-HookCommandText $text) -like '*ledger-client-hook.jar*') { return $text }
        }
      }
    }
    throw ('The configuration of ' + $client + ' (' + $file + ') holds no command of the Veridger hook after the installation.')
  }
  function Invoke-HookInShell($shell, $command, $eventJson) {
    $stdin = Join-Path $work 'smoke-stdin.json'
    $stdout = Join-Path $work 'smoke-stdout.txt'
    $stderr = Join-Path $work 'smoke-stderr.txt'
    try {
      [System.IO.File]::WriteAllText($stdin, $eventJson, $utf8NoBom)
      if ($shell.Kind -eq 'cmd') {
        $program = Join-Path ([Environment]::SystemDirectory) 'cmd.exe'
        $arguments = '/d /s /c "' + $command + '"'
      } elseif ($shell.Kind -eq 'codexps') {
        # the line Codex runs: pwsh, or powershell when there is no pwsh, -NoProfile -Command with one argument (the command and
        # the lines that turn the result of the last command into the exit code)
        $pwsh = Get-Command pwsh.exe -ErrorAction SilentlyContinue
        $program = if ($pwsh) { $pwsh.Source } else { Join-Path ([Environment]::SystemDirectory) 'WindowsPowerShell\v1.0\powershell.exe' }
        $script = $command + "`n" + 'if ($?) { exit 0 }' + "`n" + 'if ($LASTEXITCODE) { exit $LASTEXITCODE }' + "`n" + 'exit 1'
        $arguments = '-NoProfile -Command ' + (ConvertTo-ArgvWord $script)
      } elseif ($shell.Kind -eq 'powershell') {
        $program = Join-Path ([Environment]::SystemDirectory) 'WindowsPowerShell\v1.0\powershell.exe'
        $arguments = '-NoProfile -NonInteractive -EncodedCommand ' + [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($command))
      } else {
        $program = $shell.Path
        $arguments = '-c ' + (ConvertTo-ArgvWord $command)
      }
      $exitCode = Invoke-ChildProcess $program $arguments $stdin $stdout $stderr 120
      return [pscustomobject]@{ ExitCode = $exitCode; Output = [System.IO.File]::ReadAllText($stdout); Error = [System.IO.File]::ReadAllText($stderr) }
    } finally {
      Remove-Item -LiteralPath $stdin, $stdout, $stderr -Force -ErrorAction SilentlyContinue
    }
  }
  function Test-HookClient($client, $file, $shells, $eventJson, $expected) {
    # the hook signs with the host key of this PC (created by this first call): the token is ala5.<version>.<author>.<tool>... and the author is the third part in unpadded base64url
    $expectedPart = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($expected)).TrimEnd('=').Replace('+', '-').Replace('/', '_')
    $stored = Get-StoredHookCommand $file $client
    foreach ($shell in $shells) {
      $result = Invoke-HookInShell $shell $stored $eventJson
      if ($result.ExitCode -ne 0 -or $result.Output -notlike ('*"_hostAttestation":"ala5.*.' + $expectedPart + '.*')) {
        throw ($client + ' smoke test failed: the command stored in ' + $file + ' did not run in ' + $shell.Name + ' (exit code ' + $result.ExitCode + '): ' + $result.Output + $result.Error + ' The command: ' + $stored)
      }
    }
  }
  $cmdShell = [pscustomobject]@{ Name = 'cmd.exe'; Kind = 'cmd'; Path = $null }
  $powerShell = [pscustomobject]@{ Name = 'PowerShell'; Kind = 'powershell'; Path = $null }
  $codexPowerShell = [pscustomobject]@{ Name = 'PowerShell (as Codex runs it)'; Kind = 'codexps'; Path = $null }
  if ($hosts -contains 'codex') {
    Test-HookClient 'codex' (Join-Path $env:USERPROFILE '.codex\hooks.json') @($codexPowerShell, $cmdShell) '{"hook_event_name":"PreToolUse","session_id":"install-smoke","tool_name":"mcp__veridger__ledger_ledger_whoami","tool_input":{}}' 'codex:install-smoke'
  }
  if ($hosts -contains 'claude') {
    $claudeShell = if ($gitBash) { [pscustomobject]@{ Name = 'Git Bash'; Kind = 'bash'; Path = $gitBash } } else { $powerShell }
    Test-HookClient 'claude' (Join-Path $env:USERPROFILE '.claude\settings.json') @($claudeShell) '{"hook_event_name":"PreToolUse","session_id":"install-smoke","tool_name":"mcp__veridger__ledger_ledger_whoami","tool_input":{}}' 'claude:install-smoke'
  }
  if (($hosts -contains 'antigravity') -or ($hosts -contains 'gemini')) {
    Test-HookClient 'antigravity' (Join-Path $env:USERPROFILE '.gemini\config\hooks.json') @($cmdShell) '{"conversationId":"install-smoke","toolCall":{"name":"mcp:veridger:ledger_whoami","args":{}}}' 'gemini:install-smoke'
  }
  Write-Host ('install-hook.cmd: verified (' + $jarPath + ').')
  Write-Host 'install-hook.cmd: next, print the host key of this PC for the MCP server name of your host and give it to the owner of the ledger,'
  Write-Host ('  who registers it with host-key-register: "' + $java + '" -jar "' + $jarPath + '" host-key <server>')
  Write-Host 'install-hook.cmd: if you use Codex, open /hooks in Codex to review and trust the updated hook.'
  $global:LASTEXITCODE = 0
} catch {
  [Console]::Error.WriteLine($_.Exception.Message)
  exit 1
} finally {
  if ($work -and (Get-Item -LiteralPath $work -Force -ErrorAction SilentlyContinue)) { Remove-Item -Recurse -Force -LiteralPath $work -ErrorAction SilentlyContinue }
}
