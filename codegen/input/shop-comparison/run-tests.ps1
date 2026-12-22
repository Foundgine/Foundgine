& (Join-Path $PSScriptRoot "../../run-tests.ps1") -Only "shop-comparison" @args
exit $LASTEXITCODE
