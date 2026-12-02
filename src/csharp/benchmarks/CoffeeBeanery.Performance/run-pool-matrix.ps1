<#
.SYNOPSIS
  Runs the repeated-query cache workload (QueryRepeatedPool) as a matrix and prints a median summary.

.EXAMPLE
  .\run-pool-matrix.ps1                      # full matrix: sizes 1,50,500,5000 x skew 0,1.0 x 3 repeats
  .\run-pool-matrix.ps1 -Quick               # 1 repeat, sizes 1 and 500 only
  .\run-pool-matrix.ps1 -Sizes 100,1000 -BatchSizes 1,10,50,100,500,1000 -Skews 1.0 -Repeats 5 -SkipBuild
#>
[CmdletBinding()]
param(
    [int[]]$Sizes = @(1, 50, 500, 5000),
    [int[]]$BatchSizes = @(1, 10, 50),
    [string[]]$Skews = @("0", "1.0"),
    [int]$Repeats = 3,
    [int]$Seed = 20261202,
    [int]$Customers = 1000,      # must not exceed COFFEEBEANERY_CUSTOMERS of the fixture
    [switch]$SkipBuild,
    [switch]$Quick
)

$ErrorActionPreference = "Stop"
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force

if ($Quick) { $Sizes = @(1, 500); $Repeats = 1 }

Set-Location $PSScriptRoot

$out = Join-Path $PSScriptRoot ("reports/pool-matrix/" + (Get-Date -Format "yyyyMMdd-HHmmss"))
New-Item -ItemType Directory -Force -Path $out | Out-Null

$poolVars = "BENCHMARK_OPERATIONS", "BENCHMARK_POOL_SIZE", "BENCHMARK_POOL_ZIPF_S", "BENCHMARK_POOL_SEED", "BENCHMARK_POOL_CUSTOMERS", "BENCHMARK_BATCH_SIZES"
$saved = @{}
foreach ($v in $poolVars) { $saved[$v] = [Environment]::GetEnvironmentVariable($v) }

function Get-Median([double[]]$values) {
    if (-not $values -or $values.Count -eq 0) { return $null }
    $sorted = $values | Sort-Object
    $mid = [int][math]::Floor($sorted.Count / 2)
    if ($sorted.Count % 2) { return $sorted[$mid] }
    return ($sorted[$mid - 1] + $sorted[$mid]) / 2
}

try {
    if (-not $SkipBuild) {
        Write-Host "Building..." -ForegroundColor Cyan
        foreach ($proj in "CoffeeBeanery.LoadTest/CoffeeBeanery.LoadTest.csproj",
                          "Foundgine.CoffeeBeanery.BenchmarkApi/Foundgine.CoffeeBeanery.BenchmarkApi.csproj") {
            & dotnet build (Join-Path $PSScriptRoot $proj) -c Release --nologo -v quiet
            if ($LASTEXITCODE -ne 0) { throw "Build failed: $proj" }
        }
    }

    $env:BENCHMARK_OPERATIONS     = "QueryRepeatedPool"
    $env:BENCHMARK_POOL_SEED      = "$Seed"
    $env:BENCHMARK_POOL_CUSTOMERS = "$Customers"
    $env:BENCHMARK_BATCH_SIZES = ($BatchSizes -join ",")
    Write-Host "Batch sizes: $($env:BENCHMARK_BATCH_SIZES)" -ForegroundColor Yellow

    $total = $Repeats * $Sizes.Count * $Skews.Count
    $n = 0
    foreach ($rep in 1..$Repeats) {
        foreach ($size in $Sizes) {
            foreach ($s in $Skews) {
                $n++
                Write-Host "`n=== Run $n/$total : repeat=$rep pool=$size zipf-s=$s ===" -ForegroundColor Cyan

                # Start every run with empty pool report folders so only this run's files get collected.
                foreach ($d in "foundgine-cold-pool", "foundgine-warm-pool") {
                    $p = Join-Path $PSScriptRoot "reports/query/$d"
                    if (Test-Path $p) { Remove-Item "$p/*" -Force -Recurse -ErrorAction SilentlyContinue }
                }

                $env:BENCHMARK_POOL_SIZE   = "$size"
                $env:BENCHMARK_POOL_ZIPF_S = $s

                & (Join-Path $PSScriptRoot "run-query.ps1")
                if ($LASTEXITCODE -ne 0) { throw "run-query.ps1 failed (repeat=$rep pool=$size s=$s)" }

                $dest = Join-Path $out "rep$rep-size$size-s$s"
                New-Item -ItemType Directory -Force -Path $dest | Out-Null
                foreach ($d in "foundgine-cold-pool", "foundgine-warm-pool") {
                    $p = Join-Path $PSScriptRoot "reports/query/$d"
                    if (Test-Path $p) { Get-ChildItem $p -File | Move-Item -Destination $dest }
                }
            }
        }
    }

    # ---- summary: median across repeats ----
    $rows = foreach ($dir in Get-ChildItem $out -Directory) {
        if ($dir.Name -notmatch '^rep(\d+)-size(\d+)-s(.+)$') { continue }
        foreach ($csv in Get-ChildItem $dir.FullName -Filter *.csv) {
            foreach ($r in Import-Csv $csv.FullName) {
                [pscustomobject]@{
                    Size = [int]$Matches[2]; Skew = $Matches[3]; Target = $r.target
                    C = [int]$r.concurrency; Batch = [int]$r.batch_size; RPS = [double]$r.requests_per_second
                    P50 = [double]$r.p50_ms; P95 = [double]$r.p95_ms; P99 = [double]$r.p99_ms
                    Hit = if ($r.cache_hit_rate -ne "") { [double]$r.cache_hit_rate } else { $null }
                    Errors = [int]$r.errors
                }
            }
        }
    }

    $summary = $rows | Group-Object Size, Skew, Target, C, Batch | ForEach-Object {
        $g = $_.Group
        [pscustomobject]@{
            Pool = $g[0].Size; Zipf = $g[0].Skew; Target = $g[0].Target; C = $g[0].C; Batch = $g[0].Batch
            Runs = $g.Count
            RPS = [math]::Round((Get-Median ($g.RPS)), 1)
            P50ms = [math]::Round((Get-Median ($g.P50)), 2)
            P95ms = [math]::Round((Get-Median ($g.P95)), 2)
            P99ms = [math]::Round((Get-Median ($g.P99)), 2)
            HitPct = if ($g.Hit | Where-Object { $null -ne $_ }) { [math]::Round((Get-Median ([double[]]($g.Hit | Where-Object { $null -ne $_ }))), 1) } else { $null }
            Errors = ($g | Measure-Object Errors -Sum).Sum
        }
    } | Sort-Object Pool, Zipf, C, Batch, Target

    $summaryPath = Join-Path $out "summary.csv"
    $summary | Export-Csv $summaryPath -NoTypeInformation
    Write-Host "`n=== Median summary ===" -ForegroundColor Green
    $summary | Format-Table -AutoSize
    Write-Host "Raw reports : $out"
    Write-Host "Summary CSV : $summaryPath"
    if (($summary | Measure-Object Errors -Sum).Sum -gt 0) {
        Write-Warning "Some runs reported errors. If every row has errors, check the 'where: { firstName: { eq: ... } }' filter first."
    }
}
finally {
    foreach ($v in $poolVars) {
        if ($null -eq $saved[$v]) {
            Remove-Item "Env:$v" -ErrorAction SilentlyContinue
        } else {
            [Environment]::SetEnvironmentVariable($v, $saved[$v])
        }
    }
}
