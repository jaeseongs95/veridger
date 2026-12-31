# SPDX-License-Identifier: AGPL-3.0-or-later
#
# File-only Maven wrapper (Windows PowerShell) for the Veridger JUnit 5 test client adapter.
# Passes Veridger system properties to Maven Surefire/Failsafe without making any network calls itself.
# Every top-level test class states the kind of its tests with @VeridgerKind; without it no manifest is written.
# -Suite names the suite of the files (the framework when it is not given): two manifests of one project need different
# suites. -Variant names the environment of the run when the same tests run in several ones, such as ubuntu and windows.
# The wrapper only passes the settings: the adapter must be on the Maven test class path, for example with the
# veridger-tests profile (pass -Pveridger-tests as an extra argument). It deletes the named files before Maven runs, lets
# Maven write files of names of this run beside them and moves those to the named paths, and fails when Maven ends without
# writing them, so a file of an earlier or another run never passes for this one. A path that the adapter
# refuses is refused here before anything is deleted: one below a link or a file, a UNC or device path, one with white space at
# an edge, a character that changes the direction of text, the name of a device or a colon that names no drive.

# Without positional binding, a goal among the extra arguments (exec:java@veridger-discover) goes to Maven and to no parameter.
[CmdletBinding(PositionalBinding = $false)]
param(
    [string]$ManifestOut = "",
    [string]$ResultsOut = "",
    [string]$Framework = "junit5",
    [string]$Suite = "",
    [string]$Variant = "",
    [string]$ProjectRoot = (Get-Location -PSProvider FileSystem).ProviderPath,
    [string]$Maven = "mvn",
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$ExtraArgs = @()
)

$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($ManifestOut) -and [string]::IsNullOrWhiteSpace($ResultsOut)) {
    throw "veridger-maven: at least one of -ManifestOut or -ResultsOut is required"
}

# Every reparse point is a link here, as for the adapter, which refuses each one below the path: PowerShell names a LinkType only for
# some of them (a symbolic link, a junction).
function Test-Link([System.IO.FileSystemInfo]$Item) {
    return [bool]($Item.Attributes -band [System.IO.FileAttributes]::ReparsePoint)
}

# Refuses the text of a path as the adapter does (givenPaths in adapters/contract/manifest-vectors.json).
function Assert-OutputText([string]$Path) {
    $edge = '[\x00-\x20\x7F-\xA0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000\uFEFF]'
    if ($Path -match "\A$edge|$edge\z") {
        throw "veridger-maven: white space or a control character at an edge of the output path: '$Path'"
    }
    if ($Path -match '[\u061C\u200E\u200F\u202A-\u202E\u2066-\u2069]') {
        throw "veridger-maven: a character that changes the direction of text in the output path: $Path"
    }
    if ($Path -match '\A[\\/](?:[\\/]|\?\?(?:[\\/]|\z))') {
        throw "veridger-maven: the output is a UNC or device path: $Path"
    }
    if (($Path -creplace '\A[A-Za-z]:(?=[\\/])', '').Contains(':')) {
        throw "veridger-maven: a colon that names no drive, or a path relative to one, in the output path: $Path"
    }
    # Windows leaves out what follows a dot and the spaces before it
    $device = '(?:\A|[\\/])(?:CON|PRN|AUX|NUL|CONIN\$|CONOUT\$|CLOCK\$|(?:COM|LPT)[0-9\u00B9\u00B2\u00B3]) *(?:[.\\/]|\z)'
    if ([regex]::IsMatch($Path, $device, 'IgnoreCase, CultureInvariant')) {
        throw "veridger-maven: the name of a device in the output path: $Path"
    }
}

