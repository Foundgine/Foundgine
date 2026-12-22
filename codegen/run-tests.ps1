param(
    [string[]]$Only = @(),
    [switch]$SkipDotNet,
    [switch]$SkipJava
)
$ErrorActionPreference = 'Stop'
$Repo = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$Output = Join-Path $PSScriptRoot 'output'
$Names = @('Customer360','coffee-beanery','high-assurance-banking','mapping-benchmark','product-catalog','shop-comparison','supply-chain','supply-chain-benchmark')
if ($Only.Count -gt 0) { $Names = @($Names | Where-Object { $Only -contains $_ }) }
$Failed = [System.Collections.Generic.List[string]]::new()
function Invoke-Step([string]$Name, [scriptblock]$Action) {
    Write-Host "`n== $Name" -ForegroundColor Cyan
    try { & $Action; if ($LASTEXITCODE -ne 0) { throw "exit code $LASTEXITCODE" } }
    catch { Write-Host "FAIL: $Name - $_" -ForegroundColor Red; $Failed.Add($Name) }
}
foreach ($Name in $Names) {
    $Dir = Join-Path $Output $Name
    if (-not (Test-Path $Dir)) { Write-Host "SKIP $Name (no generated output)"; continue }
    if (-not $SkipDotNet) {
        if ($Name -eq 'Customer360') {
            Invoke-Step "$Name / C# federation tests" { dotnet test (Join-Path $Dir 'csharp/shared/Foundgine.Federation.Tests/Foundgine.Federation.Tests.csproj') }
            Invoke-Step "$Name / C# scenario tests" { dotnet run --project (Join-Path $Dir 'tests/csharp/ScenarioTests.csproj') }
        } else {
            Invoke-Step "$Name / C# contract tests" { dotnet run --project (Join-Path $Dir 'tests/csharp/ScenarioTests.csproj') }
        }
    }
    if (-not $SkipJava) {
        if ($Name -eq 'Customer360') {
            Write-Host "BLOCKED $Name / Java scenario tests: ScenarioTests.java has no generated Java test-project/Maven wiring to compile it against src/federation/java and the generated catalog."
            $Failed.Add("$Name / Java scenario tests (missing Java federation project)")
        } else {
            Invoke-Step "$Name / Java contract tests" {
                $Classes = Join-Path $Dir 'tests/java/classes'
                if (Test-Path $Classes) { Remove-Item -Recurse -Force $Classes }
                New-Item -ItemType Directory -Force -Path $Classes | Out-Null
                $Sources = @(Get-ChildItem (Join-Path $Dir 'java') -Filter '*.java' -Recurse | ForEach-Object { $_.FullName })
                $Sources += (Join-Path $Dir 'tests/java/ScenarioTests.java')
                & javac -d $Classes @Sources
                if ($LASTEXITCODE -ne 0) { throw "javac exit code $LASTEXITCODE" }
                $TestSource = Get-Content (Join-Path $Dir 'tests/java/ScenarioTests.java') -Raw
                $Package = [regex]::Match($TestSource, 'package\s+([\w.]+);').Groups[1].Value
                & java -cp $Classes "$Package.ScenarioTests"
            }
        }
    }
}
if ($Failed.Count -gt 0) {
    Write-Host "`nFAILED: $($Failed -join '; ')" -ForegroundColor Red
    exit 1
}
Write-Host "`nAll selected generated tests passed." -ForegroundColor Green
