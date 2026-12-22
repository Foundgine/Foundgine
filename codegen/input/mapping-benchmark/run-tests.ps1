& (Join-Path $PSScriptRoot "../../run-tests.ps1") -Only "mapping-benchmark" @args
exit $LASTEXITCODE