# The absolute path of an output, walked segment by segment: every folder above it must be a folder and no link (a symbolic link or
# a junction), so that the file that is deleted is the one that the path names. A '..' steps back only over a folder that was
# checked, and what a separator follows is a folder too. What the path leaves out, the folder or the drive, is the one of the
# location of PowerShell, in which Maven starts; the current folder of the process, which .NET would take, may be on another
# drive. The text of the path is judged first: resolving a UNC path may already call the host that it names.
function Resolve-Output([string]$Path) {
    Assert-OutputText $Path
    $here = (Get-Location -PSProvider FileSystem).ProviderPath
    $full = $Path
    if (-not [System.IO.Path]::IsPathRooted($Path)) {
        $full = [System.IO.Path]::Combine($here, $Path)
    }
    $root = [System.IO.Path]::GetPathRoot($full)
    if ($root.Trim('\', '/')) {
        $current = [System.IO.Path]::GetFullPath($root)
    } else {
        $current = [System.IO.Path]::GetPathRoot($here)
    }
    $separators = [char[]]@([System.IO.Path]::DirectorySeparatorChar, [System.IO.Path]::AltDirectorySeparatorChar)
    $segments = $full.Substring($root.Length).Split($separators, [System.StringSplitOptions]::RemoveEmptyEntries)
    $folders = $segments.Length - 1
    if ($full.EndsWith('/') -or $full.EndsWith([System.IO.Path]::DirectorySeparatorChar)) {
        $folders = $segments.Length
    }
    for ($i = 0; $i -lt $segments.Length; $i++) {
        if ($segments[$i] -eq '.') {
            continue
        }
        if ($segments[$i] -eq '..') {
            $parent = [System.IO.Path]::GetDirectoryName($current)
            if ($parent) {
                $current = $parent
            }
            continue
        }
        $current = [System.IO.Path]::Combine($current, $segments[$i])
        $folder = Get-Item -LiteralPath $current -Force -ErrorAction Ignore
        if ($i -lt $folders -and $null -ne $folder) {
            if (Test-Link $folder) {
                throw "veridger-maven: the output path goes through a link: $current"
            }
            if (-not $folder.PSIsContainer) {
                throw "veridger-maven: the output path goes through a file: $current"
            }
        }
    }
    return $current
}

# From here on an output is the one file that its path names now, for the deletion, for Maven and for the last look.
if (-not [string]::IsNullOrWhiteSpace($ManifestOut)) {
    $ManifestOut = Resolve-Output $ManifestOut
}
if (-not [string]::IsNullOrWhiteSpace($ResultsOut)) {
    $ResultsOut = Resolve-Output $ResultsOut
}

# The files of an earlier run. Get-Item also finds a link whose target is gone; a directory in the place of a file is refused.
$earlier = foreach ($output in @($ManifestOut, $ResultsOut)) {
    if ([string]::IsNullOrWhiteSpace($output)) {
        continue
    }
    $item = Get-Item -LiteralPath $output -Force -ErrorAction Ignore
    if ($null -eq $item) {
        continue
    }
    if ($item.PSIsContainer -and -not (Test-Link $item)) {
        throw "veridger-maven: the output path is a directory: $output"
    }
    $item
}
# They are deleted once both paths are good. A link is removed itself, never followed: the .NET calls delete a link to a folder
# as an empty folder, without a prompt and without a look at what the folder holds (Remove-Item asks before it deletes a junction
# to a folder that is not empty).
foreach ($item in $earlier) {
    $itemPath = $item.FullName.TrimEnd('\', '/')
    if ($item.PSIsContainer) {
        [System.IO.Directory]::Delete($itemPath, $false)
    } else {
        [System.IO.File]::Delete($itemPath)
    }
}

# Maven writes to names that are of this run alone, so that a file which another run puts at a named path never passes for the
# one of this run.
$runId = "$PID-$([System.Guid]::NewGuid().ToString('N'))"
function New-RunName([string]$Path, [string]$Kind) {
    if ([string]::IsNullOrWhiteSpace($Path)) {
        return ""
    }
    $own = "$Path.run-$runId-$Kind"
    if ($null -ne (Get-Item -LiteralPath $own -Force -ErrorAction Ignore)) {
        throw "veridger-maven: the file of this run exists already: $own"
    }
    return $own
}
$manifestRun = New-RunName $ManifestOut "manifest"
$resultsRun = New-RunName $ResultsOut "results"

# Deletes what stands at a path itself: a link is never followed.
function Remove-Entry([string]$Path) {
    $item = Get-Item -LiteralPath $Path -Force -ErrorAction Ignore
    if ($null -eq $item) {
        return
    }
    if ($item.PSIsContainer) {
        [System.IO.Directory]::Delete($item.FullName.TrimEnd('\', '/'), $false)
    } else {
        [System.IO.File]::Delete($item.FullName)
    }
}

# The run passes only with files of its own, which are moved to the named paths also when tests failed: a link in the place of
# one stands for a file somewhere else.
function Assert-Written([string]$Kind, [string]$Path, [string]$Own) {
    if ([string]::IsNullOrWhiteSpace($Path)) {
        return $true
    }
    $item = Get-Item -LiteralPath $Own -Force -ErrorAction Ignore
    if ($null -ne $item -and (Test-Link $item)) {
        [Console]::Error.WriteLine("veridger-maven: expected $Kind output is a link, not a file: $Path")
        return $false
    }
    if (-not (Test-Path -LiteralPath $Own -PathType Leaf)) {
        [Console]::Error.WriteLine("veridger-maven: expected $Kind output was not created: $Path (the output of the tests names what the adapter refused; without such a message, ensure ledger-test-adapter is on the Maven test classpath, e.g. via -Pveridger-tests)")
        return $false
    }
    $there = Get-Item -LiteralPath $Path -Force -ErrorAction Ignore
    if ($null -ne $there -and (Test-Link $there)) {
        Remove-Entry $Path
        $there = $null
    }
    if ($null -eq $there) {
        [System.IO.File]::Move($Own, $Path)
    } else {
        # replaces the file in one step, also in Windows PowerShell, whose Move takes no existing target
        [System.IO.File]::Replace($Own, $Path, [NullString]::Value)
    }
    return $true
}

$mvnArgs = New-Object System.Collections.Generic.List[string]
$mvnArgs.Add("test")
if (-not [string]::IsNullOrWhiteSpace($ManifestOut)) {
    $mvnArgs.Add("-Dveridger.manifest.out=$manifestRun")
}
if (-not [string]::IsNullOrWhiteSpace($ResultsOut)) {
    $mvnArgs.Add("-Dveridger.results.out=$resultsRun")
}
$mvnArgs.Add("-Dveridger.project.root=$ProjectRoot")
$mvnArgs.Add("-Dveridger.framework=$Framework")
if (-not [string]::IsNullOrWhiteSpace($Suite)) {
    $mvnArgs.Add("-Dveridger.suite=$Suite")
}
if (-not [string]::IsNullOrWhiteSpace($Variant)) {
    $mvnArgs.Add("-Dveridger.variant=$Variant")
}
$mvnArgs.Add("-Dveridger.tool.name=veridger-maven-adapter")
foreach ($arg in $ExtraArgs) {
    $mvnArgs.Add($arg)
}

try {
    & $Maven @mvnArgs
    $rc = $LASTEXITCODE
    $manifestWritten = Assert-Written "manifest" $ManifestOut $manifestRun
    $resultsWritten = Assert-Written "results" $ResultsOut $resultsRun
} finally {
    # what is left of the names of this run, such as the lock files of the adapter, which no run uses again
    foreach ($own in @($manifestRun, $resultsRun)) {
        if ($own) {
            Remove-Entry $own
            Remove-Entry "$own.lock"
        }
    }
}
if ($rc -ne 0) {
    exit $rc
}
if (-not ($manifestWritten -and $resultsWritten)) {
    exit 1
}
exit 0
