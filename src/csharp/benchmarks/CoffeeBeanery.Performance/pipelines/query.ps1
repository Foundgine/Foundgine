$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$BenchmarkRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$RepoRoot = (Resolve-Path (Join-Path $BenchmarkRoot "../../../../")).Path

$ComposeFile = Join-Path $BenchmarkRoot "compose/postgres.yml"
# The query pipeline owns its Docker project. Never reuse the compose project's
# default name/network/volume because another benchmark process (or a stale
# process from a previous run) could otherwise share PostgreSQL state.
$RunId = "{0}-{1}" -f $PID, ([Guid]::NewGuid().ToString("N").Substring(0, 8))
$ProjectName = "coffeebeanery-query-$RunId"
$Network = "${ProjectName}_default"
$Volume = "${ProjectName}_query-postgres-data"

$DbImage = "coffeebeanery-query-database:$RunId"
$HcImage = "coffeebeanery-query-hotchocolate:$RunId"
$FgImage = "coffeebeanery-query-foundgine:$RunId"

# ONE Keycloak serves all three APIs for the whole run (tokens are fetched once and cached by the loader, so it is idle while
# measuring). It lives on its own network so the per-target `docker compose down -v` resets never touch it. KC_HOSTNAME pins the
# issuer to http://keycloak:8080/realms/coffeebeanery, so the token the host loader gets via 127.0.0.1:$KcPort is accepted by the APIs
# that reach Keycloak as keycloak:8080.
$KcPort = if ($env:COFFEEBEANERY_KEYCLOAK_PORT) { [int]$env:COFFEEBEANERY_KEYCLOAK_PORT } else { 8081 }
$KcContainer = "${ProjectName}-keycloak"
$KcNetwork = "${ProjectName}_keycloak"
$KcRealmFile = Join-Path $RepoRoot "tools/foundgine-perf/keycloak/coffeebeanery-realm.json"

$DbContainer = "${ProjectName}-database"
$HcContainer = "${ProjectName}-hotchocolate"
$FgColdContainer = "${ProjectName}-foundgine-cold"
$FgWarmContainer = "${ProjectName}-foundgine-warm"

# Opt-in repeated-query cache workload: BENCHMARK_OPERATIONS=QueryRepeatedPool (see README "Repeated-query cache workload").
# Hot Chocolate has no 'where' filter, so pool-only runs measure Foundgine cold vs warm only and write to separate report folders.
$PoolOnly = ($env:BENCHMARK_OPERATIONS -eq "QueryRepeatedPool")
$ReportRoot = Join-Path $BenchmarkRoot "reports/query"
New-Item -ItemType Directory -Force -Path $ReportRoot | Out-Null

$ConnectionString = "Host=postgres;Port=5432;Database=foundgine_benchmark;Username=benchmark;Password=benchmark"

function Invoke-Checked {
    param(
        [Parameter(Mandatory=$true)][string]$File,
        [Parameter(Mandatory=$false)][string[]]$Arguments = @()
    )

    & $File @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "Command failed with exit code $LASTEXITCODE`: $File $($Arguments -join ' ')"
    }
}

function Wait-Http {
    param(
        [Parameter(Mandatory=$true)][string]$Url,
        [int]$TimeoutSeconds = 120
    )

    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)

    while ((Get-Date) -lt $deadline) {
        try {
            $response = Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 3
            if ($response.StatusCode -ge 200 -and $response.StatusCode -lt 300) {
                return
            }
        } catch {
            # API is still starting.
        }

        Start-Sleep -Seconds 1
    }

    throw "API did not become ready within $TimeoutSeconds seconds: $Url"
}

function Stop-ContainerIfExists {
    param([string]$Name)

    $exists = docker ps -a --format "{{.Names}}" | Where-Object { $_ -eq $Name }
    if ($exists) {
        docker rm -f $Name | Out-Null
    }
}

function Start-Keycloak {
    if (-not (Test-Path $KcRealmFile)) { throw "Keycloak realm file not found: $KcRealmFile" }

    Write-Host "`nStarting Keycloak (shared by all three APIs)..."
    & docker network create $KcNetwork 2>$null | Out-Null
    Stop-ContainerIfExists $KcContainer

    Invoke-Checked docker @(
        "run", "-d",
        "--name", $KcContainer,
        "--network", $KcNetwork,
        "--network-alias", "keycloak",
        "--memory", "1g",
        "-p", "${KcPort}:8080",
        "-e", "KC_BOOTSTRAP_ADMIN_USERNAME=admin",
        "-e", "KC_BOOTSTRAP_ADMIN_PASSWORD=admin",
        "-e", "KC_HOSTNAME=http://keycloak:8080",
        "-e", "KC_HOSTNAME_BACKCHANNEL_DYNAMIC=true",
        "-e", "KC_HEALTH_ENABLED=true",
        "-v", "${KcRealmFile}:/opt/keycloak/data/import/coffeebeanery-realm.json:ro",
        "quay.io/keycloak/keycloak:26.4.0",
        "start-dev", "--import-realm"
    )

    # The realm endpoint only answers once the realm import has finished.
    Wait-Http "http://127.0.0.1:$KcPort/realms/coffeebeanery" 180
    Write-Host "Keycloak is ready."
}

