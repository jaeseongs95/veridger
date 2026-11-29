@echo off
rem deploy\veridger-updater.cmd: least-privilege Windows host updater triggered by Scheduled Task VeridgerUpdater-<name>
rem when ledger-admin-web stages release JARs and writes C:\ProgramData\<name>\etc\update\request.properties.
rem Security model: never trusts SHA256SUMS from the service-writable directory, checks ReparsePoint on every segment
rem (including dangling symlinks/junctions), enforces a monotonic version floor against SYSTEM-owned .installed-version,
rem copies request.properties and staged JARs into a SYSTEM-private temp directory before fetching authoritative
rem SHA256SUMS and its SSH signature over HTTPS-only allowlisted redirects from the pinned repository, verifying the
rem signature with the pinned release key and then every digest, backs up
rem existing JARs, restarts WinSW services, and verifies both /healthz endpoints.
rem Schema updates require a database backup. JAR-only rollback ends when the database migration begins.
setlocal EnableExtensions DisableDelayedExpansion
set "VU_NAME=%~1"
set "VU_MCP_PORT=%~2"
set "VU_ADMIN_PORT=%~3"
set "VU_REPO=%~4"
if "%VU_NAME%"=="" set "VU_NAME=veridger"
if "%VU_MCP_PORT%"=="" set "VU_MCP_PORT=8765"
if "%VU_ADMIN_PORT%"=="" set "VU_ADMIN_PORT=8865"
if "%VU_REPO%"=="" set "VU_REPO=jaeseongs95/veridger"
set "VU_SELF=%~f0"
powershell -NoProfile -ExecutionPolicy Bypass -Command "$s=[System.IO.File]::ReadAllText($env:VU_SELF,[System.Text.Encoding]::UTF8); $m='#'+'__VERIDGER_UPDATER_PS__'; $i=$s.IndexOf($m); & ([scriptblock]::Create($s.Substring($i+$m.Length)))"
exit /b %ERRORLEVEL%
#__VERIDGER_UPDATER_PS__
$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
Add-Type -AssemblyName System.IO.Compression.FileSystem

$name = $env:VU_NAME
$mcpPort = [int]$env:VU_MCP_PORT
$adminPort = [int]$env:VU_ADMIN_PORT
$repo = $env:VU_REPO
if ($name -notmatch '^[a-z][a-z0-9-]{0,22}$' -or $name.EndsWith('-')) { throw 'Invalid instance name' }
if ($mcpPort -lt 1 -or $mcpPort -gt 65535 -or $adminPort -lt 1 -or $adminPort -gt 65535) { throw 'Invalid port' }
if ($repo -notmatch '^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$') { throw 'Invalid pinned repository' }

$homeDir = 'C:\ProgramData\' + $name
$etcDir = Join-Path $homeDir 'etc'
$lib = Join-Path $homeDir 'lib'
$upd = Join-Path $etcDir 'update'
$staged = Join-Path $upd 'staged'
$reqFile = Join-Path $upd 'request.properties'
$statusFile = Join-Path $upd 'status.properties'

