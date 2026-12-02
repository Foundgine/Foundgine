<#
.SYNOPSIS
  Local scale-out experiment for the Foundgine result cache: N identical API replicas behind a load balancer,
  with the result cache either process-local ("local") or shared through Redis ("shared").

.DESCRIPTION
  Does everything end to end on one machine with Docker Desktop:
    1. builds the database/seeder image, the Foundgine benchmark API image and the load generator
    2. starts PostgreSQL (seeded once), Redis, N API replicas and an nginx load balancer
    3. for every replica count and cache mode, runs the load generator once per concurrency level
       (cache cleared at the start of each run by the load generator)
    4. samples Docker CPU and memory of ALL replicas on the host while each run is in progress
    5. writes per-run reports plus scale-summary.csv and scale-summary.md, then removes everything

  What it measures: how throughput, latency, cache hit rate and resource use change as replicas are added,
  and whether "shared" (one Redis cache for all replicas) beats "local" (each replica has its own copy).

  Honest limits (also written into the summary):
    - Everything shares one machine: the load generator, the load balancer, PostgreSQL, Redis and all replicas
      compete for the same CPU. Use -ReplicaCpus so each replica has an equal, fixed share, and treat the
      numbers as relative (local vs shared, 1 vs N replicas), not as absolute capacity.
    - This is NOT Kubernetes/KEDA autoscaling. Replica counts are fixed per run.
    - Redis runs in BOTH modes (the API uses it to aggregate cache statistics across replicas);
      only the location of cached result rows differs between the modes.
    - The workload is read-only (repeated-query pool), so the database is seeded once for the whole run.

.EXAMPLE
  .\run-scale-test.ps1 -Quick
  .\run-scale-test.ps1
  .\run-scale-test.ps1 -Replicas 1,2,4,8 -Concurrency 32,128 -DurationSeconds 20 -ReplicaCpus 1
  .\run-scale-test.ps1 -Replicas 1,4 -Concurrency 8,32 -BatchSizes 1,10,50,100,500 -RequestTimeoutSeconds 60
  .\run-scale-test.ps1 -NoPrefetch           # same run without the speculative cache read
  .\run-scale-test.ps1 -SkipBuild            # reuse images and load generator from a previous run
  .\run-scale-test.ps1 -KeepRunning          # leave the last stack up for inspection (clean up yourself)
