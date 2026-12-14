# Generated. Starts SupplyChain locally: infrastructure, topics, build, owner write APIs, then the stitching worker (and its mutation endpoint when mutations are declared).
#   ./up.ps1 [-NoBuild]     logs: run/logs/<service>.log     stop: ./down.ps1
param([switch]$NoBuild)
$ErrorActionPreference = 'Stop'
$Here = $PSScriptRoot
Set-Location $Here
. ./env.ps1
docker compose up -d --wait; if ($LASTEXITCODE) { exit $LASTEXITCODE }
Write-Host '== Kafka topics'
function New-Topic($name, $parts, $rf, [string[]]$cfg) {
  $args = @('compose','exec','-T','kafka','/opt/kafka/bin/kafka-topics.sh','--bootstrap-server','localhost:9092','--create','--if-not-exists','--topic',$name,'--partitions',$parts,'--replication-factor',$rf)
  foreach ($c in $cfg) { $args += @('--config', $c) }
  docker @args | Out-Null
}
New-Topic "foundgine.api.compliance-api.events" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.compliance-api.events.dlq" 1 1 @("cleanup.policy=delete","retention.ms=1209600000")
New-Topic "foundgine.api.compliance-api.runtime" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.logistics-api.events" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.logistics-api.events.dlq" 1 1 @("cleanup.policy=delete","retention.ms=1209600000")
New-Topic "foundgine.api.logistics-api.runtime" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.procurement-api.events" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.procurement-api.events.dlq" 1 1 @("cleanup.policy=delete","retention.ms=1209600000")
New-Topic "foundgine.api.procurement-api.runtime" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.supplier-health-api.events" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.supplier-health-api.runtime" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
if (-not $NoBuild) { & ./build.ps1 }
New-Item -ItemType Directory -Force logs, pids | Out-Null
function Start-Svc($id, [scriptblock]$cmd) {
  Write-Host "== starting $id"
  $p = Start-Process pwsh -ArgumentList '-NoProfile','-Command',$cmd.ToString() -RedirectStandardOutput "logs/$id.log" -RedirectStandardError "logs/$id.err.log" -PassThru -WindowStyle Hidden
  $p.Id | Set-Content "pids/$id.pid"
}
function Wait-Port($port) { foreach ($i in 1..60) { if (Test-NetConnection 127.0.0.1 -Port $port -InformationLevel Quiet -WarningAction SilentlyContinue) { return }; Start-Sleep 1 }; throw "port $port did not open; see logs/" }
Start-Svc procurement-api { mvn -B -q -f "./../java/pom.xml" -pl services/procurement-api exec:java }
Start-Svc logistics-api { mvn -B -q -f "./../java/pom.xml" -pl services/logistics-api exec:java }
Start-Svc compliance-api { mvn -B -q -f "./../java/pom.xml" -pl services/compliance-api exec:java }
Wait-Port 4861
Wait-Port 4862
Wait-Port 4863
Start-Svc supplier-health-api { mvn -B -q -f "./../java/pom.xml" -pl services/supplier-health-api exec:java "-Dexec.args=worker --temporal $env:FOUNDGINE_TEMPORAL" }


Write-Host "up: owner APIs procurement-api:4861, logistics-api:4862, compliance-api:4863; Temporal UI http://localhost:8851"