function Test-IsReparse($p) {
  $it = Get-Item -LiteralPath $p -Force -ErrorAction SilentlyContinue
  return ($null -ne $it) -and (($it.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0)
}

foreach ($seg in @($homeDir, $lib, $etcDir, $upd, $staged, $reqFile)) {
  if (Test-IsReparse $seg) {
    Write-Error ('Refused reparse point: ' + $seg)
    exit 1
  }
}
if (-not (Test-Path -LiteralPath $reqFile -PathType Leaf)) { exit 0 }

$lockPath = Join-Path $lib '.host-update.lock'
if (Test-IsReparse $lockPath) { throw 'Refused reparse point at the updater lock' }
try {
  $lock = [System.IO.File]::Open($lockPath, 'OpenOrCreate', 'ReadWrite', 'None')
} catch [System.IO.IOException] {
  exit 0
}

function Invoke-HttpsDownload($url, $dest, $maxBytes) {
  $allowed = @('github.com', 'objects.githubusercontent.com', 'release-assets.githubusercontent.com')
  $cur = [Uri]$url
  for ($hop = 0; $hop -le 3; $hop++) {
    if ($cur.Scheme -ne 'https' -or $cur.UserInfo -or ($cur.Port -ne 443 -and -not $cur.IsDefaultPort) -or ($allowed -notcontains $cur.Host.ToLowerInvariant())) {
      throw ('Disallowed download URI: ' + $cur.Host)
    }
    $req = [System.Net.HttpWebRequest]::Create($cur)
    $req.AllowAutoRedirect = $false
    $req.Timeout = 20000
    $req.ReadWriteTimeout = 20000
    $req.UserAgent = 'Veridger-Host-Updater'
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
      try {
        $buf = New-Object byte[] 16384
        $tot = 0L
        while (($n = $inStream.Read($buf, 0, $buf.Length)) -gt 0) {
          $tot += $n
          if ($tot -gt $maxBytes) { throw 'Download exceeds size limit' }
          $outStream.Write($buf, 0, $n)
        }
      } finally {
        $outStream.Dispose()
        $inStream.Dispose()
      }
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

function Get-InstalledVersion($libDir) {
  $vf = Join-Path $libDir '.installed-version'
  if ((Test-Path -LiteralPath $vf -PathType Leaf) -and -not (Test-IsReparse $vf)) {
    $v = (Get-Content -LiteralPath $vf -Raw).Trim()
    if ($v -match '^[0-9]+\.[0-9]+\.[0-9]+$') { return $v }
  }
  foreach ($j in @('ledger-admin-web.jar', 'ledger-cli.jar')) {
    $jp = Join-Path $libDir $j
    if ((Test-Path -LiteralPath $jp -PathType Leaf) -and -not (Test-IsReparse $jp)) {
      try {
        $z = [System.IO.Compression.ZipFile]::OpenRead($jp)
        try {
          $e = $z.GetEntry('META-INF/MANIFEST.MF')
          if ($e) {
            $sr = New-Object System.IO.StreamReader($e.Open())
            try {
              while ($null -ne ($ln = $sr.ReadLine())) {
                if ($ln -match '^Implementation-Version:\s*([0-9]+\.[0-9]+\.[0-9]+)') { return $Matches[1] }
              }
            } finally { $sr.Dispose() }
          }
        } finally { $z.Dispose() }
      } catch {}
    }
  }
  return ''
}

function Write-Status($st, $ver, $detail) {
  foreach ($seg in @($homeDir, $etcDir, $upd, $statusFile)) { if (Test-IsReparse $seg) { return } }
  $clean = ([string]$detail).Replace([string][char]13, ' ').Replace([string][char]10, ' ').Replace('\', '\\')
  $now = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
  $lines = @("state=$st", "targetVersion=$ver", "updatedAt=$now", "detail=$clean")
  $tmpSt = Join-Path $upd ('.status-' + [guid]::NewGuid().ToString('N') + '.tmp')
  if (Test-IsReparse $tmpSt) { return }
  [System.IO.File]::WriteAllLines($tmpSt, $lines, [System.Text.UTF8Encoding]::new($false))
  if (Test-IsReparse $statusFile) { Remove-Item -LiteralPath $tmpSt -Force -ErrorAction SilentlyContinue; return }
  Move-Item -LiteralPath $tmpSt -Destination $statusFile -Force
}

function Remove-SafeFile($p) {
  if (-not (Test-IsReparse $p) -and (Test-Path -LiteralPath $p -PathType Leaf)) {
    Remove-Item -LiteralPath $p -Force -ErrorAction SilentlyContinue
  }
}

$work = Join-Path $lib ('.veridger-upd-' + [guid]::NewGuid().ToString('N'))
$targetVer = ''
try {
  New-Item -ItemType Directory -Force -Path $work | Out-Null
  $acl = New-Object System.Security.AccessControl.DirectorySecurity
  $acl.SetAccessRuleProtection($true, $false)
  $acl.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule((New-Object System.Security.Principal.SecurityIdentifier 'S-1-5-18'), 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow')))
  $acl.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule((New-Object System.Security.Principal.SecurityIdentifier 'S-1-5-32-544'), 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow')))
  Set-Acl -Path $work -AclObject $acl

  if ((Get-Item -LiteralPath $reqFile -Force).Length -gt 65536) { throw 'request.properties exceeds size cap' }
  $reqCopy = Join-Path $work 'request.properties'
  Copy-Item -LiteralPath $reqFile -Destination $reqCopy -Force
  $props = @{}
  foreach ($l in Get-Content -LiteralPath $reqCopy) {
    if ($l -match '^([^#][^=]*)=(.*)$') { $props[$Matches[1].Trim()] = $Matches[2].Trim() }
  }
  $rawVer = [string]$props['targetVersion']
  if ($rawVer -notmatch '^[0-9]+\.[0-9]+\.[0-9]+$') { throw 'Invalid targetVersion' }
  $targetVer = $rawVer

  $recovery = Join-Path $lib '.schema-update-in-progress'
  if (Test-Path -LiteralPath $recovery) {
    Write-Status 'RECOVERY_REQUIRED' $targetVer "Resolve the previous schema update using $recovery before retrying"
    Remove-SafeFile $reqFile
    exit 1
  }

  $installedVer = Get-InstalledVersion $lib
  if ($installedVer -and ([version]$targetVer -le [version]$installedVer)) {
    throw ('targetVersion ' + $targetVer + ' must be newer than installed version ' + $installedVer)
  }

  $sumsFile = Join-Path $work 'SHA256SUMS'
  $sumsUrl = 'https://github.com/' + $repo + '/releases/download/v' + $targetVer + '/SHA256SUMS'
  Invoke-HttpsDownload $sumsUrl $sumsFile 1048576
  $sigFile = Join-Path $work 'SHA256SUMS.sig'
  try { Invoke-HttpsDownload ($sumsUrl + '.sig') $sigFile 16384 } catch { throw ('The release is not signed: SHA256SUMS.sig could not be fetched (' + $_.Exception.Message + ')') }
  # nothing of SHA256SUMS is used before the signature is verified with the pinned release key
  Test-ReleaseSignature $sumsFile $sigFile
  # the signed SHA256SUMS has to be the one of the requested release: signed files of an older release do not do
  $null = Test-ReleaseVersion $sumsFile ('v' + $targetVer)
  $sums = @{}
  foreach ($l in Get-Content -LiteralPath $sumsFile) {
    if ($l -match '^([0-9a-fA-F]{64})\s+\*?([A-Za-z0-9._-]+)$') {
      $k = $Matches[2]
      if ($sums.ContainsKey($k)) { throw ('Duplicate SHA256SUMS entry: ' + $k) }
      $sums[$k] = $Matches[1].ToLowerInvariant()
    }
  }

  $jars = @('ledger-cli.jar', 'ledger-mcp-server.jar', 'ledger-admin-web.jar')
  foreach ($j in $jars) {
    foreach ($seg in @($homeDir, $etcDir, $upd, $staged)) {
      if (Test-IsReparse $seg) { throw ('Refused reparse point: ' + $seg) }
    }
    $sf = Join-Path $staged $j
    if ((Test-IsReparse $sf) -or -not (Test-Path -LiteralPath $sf -PathType Leaf)) { throw ('Missing or symlinked staged jar: ' + $j) }
    if ((Get-Item -LiteralPath $sf -Force).Length -gt 268435456) { throw ('Oversized staged jar: ' + $j) }
    $wf = Join-Path $work $j
    Copy-Item -LiteralPath $sf -Destination $wf -Force
    if (-not $sums.ContainsKey($j)) { throw ('SHA256SUMS missing entry for ' + $j) }
    $actual = (Get-FileHash -LiteralPath $wf -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actual -ne ([string]$props['sha256.' + $j]).ToLowerInvariant() -or $actual -ne $sums[$j]) { throw ('SHA-256 mismatch for ' + $j) }
  }

  $javaFile = Join-Path $lib '.updater-java'
  if (Test-IsReparse $javaFile) { throw 'Refused reparse point at Java configuration' }
  $java = if (Test-Path -LiteralPath $javaFile -PathType Leaf) {
    [System.IO.File]::ReadAllText($javaFile).Trim()
  } else { 'java.exe' }
  $cli = Join-Path $lib 'ledger-cli.jar'
  $plan = & $java -jar $cli host-update plan $lib $work $etcDir
  if ($LASTEXITCODE -ne 0 -or $plan -notin @('JARS_ONLY', 'MIGRATE')) {
    throw 'Schema preflight failed; see the host updater log'
  }
  $stamp = (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ')
  $backup = Join-Path $lib ('backup-' + $stamp + '.' + [guid]::NewGuid().ToString('N').Substring(0, 8))
  New-Item -ItemType Directory -Path $backup | Out-Null
  $svcExe = Join-Path $lib ($name + '.exe')
  $adminExe = Join-Path $lib ($name + '-admin.exe')
  foreach ($j in $jars) {
    $cur = Join-Path $lib $j
    Copy-Item -LiteralPath $cur -Destination (Join-Path $backup $j)
  }
  $schemaStarted = $false
  $replacing = $false
  try {
    foreach ($service in @($name, "$name-admin")) {
      $instanceService = Get-Service -Name $service
      if ($instanceService.Status -ne 'Stopped') {
        Stop-Service -InputObject $instanceService -ErrorAction Stop
        $instanceService.WaitForStatus('Stopped', [TimeSpan]::FromSeconds(60))
      }
    }
    $recoveryCli = Join-Path $backup 'ledger-cli.jar'
    if ($plan -eq 'MIGRATE') {
      & $java -jar $recoveryCli host-update backup $lib $backup
      if ($LASTEXITCODE -ne 0) { throw "Database backup failed; see $backup\backup.log" }
      [System.IO.File]::WriteAllLines($recovery, @("target=$targetVer", "backup=$backup"))
    }
    $replacing = $true
    foreach ($j in $jars) { Copy-Item -LiteralPath (Join-Path $work $j) -Destination (Join-Path $lib $j) -Force }
    if ($plan -eq 'MIGRATE') {
      $schemaStarted = $true
      & $java -jar $recoveryCli host-update migrate $lib $lib $backup
      if ($LASTEXITCODE -ne 0) { throw 'Database migration failed' }
    }
    & $svcExe start | Out-Null
    if ($LASTEXITCODE -ne 0) { throw ('Could not start ' + $name) }
    & $adminExe start | Out-Null
    if ($LASTEXITCODE -ne 0) { throw ('Could not start ' + $name + '-admin') }
    foreach ($port in @($mcpPort, $adminPort)) {
      $ok = $false
      for ($i = 0; $i -lt 30; $i++) {
        try {
          $r = Invoke-WebRequest -UseBasicParsing -TimeoutSec 2 -Uri ('http://127.0.0.1:' + $port + '/healthz')
          if ($r.Content -like '*"status":"UP"*') { $ok = $true; break }
        } catch {}
        Start-Sleep -Seconds 1
      }
      if (-not $ok) { throw ('/healthz on port ' + $port + ' did not return UP within 30s') }
    }
    [System.IO.File]::WriteAllText((Join-Path $lib '.installed-version'), ($targetVer + [Environment]::NewLine), [System.Text.UTF8Encoding]::new($false))
    Remove-SafeFile $recovery
  } catch {
    $err = $_.Exception.Message
    if ($schemaStarted) {
      try { & $svcExe stop /stopwait | Out-Null } catch {}
      try { & $adminExe stop /stopwait | Out-Null } catch {}
      Write-Status 'RECOVERY_REQUIRED' $targetVer "$err. Database backup and logs: $backup"
    } else {
      if ($replacing) {
        try { & $svcExe stop /stopwait | Out-Null } catch {}
        try { & $adminExe stop /stopwait | Out-Null } catch {}
        foreach ($j in $jars) {
          Copy-Item -LiteralPath (Join-Path $backup $j) -Destination (Join-Path $lib $j) -Force
        }
      }
      try { & $svcExe start | Out-Null } catch {}
      try { & $adminExe start | Out-Null } catch {}
      Remove-SafeFile $recovery
      if ($replacing) { Write-Status 'ROLLED_BACK' $targetVer $err }
      else { Write-Status 'FAILED' $targetVer $err }
    }
    Remove-SafeFile $reqFile
    exit 1
  }
  try {
    Write-Status 'SUCCEEDED' $targetVer 'Updated and verified both /healthz endpoints'
    if (-not (Test-IsReparse $upd) -and -not (Test-IsReparse $staged)) {
      foreach ($f in ($jars + @('SHA256SUMS'))) { Remove-SafeFile (Join-Path $staged $f) }
    }
    Remove-SafeFile $reqFile
  } catch {
    Write-Warning ('Update succeeded but could not finalize the queue: ' + $_.Exception.Message)
    Remove-SafeFile $reqFile
  }
} catch {
  Write-Status 'FAILED' $targetVer $_.Exception.Message
  Remove-SafeFile $reqFile
  exit 1
} finally {
  if ([IO.Path]::GetDirectoryName($work) -eq $lib -and -not (Test-IsReparse $work) -and (Test-Path -LiteralPath $work)) {
    Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
  }
  $lock.Dispose()
}