function Build-Images {
    Write-Host "Building benchmark images..."

    Invoke-Checked docker @(
        "build",
        "-f", "src/csharp/benchmarks/CoffeeBeanery.Performance/CoffeeBeanery.Database/Dockerfile",
        "-t", $DbImage,
        "."
    )

    Invoke-Checked docker @(
        "build",
        "-f", "src/csharp/benchmarks/CoffeeBeanery.Performance/HotChocolate.CoffeeBeanery.BenchmarkApi/Dockerfile",
        "-t", $HcImage,
        "."
    )

    Invoke-Checked docker @(
        "build",
        "-f", "src/csharp/benchmarks/CoffeeBeanery.Performance/Foundgine.CoffeeBeanery.BenchmarkApi/Dockerfile",
        "-t", $FgImage,
        "."
    )
}

function Reset-Database {
    Write-Host "`nResetting disposable PostgreSQL database..."

    # Every benchmark target gets a completely fresh PostgreSQL instance and
    # volume. This prevents data, WAL, PostgreSQL statistics and the database
    # page cache from one target influencing the next target.
    #
    # PowerShell can surface Docker's harmless "network ... Removing" stderr as
    # a NativeCommandError even when docker compose exits successfully. Suppress Docker native stderr so routine stopping/removal messages cannot be
    # converted into PowerShell NativeCommandError records.
    # Compose owns the disposable database lifecycle. `down -v` removes the
    # project containers, network and named volumes. The explicit volume rm is
    # intentionally best-effort because `down -v` may already have removed it.
    & cmd.exe /d /c "docker compose -p $ProjectName -f `"$ComposeFile`" down -v --remove-orphans >nul 2>&1" | Out-Null
    & docker volume rm -f $Volume 2>$null | Out-Null

    Invoke-Checked docker @("compose", "-p", $ProjectName, "-f", $ComposeFile, "up", "-d", "--wait", "postgres")

    Write-Host "Running database migration and fixture seeding..."
    Stop-ContainerIfExists $DbContainer

    Invoke-Checked docker @(
        "run", "--rm",
        "--name", $DbContainer,
        "--network", $Network,
        "-e", "BankingConnectionString=$ConnectionString",
        "-e", "COFFEEBEANERY_CONNECTION=$ConnectionString",
        "-e", "ConnectionStrings__BankingConnectionString=$ConnectionString",
        "-e", "COFFEEBEANERY_CUSTOMERS=1000",
        "-e", "COFFEEBEANERY_RELATIONSHIPS_PER_CUSTOMER=4",
        "-e", "COFFEEBEANERY_CONTRACTS_PER_RELATIONSHIP=3",
        "-e", "COFFEEBEANERY_TRANSACTIONS_PER_CONTRACT=4",
        $DbImage
    )

    Write-Host "Database initialization completed successfully."
}


function Start-Api {
    param(
        [string]$ContainerName,
        [string]$Image,
        [int]$Port
    )

    Stop-ContainerIfExists $ContainerName

    Write-Host "Starting $ContainerName..."
    Invoke-Checked docker @(
        "run", "-d",
        "--name", $ContainerName,
        "--network", $Network,
        "-p", "${Port}:4300",
        "-e", "ConnectionStrings__BankingConnectionString=$ConnectionString",
        "-e", "BankingConnectionString=$ConnectionString",
        "-e", "ASPNETCORE_URLS=http://+:4300",
        "-e", "ASPNETCORE_ENVIRONMENT=Production",
        "-e", "Keycloak__Authority=http://keycloak:8080/realms/coffeebeanery",
        "-e", "Keycloak__Audience=coffeebeanery-api",
        "-e", "Keycloak__RequireHttpsMetadata=false",
        $Image
    )

    # The API sits on the disposable database network; also attach it to the Keycloak network so keycloak:8080 resolves.
    Invoke-Checked docker @("network", "connect", $KcNetwork, $ContainerName)

    Wait-Http "http://localhost:$Port/health" 120
    Write-Host "$ContainerName is ready."
}

function Run-LoadTest {
    param(
        [string]$Name,
        [string]$Url,
        [string]$Directory
    )

    $reportDirectory = Join-Path $ReportRoot $Directory
    New-Item -ItemType Directory -Force -Path $reportDirectory | Out-Null

    Write-Host "`nRunning benchmark: $Name"

    $env:BENCHMARK_TARGET_NAME = $Name
    $env:BENCHMARK_TARGET_URL = $Url
    $env:BENCHMARK_WARMUP_SECONDS = "3"
    $env:BENCHMARK_DURATION_SECONDS = "10"
    $env:BENCHMARK_REQUEST_TIMEOUT_SECONDS = "5"
    $env:BENCHMARK_READINESS_TIMEOUT_SECONDS = "120"
    $env:BENCHMARK_RESET_TIMEOUT_SECONDS = "30"
    $env:BENCHMARK_CONCURRENCY = "1,8,16,32,64"
    if (-not $env:BENCHMARK_BATCH_SIZES) {
        $env:BENCHMARK_BATCH_SIZES = "1,10,50"
    }
    $env:BENCHMARK_DOCKER_CONTAINER = switch ($Name) {
        "Hot Chocolate + EF Core" { $HcContainer; break }
        "Foundgine - no cache" { $FgColdContainer; break }
        "Foundgine - provider-plan cache" { $FgWarmContainer; break }
        default { $null }
    }
    $env:BENCHMARK_REPORT_DIRECTORY = $reportDirectory
    $env:BENCHMARK_KEYCLOAK_TOKEN_URL = "http://127.0.0.1:$KcPort/realms/coffeebeanery/protocol/openid-connect/token"
    $env:BENCHMARK_KEYCLOAK_CLIENT_ID = "coffeebeanery-bench"
    $env:BENCHMARK_KEYCLOAK_USERNAME = "bench"
    $env:BENCHMARK_KEYCLOAK_PASSWORD = "dev-password"

    Invoke-Checked dotnet @(
        "run",
        "--project",
        (Join-Path $BenchmarkRoot "CoffeeBeanery.LoadTest/CoffeeBeanery.LoadTest.csproj"),
        "--configuration",
        "Release",
        "--no-launch-profile"
    )

    Remove-Item Env:BENCHMARK_TARGET_NAME -ErrorAction SilentlyContinue
    Remove-Item Env:BENCHMARK_TARGET_URL -ErrorAction SilentlyContinue
    Remove-Item Env:BENCHMARK_KEYCLOAK_TOKEN_URL -ErrorAction SilentlyContinue
    Remove-Item Env:BENCHMARK_KEYCLOAK_CLIENT_ID -ErrorAction SilentlyContinue
    Remove-Item Env:BENCHMARK_KEYCLOAK_USERNAME -ErrorAction SilentlyContinue
    Remove-Item Env:BENCHMARK_KEYCLOAK_PASSWORD -ErrorAction SilentlyContinue
}