#>
[CmdletBinding()]
param(
    [int[]]$Replicas = @(1, 2, 4),
    [ValidateSet('local', 'shared', 'warm', 'cold')]
    [string[]]$Modes = @('local', 'shared'),
    [int[]]$Concurrency = @(16, 64),
    [int]$DurationSeconds = 15,
    [int]$WarmupSeconds = 3,
    [string]$Operations = 'QueryRepeatedPool',
    [int]$PoolSize = 500,
    [string]$ZipfS = '1.0',
    [int]$PoolSeed = 20261202,
    [int]$Customers = 1000,            # must not exceed the seeded customer count (1000 below)
    # Logical queries per HTTP request, e.g. -BatchSizes 1,10,50,100,500. Each size is measured as its own run.
    [string[]]$BatchSizes = @('1'),
    [int]$RequestTimeoutSeconds = 10,  # raise it (e.g. 60) for large batches at high concurrency
    [switch]$NoPrefetch,               # read the cache only after authorization (for an A/B comparison)
    [string]$ReplicaCpus = '1',        # CPU limit per API replica (equal for every replica)
    [string]$ReplicaMemory = '1g',
    [int]$ResultCacheTtlSeconds = 30,
    [int]$LbPort = 18080,
    [switch]$SkipBuild,
    [switch]$KeepRunning,
    [switch]$Quick
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
# "1,10,50" arrives as one string with powershell -File and as three values from a prompt; accept both.
$BatchList = @(($BatchSizes -join ',') -split '[,\s]+' | Where-Object { $_ } | ForEach-Object { [int]$_ })
if ($BatchList.Count -eq 0 -or @($BatchList | Where-Object { $_ -lt 1 -or $_ -gt 1000 }).Count -gt 0) {
    throw 'BatchSizes must be whole numbers from 1 to 1000.'
}
$PrefetchSetting = if ($NoPrefetch) { 'false' } else { 'true' }
try { Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force } catch { }

if ($Quick) {
    $Replicas = @(1, 2)
    $Concurrency = @(32)
    $DurationSeconds = 8
}

$BenchmarkRoot = $PSScriptRoot
$RepoRoot = (Resolve-Path (Join-Path $BenchmarkRoot '../../../../')).Path
$RunId = '{0}-{1}' -f $PID, ([Guid]::NewGuid().ToString('N').Substring(0, 6))
$Prefix = "cbscale-$RunId"
$Network = "$Prefix-net"
$Label = "cbscale=$RunId"

$ApiImage = 'coffeebeanery-scale-foundgine:latest'
$DbImage = 'coffeebeanery-scale-database:latest'
$LoadTestProject = Join-Path $BenchmarkRoot 'CoffeeBeanery.LoadTest/CoffeeBeanery.LoadTest.csproj'
$LoadTestDll = Join-Path $BenchmarkRoot 'CoffeeBeanery.LoadTest/bin/Release/net10.0/CoffeeBeanery.LoadTest.dll'

$Stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$OutRoot = Join-Path $BenchmarkRoot "reports/scale/$Stamp"
New-Item -ItemType Directory -Force -Path $OutRoot | Out-Null

# Postgres connection string used by the seeder and every replica. The pool is capped so N replicas stay below
# max_connections (set to 1000 below).
$ConnectionString = 'Host=postgres;Port=5432;Database=foundgine_benchmark;Username=benchmark;Password=benchmark;Maximum Pool Size=50'

$script:Results = New-Object System.Collections.Generic.List[object]
$script:Warnings = New-Object System.Collections.Generic.List[string]

function Write-Step([string]$Text) { Write-Host ''; Write-Host $Text -ForegroundColor Cyan }
function Add-Warn([string]$Text) { $script:Warnings.Add($Text); Write-Host "WARNING: $Text" -ForegroundColor Yellow }

function Invoke-Checked {
    param([Parameter(Mandatory = $true)][string]$File, [string[]]$Arguments = @())
    & $File @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Command failed with exit code ${LASTEXITCODE}: $File $($Arguments -join ' ')" }
}

# Runs a docker command whose failure is acceptable (cleanup, probes). Docker writes progress to stderr, which
# Windows PowerShell turns into errors under -ErrorAction Stop, so this relaxes it locally and returns the exit code.
function Invoke-DockerQuiet {
    param([string[]]$Arguments)
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try { & docker @Arguments 2>&1 | Out-Null; return $LASTEXITCODE }
    finally { $ErrorActionPreference = $previous }
}

function Wait-Until {
    param([scriptblock]$Probe, [int]$TimeoutSeconds, [string]$What)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        try { if (& $Probe) { return } } catch { }
        Start-Sleep -Seconds 1
    }
    throw "Timed out after ${TimeoutSeconds}s waiting for $What."
}

function Wait-Http([string]$Url, [int]$TimeoutSeconds = 120) {
    Wait-Until -TimeoutSeconds $TimeoutSeconds -What $Url -Probe {
        $r = Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 3
        $r.StatusCode -ge 200 -and $r.StatusCode -lt 300
    }
}

function Remove-Stack {
    # Removes every container created by this run (label) and the network. Safe to call repeatedly.
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $ids = @(& docker ps -aq --filter "label=$Label" 2>$null)
        if ($ids.Count -gt 0) { & docker rm -f @ids 2>&1 | Out-Null }
        & docker network rm $Network 2>&1 | Out-Null
    }
    finally { $ErrorActionPreference = $previous }
}

function Remove-Replicas {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $ids = @(& docker ps -aq --filter "label=$Label" --filter 'label=cbscale-role=api' 2>$null)
        $ids += @(& docker ps -aq --filter "label=$Label" --filter 'label=cbscale-role=lb' 2>$null)
        if ($ids.Count -gt 0) { & docker rm -f @ids 2>&1 | Out-Null }
    }
    finally { $ErrorActionPreference = $previous }
}

function Convert-SizeToBytes([string]$Value) {
    if ($Value.Trim() -match '^([0-9.]+)\s*(B|kB|KB|KiB|MB|MiB|GB|GiB)$') {
        $n = [double]::Parse($Matches[1], [Globalization.CultureInfo]::InvariantCulture)
        switch ($Matches[2].ToUpperInvariant()) {
            'B' { return $n }
            'KB' { return $n * 1000 }
            'KIB' { return $n * 1024 }
            'MB' { return $n * 1000000 }
            'MIB' { return $n * 1048576 }
            'GB' { return $n * 1000000000 }
            'GIB' { return $n * 1073741824 }
        }
    }
    return $null
}

