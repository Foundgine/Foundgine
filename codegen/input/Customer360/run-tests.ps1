& (Join-Path $PSScriptRoot "../../run-tests.ps1") -Only "Customer360" @args
exit $LASTEXITCODE
