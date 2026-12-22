& (Join-Path $PSScriptRoot "../../run-tests.ps1") -Only "product-catalog" @args
exit $LASTEXITCODE
