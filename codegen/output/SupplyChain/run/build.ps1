# Generated. Restores the packages and builds every generated language.
$ErrorActionPreference = 'Stop'
$Here = $PSScriptRoot
Write-Host "== mvn install (restores the Maven packages)"; mvn -B -q -f "$Here/../java/pom.xml" install -DskipTests; if ($LASTEXITCODE) { exit $LASTEXITCODE }
