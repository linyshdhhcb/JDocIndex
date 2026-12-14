#Requires -Version 7.0
[CmdletBinding()]
param(
    [string]$JdkHome,
    [switch]$RequireBuild
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)

function Get-ApplicationPath([string]$Name) {
    (Get-Command $Name -CommandType Application -ErrorAction SilentlyContinue |
        Select-Object -First 1).Source
}

function Write-ToolVersion([string]$Name, [string]$Path, [string]$VersionArgument) {
    if (-not $Path -or -not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        Write-Host "$Name missing"
        return
    }

    $output = & $Path $VersionArgument 2>&1
    $commandExit = $LASTEXITCODE
    $firstLine = [string]($output | Select-Object -First 1)
    Write-Host "$Name $firstLine [$Path]"
    if ($commandExit -eq 0) {
        return $firstLine
    }
    Write-Host "$Name exited with code $commandExit"
}

$pathJava = Get-ApplicationPath 'java'
if (-not $JdkHome) {
    $JdkHome = $env:JAVA_HOME
}

if ($JdkHome) {
    $extension = if ($IsWindows) { '.exe' } else { '' }
    $java = Join-Path $JdkHome "bin/java$extension"
    $javac = Join-Path $JdkHome "bin/javac$extension"
    if ($pathJava -and $pathJava -ne $java) {
        Write-Host "Java on PATH differs [$pathJava]"
    }
} else {
    $java = $pathJava
    $javac = Get-ApplicationPath 'javac'
}

$javaVersion = Write-ToolVersion 'Runtime' $java '--version'
$javacVersion = Write-ToolVersion 'Compiler' $javac '-version'
$java25 = $javaVersion -match '^(?:openjdk|java) 25(?:[. +_-]|$)' -and
    $javacVersion -match '^javac 25(?:[. +_-]|$)'

$null = Write-ToolVersion 'System Maven' (Get-ApplicationPath 'mvn') '-version'
$wrapperProperties = Join-Path $projectRoot '.mvn/wrapper/maven-wrapper.properties'
$wrapperReady = (Test-Path -LiteralPath (Join-Path $projectRoot 'mvnw') -PathType Leaf) -and
    (Test-Path -LiteralPath (Join-Path $projectRoot 'mvnw.cmd') -PathType Leaf) -and
    (Test-Path -LiteralPath $wrapperProperties -PathType Leaf) -and
    ((Get-Content -LiteralPath $wrapperProperties -Raw) -match '(?m)^\s*distributionUrl\s*=\s*\S*/apache-maven-3\.10\.3-bin\.(?:zip|tar\.gz)\s*$')
$pomReady = Test-Path -LiteralPath (Join-Path $projectRoot 'pom.xml') -PathType Leaf

Write-Host "Selected Java 25 runtime and compiler: $java25"
Write-Host "Maven Wrapper 3.10.3 files: $wrapperReady"
Write-Host "Root pom.xml: $pomReady"
Write-Host 'Scope covers local executable versions and build files.'

if ($RequireBuild -and -not ($java25 -and $wrapperReady -and $pomReady)) {
    exit 1
}
