# SPDX-License-Identifier: AGPL-3.0-or-later
#
# File-only Maven wrapper (Windows PowerShell) for the Veridger JUnit 5 test client adapter.
# Passes Veridger system properties to Maven Surefire/Failsafe without making any network calls itself.
# Every top-level test class states the kind of its tests with @VeridgerKind; without it no manifest is written.
# -Suite names the suite of the files (the framework when it is not given): two manifests of one project need different
# suites. -Variant names the environment of the run when the same tests run in several ones, such as ubuntu and windows.
# The wrapper only passes the settings: the adapter must be on the Maven test class path, for example with the
# veridger-tests profile (pass -Pveridger-tests as an extra argument). It deletes the named files before Maven runs and
# fails when Maven ends without writing them, so a file of an earlier run never passes for this one. A path below a link,
# a UNC or device path and a path with white space at an edge are refused before anything is deleted, as the adapter refuses them.

# Without positional binding, a goal among the extra arguments (exec:java@veridger-discover) goes to Maven and to no parameter.
[CmdletBinding(PositionalBinding = $false)]
param(
    [string]$ManifestOut = "",
    [string]$ResultsOut = "",
    [string]$Framework = "junit5",
    [string]$Suite = "",
    [string]$Variant = "",
    [string]$ProjectRoot = (Get-Location).Path,
    [string]$Maven = "mvn",
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$ExtraArgs = @()
)

$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($ManifestOut) -and [string]::IsNullOrWhiteSpace($ResultsOut)) {
    throw "veridger-maven: at least one of -ManifestOut or -ResultsOut is required"
}

function Test-Link([System.IO.FileSystemInfo]$Item) {
    return [bool](($Item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -and $Item.LinkType)
}

# The absolute path of an output, walked segment by segment: every folder above it must be no link (a symbolic link or a
# junction), so that the file that is deleted is the one that the path names. A '..' steps back only over a folder that was checked.
# The text of the path is judged first: resolving a UNC path may already call the host that it names.
function Resolve-Output([string]$Path) {
    $edge = '[\x00-\x20\x7F-\xA0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000\uFEFF]'
    if ($Path -match "\A$edge|$edge\z") {
        throw "veridger-maven: white space or a control character at an edge of the output path: '$Path'"
    }
    if ($Path -match '\A[\\/](?:[\\/]|\?\?(?:[\\/]|\z))') {
        throw "veridger-maven: the output is a UNC or device path: $Path"
    }
    $full = $Path
    if (-not [System.IO.Path]::IsPathRooted($Path)) {
        $full = [System.IO.Path]::Combine((Get-Location).ProviderPath, $Path)
    }
    $root = [System.IO.Path]::GetPathRoot($full)
    if ($root.EndsWith(':')) {
        throw "veridger-maven: the output path is relative to the current directory of a drive: $Path"
    }
    $current = [System.IO.Path]::GetPathRoot([System.IO.Path]::GetFullPath($root))
    $separators = [char[]]@([System.IO.Path]::DirectorySeparatorChar, [System.IO.Path]::AltDirectorySeparatorChar)
    $segments = $full.Substring($root.Length).Split($separators, [System.StringSplitOptions]::RemoveEmptyEntries)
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
        if ($i -lt $segments.Length - 1 -and $null -ne $folder -and (Test-Link $folder)) {
            throw "veridger-maven: the output path goes through a link: $current"
        }
    }
    return $current
}

# The files of an earlier run. Get-Item also finds a link whose target is gone; a directory in the place of a file is refused.
$earlier = foreach ($output in @($ManifestOut, $ResultsOut)) {
    if ([string]::IsNullOrWhiteSpace($output)) {
        continue
    }
    $item = Get-Item -LiteralPath (Resolve-Output $output) -Force -ErrorAction Ignore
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

$mvnArgs = New-Object System.Collections.Generic.List[string]
$mvnArgs.Add("test")
if (-not [string]::IsNullOrWhiteSpace($ManifestOut)) {
    $mvnArgs.Add("-Dveridger.manifest.out=$ManifestOut")
}
if (-not [string]::IsNullOrWhiteSpace($ResultsOut)) {
    $mvnArgs.Add("-Dveridger.results.out=$ResultsOut")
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

& $Maven @mvnArgs
$rc = $LASTEXITCODE
if ($rc -ne 0) {
    exit $rc
}
if (-not [string]::IsNullOrWhiteSpace($ManifestOut) -and -not (Test-Path -LiteralPath $ManifestOut -PathType Leaf)) {
    [Console]::Error.WriteLine("veridger-maven: expected manifest output was not created: $ManifestOut (the output of the tests names what the adapter refused; without such a message, ensure ledger-test-adapter is on the Maven test classpath, e.g. via -Pveridger-tests)")
    exit 1
}
if (-not [string]::IsNullOrWhiteSpace($ResultsOut) -and -not (Test-Path -LiteralPath $ResultsOut -PathType Leaf)) {
    [Console]::Error.WriteLine("veridger-maven: expected results output was not created: $ResultsOut (the output of the tests names what the adapter refused; without such a message, ensure ledger-test-adapter is on the Maven test classpath, e.g. via -Pveridger-tests)")
    exit 1
}
exit 0
