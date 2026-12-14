#!/bin/sh
# Generated. Restores the packages and builds every generated language.
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
echo "== dotnet build (restores the NuGet packages)"; dotnet build "$HERE/../csharp/Customer360.slnx" -nologo -v q
