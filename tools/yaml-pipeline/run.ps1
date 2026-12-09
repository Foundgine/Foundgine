$ErrorActionPreference = 'Stop'
$Root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
Set-Location $Root
$Results = if ($env:YAML_PIPELINE_RESULTS_DIR) { $env:YAML_PIPELINE_RESULTS_DIR } else { 'artifacts/yaml-pipeline' }
New-Item -ItemType Directory -Force -Path "$Results/csharp", "$Results/java" | Out-Null

python --version
if ($LASTEXITCODE -ne 0) { throw 'Python 3 is required.' }
dotnet --version
if ($LASTEXITCODE -ne 0) { throw '.NET SDK 10 is required.' }
$mvnVersion = mvn --version
if ($LASTEXITCODE -ne 0) { throw 'Maven is required.' }

python -m venv "$Results/.venv"
if ($LASTEXITCODE -ne 0) { throw 'Could not create YAML pipeline Python environment.' }
$Python = (Resolve-Path "$Results/.venv/Scripts/python.exe").Path
& $Python -m pip install -r tools/yaml-pipeline/requirements.txt
if ($LASTEXITCODE -ne 0) { throw 'Could not install YAML pipeline Python dependencies.' }
& $Python tools/yaml-pipeline/validate_contract.py
if ($LASTEXITCODE -ne 0) { throw 'YAML contract preflight failed.' }

$dotnetMajor = [int]((dotnet --version).Split('.')[0])
if ($dotnetMajor -ne 10) { throw ".NET SDK 10 is required; found $(dotnet --version)." }
dotnet test src/csharp/tests/Foundgine.Configuration.Tests/Foundgine.Configuration.Tests.csproj `
  --configuration Release `
  --logger 'trx;LogFileName=foundgine-yaml-csharp.trx' `
  --results-directory "$Results/csharp"
if ($LASTEXITCODE -ne 0) { throw 'C# YAML configuration tests failed.' }
dotnet test src/csharp/samples/Foundgine.SupplyChain.Advanced/Semantic/Tests/Foundgine.SupplyChain.Advanced.Tests.csproj `
  --configuration Release `
  --logger 'trx;LogFileName=foundgine-yaml-advanced-csharp.trx' `
  --results-directory "$Results/csharp"
if ($LASTEXITCODE -ne 0) { throw 'C# Advanced Supply Chain YAML tests failed.' }
dotnet run --project src/enterprise/foundgine/tests/Foundgine.Workflow.CompilerChecks/Foundgine.Workflow.CompilerChecks.csproj `
  --configuration Release
if ($LASTEXITCODE -ne 0) { throw 'Enterprise workflow YAML model checks failed.' }
$WorkflowOutput = Join-Path $Results 'enterprise-workflow'
dotnet run --project src/enterprise/foundgine/tools/GenerateWorkflowMetadata/GenerateWorkflowMetadata.csproj `
  --configuration Release -- $WorkflowOutput
if ($LASTEXITCODE -ne 0) { throw 'YAML-backed enterprise workflow metadata generation failed.' }

$javaVersion = (java -XshowSettings:properties -version 2>&1 | Select-String 'java.specification.version').ToString().Split('=')[-1].Trim()
if ($javaVersion -ne '27') { throw "Java 27 is required; found $javaVersion." }
mvn -f src/java/pom.xml --batch-mode --no-transfer-progress --errors `
  -Drevision=3.4.6 -pl foundgine-runtime,samples/foundgine-supply-chain-advanced -am `
  "-Dtest=FoundgineYaml*Test,YamlConfigurationTest" -Dsurefire.failIfNoSpecifiedTests=false test
if ($LASTEXITCODE -ne 0) { throw 'Java YAML runtime tests failed.' }

& $Python tools/yaml-pipeline/verify_reports.py --csharp "$Results/csharp" --java-root src/java
if ($LASTEXITCODE -ne 0) { throw 'YAML pipeline report verification failed.' }
Write-Host "YAML pipeline passed. Reports: $Results" -ForegroundColor Green