# Background sampler. Runs `docker stats` on the HOST for all replicas (never inside the load generator, which is
# why earlier reports had zero CPU/memory). Failures are written to an error file, never turned into zeros.
$SamplerBlock = {
    param([string]$NameList, [string]$Out, [string]$Stop, [string]$Err)
    $Names = @($NameList -split ',')
    $i = 0
    while (-not (Test-Path -LiteralPath $Stop)) {
        $i++
        $ts = [DateTimeOffset]::UtcNow.ToString('o')
        $prev = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        $lines = & docker stats --no-stream --format '{{.Name}};{{.CPUPerc}};{{.MemUsage}}' @Names 2>&1
        $code = $LASTEXITCODE
        $ErrorActionPreference = $prev
        if ($code -ne 0) {
            Add-Content -LiteralPath $Err -Value "$ts docker stats exit ${code}: $($lines -join ' ')"
        }
        else {
            foreach ($l in $lines) {
                $t = ([string]$l).Trim()
                if ($t) { Add-Content -LiteralPath $Out -Value "$i;$ts;$t" }
            }
        }
        Start-Sleep -Milliseconds 500
    }
}

function Get-SamplerSummary([string]$Csv, [string]$ErrFile, [int]$ExpectedContainers) {
    $result = [pscustomobject]@{ Samples = 0; CpuAvg = $null; CpuMax = $null; MemMaxMiB = $null; Errors = 0 }
    if (Test-Path -LiteralPath $ErrFile) { $result.Errors = @(Get-Content -LiteralPath $ErrFile).Count }
    if (-not (Test-Path -LiteralPath $Csv)) { return $result }
    $byIter = @{}
    foreach ($line in Get-Content -LiteralPath $Csv) {
        $p = $line -split ';', 5
        if ($p.Count -ne 5) { continue }
        $cpu = 0.0
        if (-not [double]::TryParse(($p[3] -replace '%', '').Trim(), [Globalization.NumberStyles]::Float, [Globalization.CultureInfo]::InvariantCulture, [ref]$cpu)) { continue }
        $mem = Convert-SizeToBytes (($p[4] -split '/', 2)[0])
        if ($null -eq $mem) { continue }
        if (-not $byIter.ContainsKey($p[0])) { $byIter[$p[0]] = New-Object System.Collections.Generic.List[object] }
        $byIter[$p[0]].Add([pscustomobject]@{ Cpu = $cpu; Mem = $mem })
    }
    $cpuTotals = New-Object System.Collections.Generic.List[double]
    $memTotals = New-Object System.Collections.Generic.List[double]
    foreach ($key in $byIter.Keys) {
        $rows = $byIter[$key]
        if ($rows.Count -ne $ExpectedContainers) { continue }   # only complete snapshots of all replicas
        $cpuTotals.Add(($rows | Measure-Object -Property Cpu -Sum).Sum)
        $memTotals.Add(($rows | Measure-Object -Property Mem -Sum).Sum)
    }
    if ($cpuTotals.Count -gt 0) {
        $result.Samples = $cpuTotals.Count
        $result.CpuAvg = ($cpuTotals | Measure-Object -Average).Average
        $result.CpuMax = ($cpuTotals | Measure-Object -Maximum).Maximum
        $result.MemMaxMiB = ($memTotals | Measure-Object -Maximum).Maximum / 1048576
    }
    return $result
}

function Build-Images {
    Write-Step 'Building images (first build downloads the .NET SDK image and can take several minutes)...'
    Push-Location $RepoRoot
    try {
        Invoke-Checked docker @('build', '-f', 'src/csharp/benchmarks/CoffeeBeanery.Performance/CoffeeBeanery.Database/Dockerfile', '-t', $DbImage, '.')
        Invoke-Checked docker @('build', '-f', 'src/csharp/benchmarks/CoffeeBeanery.Performance/Foundgine.CoffeeBeanery.BenchmarkApi/Dockerfile', '-t', $ApiImage, '.')
    }
    finally { Pop-Location }
    Write-Host 'Building the load generator...'
    Invoke-Checked dotnet @('build', $LoadTestProject, '-c', 'Release', '--nologo', '-v', 'quiet')
}

