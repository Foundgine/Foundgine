# Customer360 cost benchmark: validate, start the domains, run every arm on the same scenarios (rotating order), price the results.
#   ./run-customer360-benchmark.ps1 [-Repeats N] [-Out DIR] [-SkipLlm] [-SkipServers] [-NoBuild] [-SkipJava] [-Warmup N]
#   -SkipLlm      run only the arms that call no model (foundgine, web-api-deterministic)
#   -SkipServers  use domain hosts that are already running on 4801-4804
# Needs .NET 10 SDK, and JDK 21 and Maven (javac, java and mvn on PATH) for the Java arms unless -SkipJava is given. MAF arms also need CUSTOMER360_MODEL_BASE_URL, CUSTOMER360_MODEL, optional CUSTOMER360_MODEL_API_KEY.
# Costing/cost-config.yaml must hold sourced model prices and infrastructure rates, or the report refuses to run.
param([int]$Repeats = 1, [string]$Out, [switch]$SkipLlm, [switch]$SkipServers, [switch]$NoBuild, [switch]$SkipJava, [int]$Warmup = 1)
$ErrorActionPreference = 'Stop'
$Here = $PSScriptRoot
$Root = (Resolve-Path (Join-Path $Here '../../../..')).Path
$Project = Join-Path $Here 'Customer360.Agent.csproj'
$Cli = Join-Path $Root 'codegen/output/Customer360/csharp/shared/Foundgine.Federation.Cli/Foundgine.Federation.Cli.csproj'
if (-not $env:CUSTOMER360_DEFINITIONS_ROOT) { $env:CUSTOMER360_DEFINITIONS_ROOT = Join-Path $Root 'codegen/input/Customer360/definitions' }
if ($Repeats -lt 1) { throw '-Repeats must be a positive integer' }
if (-not $Out) { $Out = Join-Path $Here ("artifacts/customer360/" + (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ')) }

# Same host-owned caller for every arm (development tokens from dev-callers.yaml).
if (-not $env:CUSTOMER360_CALLER_TOKEN) { $env:CUSTOMER360_CALLER_TOKEN = 'dev-analyst-token' }
if (-not $env:CUSTOMER360_SUBJECT_ID) { $env:CUSTOMER360_SUBJECT_ID = 'benchmark-analyst' }
if (-not $env:CUSTOMER360_TENANT_ID) { $env:CUSTOMER360_TENANT_ID = 'dev-tenant' }
if (-not $env:CUSTOMER360_CALLER_ROLES) { $env:CUSTOMER360_CALLER_ROLES = 'crm.read finance.read commerce.read support.read' }

$Arms = @(@{ Flag = '--run-foundgine'; Id = 'foundgine' }, @{ Flag = '--run-web-api'; Id = 'web-api-deterministic' })
if (-not $SkipLlm) { $Arms += @(@{ Flag = '--run-maf-agent'; Id = 'maf-agent' }, @{ Flag = '--run-maf-workflow'; Id = 'maf-workflow' }) }
if (-not $SkipJava) { $Arms += @(@{ Java = 'foundgine'; Id = 'foundgine-java' }, @{ Java = 'web-api'; Id = 'web-api-deterministic-java' }) }
$Classes = Join-Path $Here 'artifacts/java-read-classes'
$env:CUSTOMER360_WARMUP = "$Warmup"  # untimed passes before timing, for the arms that call no model
$Servers = @()
$Wall = @('| Run | Arm | Process wall-clock s |', '| --- | --- | --- |')
$Total = [Diagnostics.Stopwatch]::StartNew()
function Step($t) { Write-Host ''; Write-Host "== $t" }
function Fail($t) { throw "FAILED: $t" }

try {
  Step 'Preflight'
  $ConfigPath = if ($env:CUSTOMER360_COST_CONFIG_SOURCE) { $env:CUSTOMER360_COST_CONFIG_SOURCE } else { Join-Path $Here 'Costing/cost-config.yaml' }
  if (-not (Test-Path $ConfigPath)) { Fail "missing $ConfigPath" }
  $config = Get-Content $ConfigPath -Raw
  foreach ($a in $Arms) {
    if ($config -notmatch "(?m)^\s*-\s*arm:\s*$([regex]::Escape($a.Id))\s*$") { Fail "cost-config.yaml has no infrastructure rate for arm '$($a.Id)'" }
  }
  if (-not $SkipLlm) {
    if ($config -notmatch '(?m)^\s*-\s*model:') { Fail 'cost-config.yaml has no model price (needs priceSource and priceDate)' }
    if (-not $env:CUSTOMER360_MODEL_BASE_URL -or -not $env:CUSTOMER360_MODEL) { Fail 'set CUSTOMER360_MODEL_BASE_URL and CUSTOMER360_MODEL (or use -SkipLlm)' }
  }
  Write-Host ('preflight ok; arms: ' + (($Arms | ForEach-Object { $_.Id }) -join ' '))

  if (-not $NoBuild) {
    Step 'Build'
    dotnet build $Project -c Release --nologo -v q; if ($LASTEXITCODE) { Fail 'benchmark build' }
    if (-not $SkipServers) { dotnet build $Cli -c Release --nologo -v q; if ($LASTEXITCODE) { Fail 'federation host build' } }
  }

  if (-not $SkipJava) {
    # Maven builds the federation and lists its libraries (Jackson); javac then compiles the benchmark against them.
    $Federation = Join-Path $Root 'codegen/output/Customer360/java/shared/customer360-federation'
    if (-not $NoBuild) {
      mvn -q -f (Join-Path $Root 'codegen/output/Customer360/java/pom.xml') -pl shared/customer360-federation -am package dependency:build-classpath '-DskipTests' '-Dmdep.outputFile=target/read-bench.cp'
      if ($LASTEXITCODE) { Fail 'Java build (mvn)' }
    }
    $ClassPath = @($Classes, (Join-Path $Federation 'target/classes'), (Get-Content (Join-Path $Federation 'target/read-bench.cp') -Raw).Trim()) -join [IO.Path]::PathSeparator
    if (-not $NoBuild) {
      javac -nowarn -encoding utf8 -d $Classes -cp $ClassPath (Join-Path $Here 'java/ReadBench.java'); if ($LASTEXITCODE) { Fail 'Java benchmark build' }
    }
  }

  Step 'Validation gates'
  foreach ($flag in '--validate-scenarios', '--validate-authorization', '--validate-authorization-parity', '--validate-cost', '--validate-lexicon') {
    dotnet run --no-build -c Release --project $Project -- $flag | Out-Null
    if ($LASTEXITCODE) { Fail $flag }
    Write-Host "ok $flag"
  }

  New-Item -ItemType Directory -Force (Join-Path $Out 'logs') | Out-Null
  if (-not $SkipServers) {
    Step 'Starting domain hosts'
    foreach ($d in @(@('crm', 4801), @('finance', 4802), @('support', 4803), @('commerce', 4804))) {
      $name = $d[0]; $port = $d[1]
      $p = Start-Process dotnet -ArgumentList @('run', '--no-build', '-c', 'Release', '--project', $Cli, '--', 'serve', $env:CUSTOMER360_DEFINITIONS_ROOT, '--domain', $name) `
        -RedirectStandardOutput (Join-Path $Out "logs/$name.log") -RedirectStandardError (Join-Path $Out "logs/$name.err.log") -PassThru -WindowStyle Hidden
      $Servers += $p
      $up = $false
      foreach ($i in 1..60) {
        if ($p.HasExited) { Get-Content (Join-Path $Out "logs/$name.err.log") -Tail 20 -ErrorAction SilentlyContinue | Write-Host; Fail "$name host exited; see $Out/logs/$name.err.log and $name.log" }
        if (Test-NetConnection 127.0.0.1 -Port $port -InformationLevel Quiet -WarningAction SilentlyContinue) { $up = $true; break }
        Start-Sleep 1
      }
      if (-not $up) { Fail "$name host did not open port $port" }
      Write-Host "$name up on $port"
    }
  }

  Step "Running arms ($Repeats repeat(s), rotating order)"
  $files = @()
  $n = $Arms.Count
  foreach ($r in 1..$Repeats) {
    foreach ($k in 0..($n - 1)) {
      $a = $Arms[($k + $r - 1) % $n]
      $file = Join-Path $Out "run-$r-$($a.Id).json"
      Write-Host "repeat ${r}: $($a.Id)"
      $errors = Join-Path $Out "logs/run-$r-$($a.Id).err"
      $clock = [Diagnostics.Stopwatch]::StartNew()
      if ($a.Java) { java -cp $ClassPath ReadBench $env:CUSTOMER360_DEFINITIONS_ROOT $Here $a.Java 1> $file 2> $errors }
      else { dotnet run --no-build -c Release --project $Project -- $a.Flag 1> $file 2> $errors }
      # 6 = some scenario was scored incorrect; that is a result, not a failure to run. Anything else aborts the benchmark.
      if ($LASTEXITCODE -ne 0 -and $LASTEXITCODE -ne 6) { Fail "$($a.Id) exited $LASTEXITCODE; see $Out/logs/run-$r-$($a.Id).err" }
      $seconds = $clock.Elapsed.TotalSeconds.ToString('0.00', [Globalization.CultureInfo]::InvariantCulture)
      Write-Host "  elapsed $seconds s"
      $Wall += "| $r | $($a.Id) | $seconds |"
      $files += $file
    }
  }

  Step 'Cost report'
  $report = Join-Path $Out 'cost-report.md'
  dotnet run --no-build -c Release --project $Project -- --cost-report @files 1> $report
  if ($LASTEXITCODE) { Fail 'cost report refused (missing usage, price or rate); nothing is published' }
  $total = $Total.Elapsed.TotalSeconds.ToString('0.0', [Globalization.CultureInfo]::InvariantCulture)
  Add-Content $report (@('') + $Wall + @('', "Whole benchmark elapsed: $total s (build, host start and every arm)."))
  Get-Content $report
  Write-Host ''; Write-Host "Results and report: $Out"
}
finally {
  foreach ($p in $Servers) { if ($p -and -not $p.HasExited) { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue } }
}
