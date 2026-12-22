& (Join-Path $PSScriptRoot "../../run-tests.ps1") -Only "supply-chain-benchmark" @args
exit $LASTEXITCODE
