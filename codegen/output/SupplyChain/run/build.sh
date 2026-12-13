#!/bin/sh
# Generated. Restores the packages and builds every generated language.
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
echo "== mvn install (restores the Maven packages)"; mvn -B -q -f "$HERE/../java/pom.xml" install -DskipTests
echo "== dotnet build (restores the NuGet packages)"; dotnet build "$HERE/../csharp/SupplyChain.slnx" -nologo -v q
