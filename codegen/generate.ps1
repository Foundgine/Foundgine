# Regenerate everything:  ./codegen/generate.ps1        Verify only:  ./codegen/generate.ps1 --check
$ErrorActionPreference = 'Stop'
$py = (Get-Command python3 -ErrorAction SilentlyContinue) ?? (Get-Command python)
& $py.Source (Join-Path $PSScriptRoot 'generate.py') @args
exit $LASTEXITCODE