function Start-Infrastructure {
    Write-Step 'Starting PostgreSQL and Redis...'
    Invoke-Checked docker @('network', 'create', '--label', $Label, $Network) | Out-Null

    Invoke-Checked docker @(
        'run', '-d', '--name', "$Prefix-postgres", '--label', $Label, '--network', $Network, '--network-alias', 'postgres',
        '-e', 'POSTGRES_DB=foundgine_benchmark', '-e', 'POSTGRES_USER=benchmark', '-e', 'POSTGRES_PASSWORD=benchmark',
        'postgres:17-alpine', '-c', 'max_connections=1000', '-c', 'shared_buffers=256MB'
    ) | Out-Null
    Invoke-Checked docker @(
        'run', '-d', '--name', "$Prefix-redis", '--label', $Label, '--network', $Network, '--network-alias', 'redis',
        'redis:7-alpine', 'redis-server', '--save', '', '--appendonly', 'no'
    ) | Out-Null

    Wait-Until -TimeoutSeconds 90 -What 'PostgreSQL' -Probe {
        (Invoke-DockerQuiet @('exec', "$Prefix-postgres", 'pg_isready', '-U', 'benchmark', '-d', 'foundgine_benchmark')) -eq 0
    }
    Wait-Until -TimeoutSeconds 60 -What 'Redis' -Probe {
        (Invoke-DockerQuiet @('exec', "$Prefix-redis", 'redis-cli', 'ping')) -eq 0
    }

    Write-Step 'Migrating and seeding the database (once for the whole run)...'
    Invoke-Checked docker @(
        'run', '--rm', '--label', $Label, '--network', $Network,
        '-e', "BankingConnectionString=$ConnectionString",
        '-e', "COFFEEBEANERY_CONNECTION=$ConnectionString",
        '-e', "ConnectionStrings__BankingConnectionString=$ConnectionString",
        '-e', 'COFFEEBEANERY_CUSTOMERS=1000',
        '-e', 'COFFEEBEANERY_RELATIONSHIPS_PER_CUSTOMER=4',
        '-e', 'COFFEEBEANERY_CONTRACTS_PER_RELATIONSHIP=3',
        '-e', 'COFFEEBEANERY_TRANSACTIONS_PER_CONTRACT=4',
        $DbImage
    )
}

function Start-Replicas([int]$Count) {
    Write-Step "Starting $Count API replica(s) (cpus=$ReplicaCpus, memory=$ReplicaMemory each) and the load balancer..."
    $names = @()
    for ($i = 1; $i -le $Count; $i++) {
        $name = "$Prefix-api-$i"
        $names += $name
        Invoke-Checked docker @(
            'run', '-d', '--name', $name, '--hostname', "api-$i", '--label', $Label, '--label', 'cbscale-role=api',
            '--network', $Network, '--cpus', $ReplicaCpus, '--memory', $ReplicaMemory,
            '-e', "ConnectionStrings__BankingConnectionString=$ConnectionString",
            '-e', "BankingConnectionString=$ConnectionString",
            '-e', 'ASPNETCORE_URLS=http://+:4300',
            '-e', 'ASPNETCORE_ENVIRONMENT=Production',
            '-e', 'REDIS_CONNECTION_STRING=redis:6379',
            '-e', "ResultCache__TtlSeconds=$ResultCacheTtlSeconds",
            '-e', "ResultCache__Prefetch=$PrefetchSetting",
            $ApiImage
        ) | Out-Null
    }
    foreach ($name in $names) {
        Wait-Until -TimeoutSeconds 120 -What "$name /health/ready" -Probe {
            (Invoke-DockerQuiet @('exec', $name, 'curl', '-fsS', 'http://localhost:4300/health/ready')) -eq 0
        }
    }

    # Round-robin load balancer with upstream keep-alive, so connection setup is not what is being measured.
    $upstream = ($names | ForEach-Object { "    server ${_}:4300;" }) -join "`n"
    $conf = @'
worker_processes auto;
events { worker_connections 8192; }
http {
  access_log off;
  upstream api {
@@UPSTREAM@@
    keepalive 512;
  }
  server {
    listen 80;
    location / {
      proxy_pass http://api;
      proxy_http_version 1.1;
      proxy_set_header Connection "";
      proxy_set_header Host $host;
      proxy_read_timeout 120s;
      client_max_body_size 8m;
    }
  }
}
'@
    $conf = $conf.Replace('@@UPSTREAM@@', $upstream).Replace("`r`n", "`n")
    $confPath = Join-Path $OutRoot "nginx-$Count.conf"
    [IO.File]::WriteAllText($confPath, $conf, (New-Object System.Text.UTF8Encoding($false)))

    Invoke-Checked docker @(
        'run', '-d', '--name', "$Prefix-lb", '--label', $Label, '--label', 'cbscale-role=lb', '--network', $Network,
        '-p', "${LbPort}:80",
        '--mount', "type=bind,source=$confPath,target=/etc/nginx/nginx.conf,readonly",
        'nginx:alpine'
    ) | Out-Null
    Wait-Http "http://localhost:$LbPort/health/ready" 90
    return , $names
}

