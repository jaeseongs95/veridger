# SPDX-License-Identifier: AGPL-3.0-or-later
#
# File-only Maven wrapper (Windows PowerShell) for the Veridger JUnit 5 test client adapter.
# Passes Veridger system properties to Maven Surefire/Failsafe without making any network calls itself.

[CmdletBinding()]
param(
    [string]$ManifestOut = "",
    [string]$ResultsOut = "",
    [string]$Framework = "junit5",
    [string]$DefaultKind = "",
    [string]$ProjectRoot = (Get-Location).Path,
    [string]$Maven = "mvn",
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$ExtraArgs = @()
)

$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($ManifestOut) -and [string]::IsNullOrWhiteSpace($ResultsOut)) {
    throw "veridger-maven: at least one of -ManifestOut or -ResultsOut is required"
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
if (-not [string]::IsNullOrWhiteSpace($DefaultKind)) {
    $mvnArgs.Add("-Dveridger.defaultKind=$DefaultKind")
}
$mvnArgs.Add("-Dveridger.tool.name=veridger-maven-adapter")
foreach ($arg in $ExtraArgs) {
    $mvnArgs.Add($arg)
}

& $Maven @mvnArgs
exit $LASTEXITCODE
