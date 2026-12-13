# Generated. Stops the services started by up.ps1 and the infrastructure. -Volumes also deletes the databases and topics.
param([switch]$Volumes)
Set-Location $PSScriptRoot
Get-ChildItem pids/*.pid -ErrorAction SilentlyContinue | ForEach-Object { Stop-Process -Id ([int](Get-Content $_)) -Force -ErrorAction SilentlyContinue; Remove-Item $_ }
if ($Volumes) { docker compose down -v } else { docker compose down }
