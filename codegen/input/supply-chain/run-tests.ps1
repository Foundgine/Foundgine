& (Join-Path $PSScriptRoot "../../run-tests.ps1") -Only "supply-chain" @args
exit $LASTEXITCODE
