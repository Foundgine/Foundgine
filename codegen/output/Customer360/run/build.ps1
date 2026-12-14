# Generated. Restores the packages and builds every generated language.
$ErrorActionPreference = 'Stop'
$Here = $PSScriptRoot
Write-Host "== dotnet build (restores the NuGet packages)"; dotnet build "$Here/../csharp/Customer360.slnx" -nologo -v q; if ($LASTEXITCODE) { exit $LASTEXITCODE }