function Save-Diagnostics {
    # Evidence for "why did this run behave like that": per-replica cache statistics, Redis server state and the
    # API's own log lines about cache/Redis failures. Written next to the load generator report.
    param([string]$Dir, [string[]]$ApiNames, [string]$Cell)
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $stats = New-Object System.Collections.Generic.List[string]
        foreach ($name in $ApiNames) {
            $one = & docker exec $name curl -s http://localhost:4300/stats 2>&1
            $stats.Add("$name $one")
        }
        Set-Content -LiteralPath (Join-Path $Dir 'replica-stats.txt') -Value $stats -Encoding UTF8

        $redis = New-Object System.Collections.Generic.List[string]
        foreach ($cmd in @('info stats', 'info clients', 'info memory', 'info commandstats', 'slowlog get 10')) {
            $redis.Add("### redis-cli $cmd")
            $redis.Add((& docker exec "$Prefix-redis" redis-cli ($cmd -split ' ') 2>&1 | Out-String))
        }
        Set-Content -LiteralPath (Join-Path $Dir 'redis-diagnostics.txt') -Value $redis -Encoding UTF8

        $timeouts = 0; $unavailable = 0
        foreach ($name in $ApiNames) {
            $log = (& docker logs --tail 5000 $name 2>&1 | Out-String)
            Set-Content -LiteralPath (Join-Path $Dir "$name.log") -Value $log -Encoding UTF8
            $timeouts += ([regex]::Matches($log, 'Timeout performing')).Count
            $unavailable += ([regex]::Matches($log, 'Distributed result cache unavailable')).Count
        }
        if ($timeouts -gt 0 -or $unavailable -gt 0) {
            Add-Warn "${Cell}: the API logged $timeouts Redis timeout(s) and $unavailable 'result cache unavailable' error(s). Requests fell back to PostgreSQL or failed; see the *.log files and redis-diagnostics.txt in $Dir."
        }
    }
    finally { $ErrorActionPreference = $previous }
}

