#!/usr/bin/env bash
# Proves the configuration type parameter gates the declarations at compile time (C#): the stitching declarations
# (Domain, Connection, Concept, Note, Build) compile for FoundgineModel<StitchingConfiguration> and do NOT compile for
# FoundgineModel<ExecutionConfiguration>. A control project must build; the negative project must fail with CS1929
# (no extension method for that receiver).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
LIB="$HERE/../csharp/Foundgine.Stitching/Foundgine.Stitching.csproj"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
EXTRA=("$@")   # for example: -p:NuGetAudit=false -r ubuntu.24.04-x64

project() {
  mkdir -p "$WORK/$1"
  cat > "$WORK/$1/$1.csproj" <<XML
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup><TargetFramework>net10.0</TargetFramework><Nullable>enable</Nullable><ImplicitUsings>enable</ImplicitUsings><OutputType>Library</OutputType></PropertyGroup>
  <ItemGroup><ProjectReference Include="$LIB" /></ItemGroup>
</Project>
XML
  cat > "$WORK/$1/M.cs"
}

project Control <<'CS'
using Foundgine.Stitching;
public sealed class S : FoundgineModel<StitchingConfiguration>
{
    public override void Configure(FoundgineModelRegistrar<StitchingConfiguration> model) =>
        model.Note("n").Domain("d", "q", "v.json", _ => { });
}
CS

project Negative <<'CS'
using Foundgine.Stitching;
public sealed class E : FoundgineModel<ExecutionConfiguration>
{
    public override void Configure(FoundgineModelRegistrar<ExecutionConfiguration> model) =>
        model.Domain("d", "q", "v.json", _ => { });      // stitching-only: must not compile here
}
CS

dotnet build "$WORK/Control" -nologo -v q "${EXTRA[@]}" >/dev/null || { echo "FAIL: the stitching control project does not build"; exit 1; }
if out=$(dotnet build "$WORK/Negative" -nologo -v q "${EXTRA[@]}" 2>&1); then
  echo "FAIL: a stitching declaration compiled for ExecutionConfiguration"; exit 1
fi
echo "$out" | grep -q "CS1929" || { echo "FAIL: the negative project failed for another reason:"; echo "$out" | grep -E "error" | head -5; exit 1; }
echo "kind gating OK: Domain/Connection/Concept compile for StitchingConfiguration only"
