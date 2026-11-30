@echo off
rem deploy\install-hook.cmd: one-stop Veridger client hook installer for Codex, Claude Code, and Gemini/Antigravity on
rem Windows. Downloads ledger-client-hook.jar and ledger-hook-resident.jar from GitHub Releases (or uses --jars=<dir>),
rem verifies the SSH signature of SHA256SUMS with the pinned release key and then every artifact against it (nothing is
rem installed when either fails), stops any running resident hook before copying into a
rem versioned directory under %LOCALAPPDATA%\Programs\veridger-hook (preserving prior versions as rollback backup),
rem safely merges PreToolUse entries using PowerShell 5.1-compatible JSON (UTF-8 without BOM), starts the resident hook
rem program (a server: it runs until it is stopped, so an installation or an update leaves it running), and runs a live
rem smoke test on mcp__veridger__ledger_ledger_whoami.
rem
rem Usage:
rem   deploy\install-hook.cmd [--version=latest|v11.0.1] [--jars=<local-dir>] [--hosts=codex,claude,antigravity] [--java=<path>]
rem The default version is the release this script belongs to; --version=latest takes the newest release and verifies it the same way.
setlocal EnableExtensions DisableDelayedExpansion
set "VH_VER=v11.0.1"
set "VH_VER_GIVEN="
set "VH_REPO=jaeseongs95/veridger"
set "VH_JARS="
set "VH_HOSTS=codex,claude,antigravity"
set "VH_JAVA="
set "VH_SELF=%~f0"

:parse
if "%~1"=="" goto :parsed
set "A=%~1"
if /i "%A%"=="--version" goto :opt_version
if /i "%A%"=="--repo" goto :opt_repo
if /i "%A%"=="--jars" goto :opt_jars
if /i "%A%"=="--java" goto :opt_java
if /i "%A%"=="--hosts" goto :opt_hosts
if /i "%A:~0,10%"=="--version=" goto :eq_version
if /i "%A:~0,7%"=="--repo=" goto :eq_repo
if /i "%A:~0,7%"=="--jars=" goto :eq_jars
if /i "%A:~0,8%"=="--hosts=" goto :eq_hosts
if /i "%A:~0,7%"=="--java=" goto :eq_java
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

:missing
echo install-hook.cmd: missing value for option
exit /b 1

:parsed
powershell -NoProfile -ExecutionPolicy Bypass -Command "$s=[System.IO.File]::ReadAllText($env:VH_SELF,[System.Text.Encoding]::UTF8); $m='#'+'__VERIDGER_HOOK_PS__'; $i=$s.IndexOf($m); & ([scriptblock]::Create($s.Substring($i+$m.Length)))"
exit /b %ERRORLEVEL%
#__VERIDGER_HOOK_PS__
$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$ver = $env:VH_VER
$repo = $env:VH_REPO
$jars = $env:VH_JARS
$hostsCsv = $env:VH_HOSTS
$java = $env:VH_JAVA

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

