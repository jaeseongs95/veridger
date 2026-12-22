# SPDX-License-Identifier: AGPL-3.0-or-later
#
# File-only Maven wrapper (Windows PowerShell) for the Veridger JUnit 5 test client adapter.
# Passes Veridger system properties to Maven Surefire/Failsafe without making any network calls itself.
# Every top-level test class states the kind of its tests with @VeridgerKind; without it no manifest is written.
# -Suite names the suite of the files (the framework when it is not given): two manifests of one project need different
# suites. -Variant names the environment of the run when the same tests run in several ones, such as ubuntu and windows.
# The wrapper only passes the settings: the adapter must be on the Maven test class path, for example with the
# veridger-tests profile (pass -Pveridger-tests as an extra argument). It deletes the named files before Maven runs and
# fails when Maven ends without writing them, so a file of an earlier run never passes for this one.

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

# Deletes the file of an earlier run; a directory in its place is refused. A link is removed itself, never followed: Get-Item
# also finds one whose target is gone, and the .NET calls delete a link to a folder as an empty folder, without a prompt and
# without a look at what the folder holds (Remove-Item asks before it deletes a junction to a folder that is not empty).
foreach ($output in @($ManifestOut, $ResultsOut)) {
    if ([string]::IsNullOrWhiteSpace($output)) {
        continue
    }
    $item = Get-Item -LiteralPath $output -Force -ErrorAction Ignore
    if ($null -eq $item) {
        continue
    }
    $isLink = ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -and $item.LinkType
    if ($item.PSIsContainer -and -not $isLink) {
        throw "veridger-maven: the output path is a directory: $output"
    }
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
