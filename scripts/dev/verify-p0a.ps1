#Requires -Version 7.0
[CmdletBinding()]
param([string]$JdkHome = $env:JAVA_HOME)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$projectRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$runId = [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ')
$evidence = Join-Path $projectRoot ".build/evidence/p0a/$runId-$PID"
$wrapper = Join-Path $projectRoot $(if ($IsWindows) { 'mvnw.cmd' } else { 'mvnw' })

function Invoke-RecordedCommand {
    param([string]$Log, [string]$Command, [string[]]$Arguments)

    $logPath = Join-Path $evidence $Log
    Write-Host "$Command $($Arguments -join ' ')"
    & $Command @Arguments 2>&1 | ForEach-Object { $_.ToString() } | Tee-Object -FilePath $logPath
    if ($LASTEXITCODE -ne 0) {
        throw "Command exited with code $LASTEXITCODE. See $logPath"
    }
}

$previousJavaHome = $env:JAVA_HOME
$previousPath = $env:PATH
Push-Location -LiteralPath $projectRoot
try {
    if ($JdkHome) {
        $env:JAVA_HOME = (Resolve-Path -LiteralPath $JdkHome).ProviderPath
        $env:PATH = (Join-Path $env:JAVA_HOME 'bin') + [IO.Path]::PathSeparator + $env:PATH
    }

    New-Item -ItemType Directory -Path $evidence | Out-Null
    Write-Host "P0-A evidence directory is $evidence"
    Invoke-RecordedCommand -Log 'doctor.log' -Command (Get-Command pwsh).Source -Arguments @(
        '-NoProfile', '-File', (Join-Path $PSScriptRoot 'doctor.ps1'), '-RequireBuild'
    )

    if ($IsLinux) {
        Invoke-RecordedCommand -Log 'libc.log' -Command 'ldd' -Arguments @('--version')
    }

    Invoke-RecordedCommand -Log 'maven-version.log' -Command $wrapper -Arguments @('-version')
    $mavenArguments = @('-B', '-ntp', '-Dstyle.color=never')
    Invoke-RecordedCommand -Log 'verify.log' -Command $wrapper -Arguments ($mavenArguments + @('verify'))
    Invoke-RecordedCommand -Log 'effective-pom.log' -Command $wrapper -Arguments ($mavenArguments + @(
        'help:effective-pom', "-Doutput=$(Join-Path $evidence 'effective-pom.xml')"
    ))
    Invoke-RecordedCommand -Log 'dependency-tree.log' -Command $wrapper -Arguments ($mavenArguments + @(
        'org.apache.maven.plugins:maven-dependency-plugin:3.11.0:tree'
    ))
} finally {
    Pop-Location
    $env:JAVA_HOME = $previousJavaHome
    $env:PATH = $previousPath
}
