# Generated. Starts Customer360 locally: infrastructure, topics, build, owner write APIs, then the stitching worker (and its mutation endpoint when mutations are declared).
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
New-Topic "foundgine.api.commerce-api.events" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.commerce-api.runtime" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.crm-api.events" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.crm-api.events.dlq" 1 1 @("cleanup.policy=delete","retention.ms=1209600000")
New-Topic "foundgine.api.crm-api.runtime" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.customer-health-api.events" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.customer-health-api.runtime" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.finance-api.events" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.finance-api.events.dlq" 1 1 @("cleanup.policy=delete","retention.ms=1209600000")
New-Topic "foundgine.api.finance-api.runtime" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.support-api.events" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
New-Topic "foundgine.api.support-api.events.dlq" 1 1 @("cleanup.policy=delete","retention.ms=1209600000")
New-Topic "foundgine.api.support-api.runtime" 3 1 @("cleanup.policy=delete","retention.ms=604800000")
if (-not $NoBuild) { & ./build.ps1 }
New-Item -ItemType Directory -Force logs, pids | Out-Null
function Start-Svc($id, [scriptblock]$cmd) {
  Write-Host "== starting $id"
  $p = Start-Process pwsh -ArgumentList '-NoProfile','-Command',$cmd.ToString() -RedirectStandardOutput "logs/$id.log" -RedirectStandardError "logs/$id.err.log" -PassThru -WindowStyle Hidden
  $p.Id | Set-Content "pids/$id.pid"
}
function Wait-Port($port) { foreach ($i in 1..60) { if (Test-NetConnection 127.0.0.1 -Port $port -InformationLevel Quiet -WarningAction SilentlyContinue) { return }; Start-Sleep 1 }; throw "port $port did not open; see logs/" }
Start-Svc crm-api { mvn -B -q -f "./../java/pom.xml" -pl services/crm-api exec:java }
Start-Svc finance-api { mvn -B -q -f "./../java/pom.xml" -pl services/finance-api exec:java }
Start-Svc commerce-api { mvn -B -q -f "./../java/pom.xml" -pl services/commerce-api exec:java }
Start-Svc support-api { mvn -B -q -f "./../java/pom.xml" -pl services/support-api exec:java }
Wait-Port 4811
Wait-Port 4812
Wait-Port 4814
Wait-Port 4813
Start-Svc customer-health-api { mvn -B -q -f "./../java/pom.xml" -pl services/customer-health-api exec:java "-Dexec.args=worker --temporal $env:FOUNDGINE_TEMPORAL" }
Start-Svc customer-health-api-mutations { mvn -B -q -f "./../java/pom.xml" -pl services/customer-health-api exec:java "-Dexec.args=mutations --port 4819 --temporal $env:FOUNDGINE_TEMPORAL" }
Wait-Port 4819
Write-Host "up: owner APIs crm-api:4811, finance-api:4812, commerce-api:4814, support-api:4813; mutations http://localhost:4819/api/mutations; Temporal UI http://localhost:8801"
