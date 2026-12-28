# Mutation half of the Customer360 comparison. No servers or database needed.
#   ./run-customer360-mutations.ps1 [-Repeats N] [-SkipLlm] [-SkipJava] [-Warmup N]
# The Java half needs a JDK 21 (javac and java on PATH) and runs the approaches that call no model.
# The AI approaches use CUSTOMER360_MODEL_BASE_URL, CUSTOMER360_MODEL and CUSTOMER360_MODEL_API_KEY, as the read test does.
param([int]$Repeats = 1, [switch]$SkipLlm, [switch]$SkipJava, [int]$Warmup = 10000)
$ErrorActionPreference = 'Stop'
$Project = Join-Path $PSScriptRoot 'Customer360.Mutations.csproj'
$Out = Join-Path $PSScriptRoot ("artifacts/mutations/" + (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ'))
$build = @(); $run = @('--repeats', $Repeats, '--warmup', $Warmup, '--out', $Out)
if ($SkipLlm) { $build += '-p:SkipLlm=true'; $run += '--skip-llm' }
dotnet build $Project -c Release --nologo -v q @build; if ($LASTEXITCODE) { throw 'FAILED: build' }
dotnet (Join-Path $PSScriptRoot 'bin/Release/net10.0/Customer360.Mutations.dll') @run; if ($LASTEXITCODE) { throw 'FAILED: mutation test' }
if (-not $SkipJava) {
    $root = (Resolve-Path (Join-Path $PSScriptRoot '../../../..')).Path
    $generated = Join-Path $root 'codegen/output/Customer360'
    $classes = Join-Path $PSScriptRoot 'artifacts/java-classes'
    $sources = @(
        (Join-Path $generated 'java/shared/customer360-federation/src/main/java'),
        (Join-Path $root 'src/java/foundgine-core/src/main/java'),
        (Join-Path $root 'src/java/foundgine-runtime/src/main/java')) -join [IO.Path]::PathSeparator
    javac -nowarn -encoding utf8 -d $classes -sourcepath $sources (Join-Path $PSScriptRoot 'java/MutationBench.java'); if ($LASTEXITCODE) { throw 'FAILED: Java build' }
    java -cp $classes MutationBench (Join-Path $generated 'sync/mutation-plan.v1.json') (Join-Path $PSScriptRoot 'cases.json') $Out --repeats $Repeats --warmup $Warmup --csharp (Join-Path $Out 'results.json'); if ($LASTEXITCODE) { throw 'FAILED: Java mutation test' }
}
