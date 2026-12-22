& (Join-Path $PSScriptRoot "../../run-tests.ps1") -Only "coffee-beanery" @args
exit $LASTEXITCODE