function Invoke-Run {
    param([int]$ReplicaCount, [string]$Mode, [int]$C, [int]$Batch, [string[]]$ApiNames)

    $cell = "r$ReplicaCount-$Mode-c$C-b$Batch"
    $dir = Join-Path $OutRoot $cell
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    Write-Host "  run: replicas=$ReplicaCount mode=$Mode concurrency=$C batch=$Batch" -ForegroundColor Green

    $env:BENCHMARK_TARGET_NAME = "scale r$ReplicaCount $Mode"
    $env:BENCHMARK_TARGET_URL = "http://localhost:$LbPort/graphql/$Mode"
    $env:BENCHMARK_OPERATIONS = $Operations
    $env:BENCHMARK_POOL_SIZE = "$PoolSize"
    $env:BENCHMARK_POOL_ZIPF_S = $ZipfS
    $env:BENCHMARK_POOL_SEED = "$PoolSeed"
    $env:BENCHMARK_POOL_CUSTOMERS = "$Customers"
    $env:BENCHMARK_BATCH_SIZES = "$Batch"
    $env:BENCHMARK_CONCURRENCY = "$C"
    $env:BENCHMARK_WARMUP_SECONDS = "$WarmupSeconds"
    $env:BENCHMARK_DURATION_SECONDS = "$DurationSeconds"
    $env:BENCHMARK_REQUEST_TIMEOUT_SECONDS = "$RequestTimeoutSeconds"
    $env:BENCHMARK_READINESS_TIMEOUT_SECONDS = '120'
    $env:BENCHMARK_RESET_TIMEOUT_SECONDS = '120'
    $env:BENCHMARK_CACHE_STATS = 'true'
    $env:BENCHMARK_REPORT_DIRECTORY = $dir
    Remove-Item Env:BENCHMARK_DOCKER_CONTAINER -ErrorAction SilentlyContinue   # replicas are sampled by this script

    $samplesCsv = Join-Path $dir 'docker-samples.csv'
    $samplesErr = "$samplesCsv.errors.log"
    $stopFile = Join-Path $dir '.stop'
    $log = Join-Path $dir 'loadtest.log'
    Remove-Item -LiteralPath $stopFile -Force -ErrorAction SilentlyContinue

    $job = Start-Job -ScriptBlock $SamplerBlock -ArgumentList ($ApiNames -join ','), $samplesCsv, $stopFile, $samplesErr
    $exit = 0
    try {
        $previous = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        try {
            & dotnet $LoadTestDll 2>&1 | Tee-Object -FilePath $log | ForEach-Object { Write-Host "    $_" }
            $exit = $LASTEXITCODE
        }
        finally { $ErrorActionPreference = $previous }
    }
    finally {
        New-Item -ItemType File -Force -Path $stopFile | Out-Null
        Wait-Job -Job $job -Timeout 20 | Out-Null
        Remove-Job -Job $job -Force -ErrorAction SilentlyContinue
    }
    if ($exit -ne 0) { Add-Warn "Load generator exited with code $exit for $cell. See $log." }

    Save-Diagnostics -Dir $dir -ApiNames $ApiNames -Cell $cell

    $sampler = Get-SamplerSummary -Csv $samplesCsv -ErrFile $samplesErr -ExpectedContainers $ApiNames.Count
    if ($sampler.Samples -eq 0) {
        Add-Warn "No complete docker stats samples for $cell (errors: $($sampler.Errors)). CPU/memory are NOT measured for this run. See $samplesErr."
    }

    # Did traffic really reach every replica? The loader prints "Replicas that answered: N (...)" after each phase.
    $answered = $null
    if (Test-Path -LiteralPath $log) {
        $counts = @(Select-String -Path $log -Pattern 'Replicas that answered:\s+(\d+)' | ForEach-Object { [int]$_.Matches[0].Groups[1].Value })
        if ($counts.Count -gt 0) { $answered = ($counts | Measure-Object -Minimum).Minimum }
    }
    if ($null -ne $answered -and $answered -lt $ReplicaCount) {
        Add-Warn "${cell}: only $answered of $ReplicaCount replicas answered requests; the scale result is not valid."
    }
    if ($null -eq $answered) { Add-Warn "${cell}: replica spread was not reported by the load generator." }

    $csvFile = Get-ChildItem -Path $dir -Filter 'benchmark-*.csv' -ErrorAction SilentlyContinue | Sort-Object LastWriteTime | Select-Object -Last 1
    if ($null -eq $csvFile) { Add-Warn "No load generator report for $cell."; return }
    foreach ($row in (Import-Csv -LiteralPath $csvFile.FullName)) {
        $script:Results.Add([pscustomobject]@{
                Replicas        = $ReplicaCount
                Mode            = $Mode
                Concurrency     = [int]$row.concurrency
                Batch           = [int]$row.batch_size
                Rps             = [double]::Parse($row.requests_per_second, [Globalization.CultureInfo]::InvariantCulture)
                P50Ms           = [double]::Parse($row.p50_ms, [Globalization.CultureInfo]::InvariantCulture)
                P95Ms           = [double]::Parse($row.p95_ms, [Globalization.CultureInfo]::InvariantCulture)
                P99Ms           = [double]::Parse($row.p99_ms, [Globalization.CultureInfo]::InvariantCulture)
                Errors          = [int]$row.errors
                HitRatePct      = if ([string]::IsNullOrWhiteSpace($row.cache_hit_rate)) { $null } else { [double]::Parse($row.cache_hit_rate, [Globalization.CultureInfo]::InvariantCulture) }   # loader CSV is already a percentage
                ReplicasAnswered = $answered
                ClusterCpuAvgPct = $sampler.CpuAvg
                ClusterCpuMaxPct = $sampler.CpuMax
                ClusterMemMaxMiB = $sampler.MemMaxMiB
                Successful      = $row.successful
            })
    }
}

function Format-Num($v, [string]$f = 'N1') { if ($null -eq $v) { 'n/a' } else { ([double]$v).ToString($f, [Globalization.CultureInfo]::InvariantCulture) } }