# Test-ReleaseSignature <SHA256SUMS> <SHA256SUMS.sig>: returns only when the file is signed by the release key in the namespace
# veridger-release; otherwise it throws the reason. No signature, a damaged or forged one, the signature of another key or
# namespace, a changed SHA256SUMS, or no ssh-keygen.exe all fail, and nothing is installed after a failure. ssh-keygen.exe is
# taken from the System32\OpenSSH folder of Windows only, never from the PATH, because these scripts run with administrator
# rights. The bytes of SHA256SUMS go to ssh-keygen unchanged (a redirected file, not a PowerShell pipeline).
function Test-ReleaseSignature($sumsFile, $sigFile) {
  $sshKeygen = Join-Path $env:SystemRoot 'System32\OpenSSH\ssh-keygen.exe'
  if (-not (Test-Path -LiteralPath $sshKeygen -PathType Leaf)) {
    throw 'ssh-keygen.exe was not found in the System32\OpenSSH folder of Windows. It is part of the OpenSSH Client, an optional feature of Windows (Settings, Apps, Optional features). Add it and run this again. The PATH is not searched.'
  }
  if (-not (Test-Path -LiteralPath $sigFile -PathType Leaf) -or (Get-Item -LiteralPath $sigFile).Length -eq 0) {
    throw 'The release is not signed: SHA256SUMS.sig is missing or empty, and an unsigned release is not installed.'
  }
  $allowed = [System.IO.Path]::GetTempFileName()
  $stdout = [System.IO.Path]::GetTempFileName()
  $stderr = [System.IO.Path]::GetTempFileName()
  try {
    [System.IO.File]::WriteAllText($allowed, ('veridger-release namespaces="veridger-release" ' + $releaseSigningKey + [char]10), [System.Text.UTF8Encoding]::new($false))
    $arguments = '-Y verify -f "' + $allowed + '" -I veridger-release -n veridger-release -s "' + $sigFile + '"'
    $run = Start-Process -FilePath $sshKeygen -ArgumentList $arguments -RedirectStandardInput $sumsFile -RedirectStandardOutput $stdout -RedirectStandardError $stderr -NoNewWindow -Wait -PassThru
    if ($run.ExitCode -ne 0) {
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
  if (-not $jars) {
    if ($repo -notmatch '^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$') { throw 'Invalid --repo' }
    $base = if ($ver -eq 'latest') { 'https://github.com/' + $repo + '/releases/latest/download' } else { 'https://github.com/' + $repo + '/releases/download/' + $ver }
    $tmp = Join-Path $env:TEMP ('veridger-hook-' + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Force -Path $tmp | Out-Null
    Write-Host ('Downloading Veridger hook JARs from ' + $base + ' ...')
    foreach ($f in @('SHA256SUMS', 'SHA256SUMS.sig')) {
      Invoke-HttpsDownload ($base + '/' + $f) (Join-Path $tmp $f)
    }
    Test-ReleaseSignature (Join-Path $tmp 'SHA256SUMS') (Join-Path $tmp 'SHA256SUMS.sig')
    $releaseTag = Test-ReleaseVersion (Join-Path $tmp 'SHA256SUMS') $ver
    Write-Host ('The signature is valid for release ' + $releaseTag + '.')
    foreach ($f in @('ledger-client-hook.jar', 'ledger-hook-resident.jar')) {
      Invoke-HttpsDownload ($base + '/' + $f) (Join-Path $tmp $f)
    }
    Test-Sha256Entries (Join-Path $tmp 'SHA256SUMS') $tmp @('ledger-client-hook.jar', 'ledger-hook-resident.jar')
    $jars = $tmp
  } else {
    Test-LocalRelease $jars @('ledger-client-hook.jar', 'ledger-hook-resident.jar')
  }
  # jars of your own (--jars) without a --version of a release are installed as 'local', not as the version of this script
  $tag = if ($tmp) { if ($ver -eq 'latest') { 'latest' } else { $ver.TrimStart('v') } } elseif ($ver -eq 'latest' -or -not $env:VH_VER_GIVEN) { 'local' } else { $ver.TrimStart('v') }
  $dest = Join-Path (Join-Path $env:LOCALAPPDATA 'Programs\veridger-hook') $tag
  New-Item -ItemType Directory -Force -Path $dest | Out-Null
  $jarPath = Join-Path $dest 'ledger-client-hook.jar'
  if (Test-Path -LiteralPath $jarPath) { try { & $java -jar $jarPath stop | Out-Null } catch {} }
  $srcClient = Join-Path $jars 'ledger-client-hook.jar'
  $srcResident = Join-Path $jars 'ledger-hook-resident.jar'
  try { & $java -jar $srcClient stop | Out-Null } catch {}
  Copy-Item -Force -LiteralPath $srcClient -Destination $jarPath
  Copy-Item -Force -LiteralPath $srcResident -Destination (Join-Path $dest 'ledger-hook-resident.jar')

  $jvm = '-XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable'
  $flatMatcher = '^mcp__[A-Za-z0-9_-]+__(?:[A-Za-z0-9_-]+_)?(?:ledger_(issue_save|spec_save|task_save|criterion_save|transition|record_deliverable|record_case|link|correct|batch|review|review_correct|whoami)|artifact_(begin|chunk|finish|status|read))$'
  $agyMatcher = '^(call_mcp_tool|mcp:[A-Za-z0-9._-]+[:/_](?:[A-Za-z0-9._-]+[:/_])?(?:ledger_(issue_save|spec_save|task_save|criterion_save|transition|record_deliverable|record_case|link|correct|batch|review|review_correct|whoami)|artifact_(begin|chunk|finish|status|read)))$'
  $hosts = $hostsCsv.Split(',') | ForEach-Object { $_.Trim().ToLowerInvariant() } | Where-Object { $_ }
  $javaFwd = $java.Replace('\', '/')
  $jarFwd = $jarPath.Replace('\', '/')

  function Set-JsonProp($obj, $key, $val) {
    if ($obj.PSObject.Properties[$key]) { $obj.$key = $val } else { $obj | Add-Member -NotePropertyName $key -NotePropertyValue $val }
  }
  function Load-JsonObj($file) {
    if (-not (Test-Path -LiteralPath $file)) { return [pscustomobject]@{} }
    $raw = [System.IO.File]::ReadAllText($file, [System.Text.Encoding]::UTF8)
    if ($raw.Length -gt 0 -and $raw[0] -eq [char]0xFEFF) { $raw = $raw.Substring(1) }
    if ([string]::IsNullOrWhiteSpace($raw)) { return [pscustomobject]@{} }
    $parsed = $raw | ConvertFrom-Json
    if ($parsed -is [pscustomobject]) { return $parsed }
    return [pscustomobject]@{}
  }
  function Update-PreToolUse($file, $client, $cmdText) {
    $dir = Split-Path $file -Parent
    if (-not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
    if (Test-Path -LiteralPath $file) { Copy-Item -Force -LiteralPath $file -Destination ($file + '.bak') }
    $doc = Load-JsonObj $file
    $hooksObj = if ($doc.PSObject.Properties['hooks'] -and ($doc.hooks -is [pscustomobject])) { $doc.hooks } else { [pscustomobject]@{} }
    $existing = if ($hooksObj.PSObject.Properties['PreToolUse'] -and $hooksObj.PreToolUse) { @($hooksObj.PreToolUse) } else { @() }
    $kept = @($existing | Where-Object {
      $keep = $true
      if ($_ -and $_.PSObject.Properties['hooks'] -and $_.hooks) {
        foreach ($h in @($_.hooks)) {
          if ($h -and $h.PSObject.Properties['command']) {
            $oldCommand = [string]$h.command
            if ($oldCommand -match '^powershell\.exe -NoProfile -NonInteractive -EncodedCommand ([A-Za-z0-9+/=]+)$') {
              try { $oldCommand = [Text.Encoding]::Unicode.GetString([Convert]::FromBase64String($Matches[1])) } catch { }
            }
            if ($oldCommand -like '*ledger-client-hook.jar*') { $keep = $false }
          }
        }
      }
      $keep
    })
    $kept += [pscustomobject]@{ matcher = $flatMatcher; hooks = @([pscustomobject]@{ type = 'command'; command = $cmdText; timeout = 10 }) }
    Set-JsonProp $hooksObj 'PreToolUse' $kept
    Set-JsonProp $doc 'hooks' $hooksObj
    [System.IO.File]::WriteAllText($file, (($doc | ConvertTo-Json -Depth 12) + [Environment]::NewLine), $utf8NoBom)
    Write-Host ('Updated ' + $client + ' hook config: ' + $file)
  }

  if ($hosts -contains 'codex') {
    # Codex uses the session shell on Windows. Encode an explicit invocation so both cmd and PowerShell preserve paths.
    $codexScript = "& '" + $javaFwd.Replace("'", "''") + "' " + $jvm + " -jar '" + $jarFwd.Replace("'", "''") + "' codex; exit `$LASTEXITCODE"
    $codexCommand = 'powershell.exe -NoProfile -NonInteractive -EncodedCommand ' + [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($codexScript))
    Update-PreToolUse (Join-Path $env:USERPROFILE '.codex\hooks.json') 'codex' $codexCommand
  }
  if ($hosts -contains 'claude') { Update-PreToolUse (Join-Path $env:USERPROFILE '.claude\settings.json') 'claude' ('"' + $javaFwd + '" ' + $jvm + ' -jar "' + $jarFwd + '" claude') }
  if (($hosts -contains 'antigravity') -or ($hosts -contains 'gemini')) {
    $agyFile = Join-Path $env:USERPROFILE '.gemini\config\hooks.json'
    $dir = Split-Path $agyFile -Parent
    if (-not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
    if (Test-Path -LiteralPath $agyFile) { Copy-Item -Force -LiteralPath $agyFile -Destination ($agyFile + '.bak') }
    $doc = Load-JsonObj $agyFile
    foreach ($old in @('pg-ledger-host-attestation', 'agent-ledger-host-attestation')) {
      if ($doc.PSObject.Properties[$old]) { $doc.PSObject.Properties.Remove($old) }
    }
    Set-JsonProp $doc 'veridger-host-attestation' ([pscustomobject]@{
      enabled = $true
      PreToolUse = @([pscustomobject]@{
        matcher = $agyMatcher
        hooks = @([pscustomobject]@{ type = 'command'; command = ('"' + $javaFwd + '" ' + $jvm + ' -jar "' + $jarFwd + '" antigravity'); timeout = 10 })
      })
    })
    [System.IO.File]::WriteAllText($agyFile, (($doc | ConvertTo-Json -Depth 12) + [Environment]::NewLine), $utf8NoBom)
    Write-Host ('Updated antigravity hook config: ' + $agyFile)
  }

  # The resident program is a server: start it here and wait until it is ready, so that the first call of a host finds it running.
  # It keeps running until 'java -jar ledger-client-hook.jar stop', a client of another build, or the end of its process (a
  # restart of the PC: the first call after that starts it again). A start that fails stops the installation.
  & $java -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable -jar $jarPath start
  if ($LASTEXITCODE -ne 0) { throw ('The resident hook program could not be started (exit code ' + $LASTEXITCODE + '; see the message above, and resident.log in the state folder under .veridger\resident of your user folder).') }

  function Test-HookClient($client, $eventJson, $expected) {
    # the hook signs with the host key of this PC (created by this first call): the token is ala4.<author>.<tool>... and the author is the second part in unpadded base64url
    $expectedPart = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($expected)).TrimEnd('=').Replace('+', '-').Replace('/', '_')
    $smoke = $eventJson | & $java -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable -jar $jarPath $client
    if ($LASTEXITCODE -ne 0 -or $smoke -notlike ('*"_hostAttestation":"ala4.' + $expectedPart + '.*')) {
      throw ($client + ' smoke test failed: ' + $smoke)
    }
  }
  if ($hosts -contains 'codex') {
    Test-HookClient 'codex' '{"hook_event_name":"PreToolUse","session_id":"install-smoke","tool_name":"mcp__veridger__ledger_ledger_whoami","tool_input":{}}' 'codex:install-smoke'
  }
  if ($hosts -contains 'claude') {
    Test-HookClient 'claude' '{"hook_event_name":"PreToolUse","session_id":"install-smoke","tool_name":"mcp__veridger__ledger_ledger_whoami","tool_input":{}}' 'claude:install-smoke'
  }
  if (($hosts -contains 'antigravity') -or ($hosts -contains 'gemini')) {
    Test-HookClient 'antigravity' '{"conversationId":"install-smoke","toolCall":{"name":"mcp:veridger:ledger_whoami","args":{}}}' 'gemini:install-smoke'
  }
  Write-Host ('install-hook.cmd: verified (' + $jarPath + ').')
  Write-Host 'install-hook.cmd: next, print the host key of this PC for the MCP server name of your host and give it to the owner of the ledger,'
  Write-Host ('  who registers it with host-key-register: "' + $java + '" -jar "' + $jarPath + '" host-key <server>')
  Write-Host 'install-hook.cmd: if you use Codex, open /hooks in Codex to review and trust the updated hook.'
} finally {
  if ($tmp -and (Test-Path -LiteralPath $tmp)) { Remove-Item -Recurse -Force -LiteralPath $tmp }
}
