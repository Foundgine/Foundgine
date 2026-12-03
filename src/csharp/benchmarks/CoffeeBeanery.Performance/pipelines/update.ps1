$ErrorActionPreference = "Stop"

$ComposeFile = Join-Path $PSScriptRoot "../compose/update.yml"
$RunId = "{0}-{1}" -f $PID, ([Guid]::NewGuid().ToString("N").Substring(0, 8))
$ProjectName = "coffeebeanery-update-$RunId"

$Succeeded = $false

Write-Host ""
Write-Host "============================================"
Write-Host " CoffeeBeanery Update benchmark"
Write-Host "============================================"
Write-Host ""

try {
    docker compose -p $ProjectName -f $ComposeFile up -d --build

    if ($LASTEXITCODE -ne 0) {
        throw "Failed to start update benchmark environment."
    }

    docker compose -p $ProjectName -f $ComposeFile wait loader
    if ($LASTEXITCODE -ne 0) {
        throw "Failed while waiting for benchmark loader."
    }

    $code = docker inspect -f '{{.State.ExitCode}}' "${ProjectName}-loader-1"
    if ($LASTEXITCODE -ne 0 -or $null -eq $code -or $code -eq "") {
        throw "Could not retrieve benchmark loader exit code."
    }

    $ExitCode = [int]$code

    if ($ExitCode -ne 0) {
        throw "Benchmark loader failed with exit code $ExitCode."
    }

    $Succeeded = $true
    exit 0
}
catch {
    Write-Host ""
    Write-Host "Benchmark failed: $_" -ForegroundColor Red
    Write-Host ""
    Write-Host "Collecting Compose status and logs..."

    docker compose -p $ProjectName -f $ComposeFile ps -a
    docker compose -p $ProjectName -f $ComposeFile logs --no-color

    throw
}
finally {
    if ($Succeeded) {
        Write-Host ""
        Write-Host "Benchmark completed. Cleaning up..."
        docker compose -p $ProjectName -f $ComposeFile down -v --remove-orphans
    }
    else {
        Write-Host ""
        Write-Host "Benchmark environment preserved for investigation."
        Write-Host "Project: $ProjectName"
        Write-Host "Compose file: $ComposeFile"
        Write-Host "Clean up manually after investigation with:"
        Write-Host "docker compose -p $ProjectName -f `"$ComposeFile`" down -v --remove-orphans"
    }
}