function Write-Summary {
    if ($script:Results.Count -eq 0) { Write-Host 'No results were collected.' -ForegroundColor Red; return }

    # Scaling efficiency = rps(N) / (rps(1 replica) * N) for the same mode, concurrency and batch.
    $base = @{}
    foreach ($r in $script:Results) { if ($r.Replicas -eq 1) { $base["$($r.Mode)|$($r.Concurrency)|$($r.Batch)"] = $r.Rps } }
    $rows = foreach ($r in ($script:Results | Sort-Object Mode, Concurrency, Batch, Replicas)) {
        $key = "$($r.Mode)|$($r.Concurrency)|$($r.Batch)"
        $eff = $null
        if ($base.ContainsKey($key) -and $base[$key] -gt 0) { $eff = ($r.Rps / ($base[$key] * $r.Replicas)) * 100 }
        [pscustomobject]@{
            Mode = $r.Mode; Replicas = $r.Replicas; Concurrency = $r.Concurrency; Batch = $r.Batch
            RPS = [math]::Round($r.Rps, 1); QueriesPerSec = [math]::Round($r.Rps * $r.Batch, 0); P50ms = [math]::Round($r.P50Ms, 1); P95ms = [math]::Round($r.P95Ms, 1); P99ms = [math]::Round($r.P99Ms, 1)
            HitRatePct = if ($null -eq $r.HitRatePct) { $null } else { [math]::Round($r.HitRatePct, 1) }
            ScalingEffPct = if ($null -eq $eff) { $null } else { [math]::Round($eff, 0) }
            ClusterCpuAvgPct = if ($null -eq $r.ClusterCpuAvgPct) { $null } else { [math]::Round($r.ClusterCpuAvgPct, 0) }
            ClusterMemMaxMiB = if ($null -eq $r.ClusterMemMaxMiB) { $null } else { [math]::Round($r.ClusterMemMaxMiB, 0) }
            Errors = $r.Errors; ReplicasAnswered = $r.ReplicasAnswered
        }
    }
    $rows | Export-Csv -LiteralPath (Join-Path $OutRoot 'scale-summary.csv') -NoTypeInformation -Encoding UTF8

    $md = New-Object System.Text.StringBuilder
    [void]$md.AppendLine('# Scale-out run summary')
    [void]$md.AppendLine('')
    [void]$md.AppendLine("Run: $Stamp. Operation: $Operations (pool $PoolSize, Zipf s=$ZipfS). Replica limit: $ReplicaCpus CPU / $ReplicaMemory each. Duration $DurationSeconds s per run, warm-up $WarmupSeconds s.")
    [void]$md.AppendLine('')
    [void]$md.AppendLine('| Mode | Replicas | Conc. | Batch | RPS | Queries/s | p50 ms | p95 ms | p99 ms | Hit % | Scaling eff. % | Cluster CPU avg % | Cluster mem max MiB | Errors | Replicas answered |')
    [void]$md.AppendLine('|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|')
    foreach ($r in $rows) {
        [void]$md.AppendLine("| $($r.Mode) | $($r.Replicas) | $($r.Concurrency) | $($r.Batch) | $(Format-Num $r.RPS) | $(Format-Num $r.QueriesPerSec 'N0') | $(Format-Num $r.P50ms) | $(Format-Num $r.P95ms) | $(Format-Num $r.P99ms) | $(Format-Num $r.HitRatePct) | $(Format-Num $r.ScalingEffPct 'N0') | $(Format-Num $r.ClusterCpuAvgPct 'N0') | $(Format-Num $r.ClusterMemMaxMiB 'N0') | $($r.Errors) | $($r.ReplicasAnswered) |")
    }
    [void]$md.AppendLine('')
    [void]$md.AppendLine('Reading this table:')
    [void]$md.AppendLine('')
    [void]$md.AppendLine('- Everything runs on one machine (load generator, load balancer, PostgreSQL, Redis, all replicas). Compare rows with each other (local vs shared, 1 vs N replicas); do not read RPS as absolute capacity.')
    [void]$md.AppendLine('- Scaling efficiency is RPS divided by (RPS at 1 replica x replicas), per mode and concurrency. Values well below 100 can mean the host or PostgreSQL, not the API, is the limit.')
    [void]$md.AppendLine('- Hit % is the result-cache hit rate counted across all replicas through Redis-aggregated statistics.')
    [void]$md.AppendLine('- Cluster CPU is the sum of docker stats CPU over all replicas (100 = one full core). A blank means no docker samples were collected for that run.')
    [void]$md.AppendLine('- Fixed replica counts; this is not KEDA/Kubernetes autoscaling.')
    if ($script:Warnings.Count -gt 0) {
        [void]$md.AppendLine('')
        [void]$md.AppendLine('## Warnings')
        [void]$md.AppendLine('')
        foreach ($w in $script:Warnings) { [void]$md.AppendLine("- $w") }
    }
    [IO.File]::WriteAllText((Join-Path $OutRoot 'scale-summary.md'), $md.ToString(), (New-Object System.Text.UTF8Encoding($false)))

    Write-Step 'Results'
    $rows | Format-Table Mode, Replicas, Concurrency, Batch, RPS, QueriesPerSec, P50ms, P95ms, P99ms, HitRatePct, ScalingEffPct, ClusterCpuAvgPct, Errors, ReplicasAnswered -AutoSize
    Write-Host "Reports: $OutRoot" -ForegroundColor Green
    Write-Host "Summary: $(Join-Path $OutRoot 'scale-summary.md')" -ForegroundColor Green
    if ($script:Warnings.Count -gt 0) { Write-Host "$($script:Warnings.Count) warning(s); see the summary." -ForegroundColor Yellow }
}

