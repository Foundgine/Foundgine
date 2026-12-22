& (Join-Path $PSScriptRoot "../../run-tests.ps1") -Only "high-assurance-banking" @args
exit $LASTEXITCODE
