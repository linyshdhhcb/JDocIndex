#Requires -Version 5.1
[CmdletBinding()]
param(
    [ValidateRange(1, 65535)]
    [int]$Port = 15432
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$projectRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$composeFile = Join-Path $projectRoot 'compose.yaml'
$passwordDirectory = Join-Path $projectRoot '.local'
$passwordFile = Join-Path $passwordDirectory 'postgres-password'
$docker = (Get-Command docker -CommandType Application -TotalCount 1 -ErrorAction Stop).Source
$compose = $docker
$composePrefix = @('compose')
$hasComposePlugin = & {
    $ErrorActionPreference = 'SilentlyContinue'
    & $docker compose version *> $null
    $LASTEXITCODE -eq 0
}
if (-not $hasComposePlugin) {
    $compose = (Get-Command docker-compose -CommandType Application -TotalCount 1 -ErrorAction Stop).Source
    $composePrefix = @()
}

function Invoke-DocIndexCompose {
    param([string[]]$Arguments, [string]$InputText)

    if ($PSBoundParameters.ContainsKey('InputText')) {
        $InputText | & $compose @composePrefix --project-directory $projectRoot -f $composeFile @Arguments
    } else {
        & $compose @composePrefix --project-directory $projectRoot -f $composeFile @Arguments
    }
    if ($LASTEXITCODE -ne 0) {
        throw "Docker Compose exited with code $LASTEXITCODE while running $($Arguments[0])."
    }
}

$engineType = & $docker version --format '{{.Server.Os}}'
if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace([string]$engineType)) {
    throw 'The selected Docker engine is unavailable.'
}
if ($engineType -ne 'linux') {
    throw 'Select a Linux Docker engine for the pgvector image.'
}

New-Item -ItemType Directory -Path $passwordDirectory -Force | Out-Null
if (-not (Test-Path -LiteralPath $passwordFile -PathType Leaf)) {
    $temporary = Join-Path $passwordDirectory ('pg-password-' + [Guid]::NewGuid().ToString('N'))
    try {
        $passwordBytes = New-Object byte[] 24
        $random = [Security.Cryptography.RandomNumberGenerator]::Create()
        try {
            $random.GetBytes($passwordBytes)
        } finally {
            $random.Dispose()
        }
        $password = [BitConverter]::ToString($passwordBytes).Replace('-', '')
        [IO.File]::WriteAllText($temporary, $password)
        try {
            [IO.File]::Move($temporary, $passwordFile)
        } catch [IO.IOException] {
            if (-not (Test-Path -LiteralPath $passwordFile -PathType Leaf)) {
                throw
            }
        }
    } finally {
        [IO.File]::Delete($temporary)
    }
}
if ([string]::IsNullOrWhiteSpace([IO.File]::ReadAllText($passwordFile))) {
    throw 'The existing PostgreSQL password file is empty.'
}

$previousPort = $env:DOCINDEX_POSTGRES_PORT
try {
    $env:DOCINDEX_POSTGRES_PORT = $Port.ToString()
    Invoke-DocIndexCompose @('config', '--quiet')
    Invoke-DocIndexCompose @('up', '-d', '--wait', '--wait-timeout', '90', 'postgres')

    $sql = @'
SELECT current_setting('server_version_num') || '|' ||
       (SELECT extversion FROM pg_extension WHERE extname = 'vector') || '|' ||
       (SELECT label
        FROM (VALUES ('near', '[1,0]'::vector), ('far', '[0,1]'::vector)) AS items(label, embedding)
        ORDER BY embedding <=> '[1,0]'::vector LIMIT 1);
'@
    $authenticatedPsql = 'PGPASSWORD=$(cat /run/secrets/postgres_password) exec psql -h 127.0.0.1 -X -At -v ON_ERROR_STOP=1 -U docindex -d docindex'
    $result = Invoke-DocIndexCompose @('exec', '-T', 'postgres', 'sh', '-ec', $authenticatedPsql) -InputText $sql
    if ($result -notmatch '^17[0-9]{4}\|0\.8\.7\|near$') {
        throw "Unexpected PostgreSQL/pgvector verification result: $result"
    }

    Write-Output "Verified PostgreSQL 17 and pgvector 0.8.7. JDBC URL jdbc:postgresql://127.0.0.1:$Port/docindex"
    Write-Output "User docindex. Password file $passwordFile"
} finally {
    $env:DOCINDEX_POSTGRES_PORT = $previousPort
}