try {
    foreach ($tool in 'docker', 'dotnet') {
        if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) { throw "'$tool' was not found on PATH." }
    }
    if ((Invoke-DockerQuiet @('info')) -ne 0) { throw 'Docker is not running. Start Docker Desktop and retry.' }
    if ($Customers -gt 1000) { throw 'Customers cannot exceed 1000 (the seeded customer count).' }
    if ($Modes -contains 'shared' -and $Replicas.Count -eq 0) { throw 'Replicas must contain at least one value.' }

    Set-Location $RepoRoot
    if ($SkipBuild) {
        if (-not (Test-Path -LiteralPath $LoadTestDll)) { throw "-SkipBuild was given but the load generator is not built: $LoadTestDll" }
        foreach ($img in $ApiImage, $DbImage) {
            if ((Invoke-DockerQuiet @('image', 'inspect', $img)) -ne 0) { throw "-SkipBuild was given but image '$img' does not exist." }
        }
    }
    else { Build-Images }

    Start-Infrastructure

    foreach ($n in ($Replicas | Sort-Object)) {
        $apiNames = Start-Replicas -Count $n
        try {
            foreach ($mode in $Modes) {
                foreach ($c in $Concurrency) {
                    foreach ($b in $BatchList) {
                        Invoke-Run -ReplicaCount $n -Mode $mode -C $c -Batch $b -ApiNames $apiNames
                    }
                }
            }
        }
        finally {
            if (-not ($KeepRunning -and $n -eq (($Replicas | Sort-Object)[-1]))) { Remove-Replicas }
        }
    }

    Write-Summary
}
finally {
    foreach ($v in 'BENCHMARK_TARGET_NAME', 'BENCHMARK_TARGET_URL', 'BENCHMARK_OPERATIONS', 'BENCHMARK_POOL_SIZE', 'BENCHMARK_POOL_ZIPF_S',
        'BENCHMARK_POOL_SEED', 'BENCHMARK_POOL_CUSTOMERS', 'BENCHMARK_BATCH_SIZES', 'BENCHMARK_CONCURRENCY', 'BENCHMARK_WARMUP_SECONDS',
        'BENCHMARK_DURATION_SECONDS', 'BENCHMARK_REQUEST_TIMEOUT_SECONDS', 'BENCHMARK_READINESS_TIMEOUT_SECONDS',
        'BENCHMARK_RESET_TIMEOUT_SECONDS', 'BENCHMARK_CACHE_STATS', 'BENCHMARK_REPORT_DIRECTORY') {
        Remove-Item "Env:$v" -ErrorAction SilentlyContinue
    }
    if ($KeepRunning) {
        Write-Host "-KeepRunning: stack left up (label $Label, network $Network, load balancer on port $LbPort). Remove with:" -ForegroundColor Yellow
        Write-Host "  docker ps -aq --filter label=$Label | ForEach-Object { docker rm -f `$_ }; docker network rm $Network"
    }
    else { Remove-Stack }
}