function Stop-Api {
    param([string]$ContainerName)

    Write-Host "Stopping $ContainerName..."
    docker rm -f $ContainerName 2>$null | Out-Null
}

try {
    Set-Location $RepoRoot

    Build-Images
    Start-Keycloak

    # Exactly one API and one freshly-created PostgreSQL volume are alive
    # during each measurement.
    if (-not $PoolOnly) {
        Reset-Database
        Start-Api $HcContainer $HcImage 4300
        try {
            Run-LoadTest "Hot Chocolate + EF Core" "http://localhost:4300/graphql" "hotchocolate"
        }
        finally {
            Stop-Api $HcContainer
        }
    }

    Reset-Database
    Start-Api $FgColdContainer $FgImage 4301
    try {
        Run-LoadTest "Foundgine - no cache" "http://localhost:4301/graphql/cold" $(if ($PoolOnly) { "foundgine-cold-pool" } else { "foundgine-cold" })
    }
    finally {
        Stop-Api $FgColdContainer
    }

    Reset-Database
    Start-Api $FgWarmContainer $FgImage 4302
    try {
        Run-LoadTest "Foundgine - provider-plan cache" "http://localhost:4302/graphql/warm" $(if ($PoolOnly) { "foundgine-warm-pool" } else { "foundgine-warm" })
    }
    finally {
        Stop-Api $FgWarmContainer
    }

    Write-Host "`nQuery benchmark completed."
    Write-Host "Reports: $ReportRoot"
}
finally {
    Stop-ContainerIfExists $HcContainer
    Stop-ContainerIfExists $FgColdContainer
    Stop-ContainerIfExists $FgWarmContainer
    Stop-ContainerIfExists $DbContainer
    Stop-ContainerIfExists $KcContainer
    & docker network rm $KcNetwork 2>$null | Out-Null

    # Always destroy the PostgreSQL volume as well. The next target/run must
    # never inherit database state from a previous benchmark case.
    & cmd.exe /d /c "docker compose -p $ProjectName -f `"$ComposeFile`" down -v --remove-orphans >nul 2>&1" | Out-Null
    & docker volume rm -f $Volume 2>$null | Out-Null
}