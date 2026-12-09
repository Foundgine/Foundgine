#!/usr/bin/env bash
# Builds and runs Foundgine.Semantics.Tests offline on a .NET 8 SDK (no NuGet): Core and Runtime are compiled from source,
# YamlDotNet 16.3.0 from its GitHub source tag, and xunit/DependencyInjection are replaced by XunitShim.cs / DiShim.cs.
# Everything happens in a scratch copy (WORK, default /tmp/fgh): the repo is not modified.
#   [PROJECT=Foundgine.Planning.Tests] tools/offline-harness/run-semantics.sh [substringFilter]
# PROJECT (default Foundgine.Semantics.Tests) is a test project under src/csharp/tests that needs only Core and Runtime.
# Scratch-copy patches (see the comments): net10.0 -> net8.0, IsAotCompatible removed, Convert.ToHexStringLower rewritten.
# Needs: dotnet 8 SDK (apt: dotnet-sdk-8.0), curl, tar, network access to codeload.github.com for the YamlDotNet sources.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"; REPO="$(cd "$HERE/../.." && pwd)"
PROJECT="${PROJECT:-Foundgine.Semantics.Tests}"; WORK="${WORK:-/tmp/fgh}"; export DOTNET_CLI_TELEMETRY_OPTOUT=1 DOTNET_NOLOGO=1 DOTNET_SYSTEM_GLOBALIZATION_INVARIANT=1
rm -rf "$WORK/src" "$WORK/rt" "$WORK/tests" "$WORK/out"; mkdir -p "$WORK/src" "$WORK/rt" "$WORK/tests"
if [ ! -d "$WORK/yd/YamlDotNet-16.3.0/YamlDotNet" ]; then
  mkdir -p "$WORK/yd"; curl -sSL -m 120 -o "$WORK/yd.tgz" https://codeload.github.com/aaubry/YamlDotNet/tar.gz/refs/tags/v16.3.0
  tar xzf "$WORK/yd.tgz" -C "$WORK/yd"
fi
YD="$WORK/yd/YamlDotNet-16.3.0/YamlDotNet"
cp "$REPO/Directory.Build.props" "$WORK/Directory.Build.props"; sed -i "s/net10.0/net8.0/" "$WORK/Directory.Build.props"   # ImplicitUsings, Nullable, LangVersion
cp -r "$REPO/src/csharp" "$WORK/src/csharp"; find "$WORK/src" \( -name bin -o -name obj \) -prune -exec rm -rf {} +
S="$WORK/src/csharp"
sed -i 's/net10.0/net8.0/;/IsAotCompatible/d' "$S/Foundgine.Core/Foundgine.Core.csproj"
grep -rl "Convert.ToHexStringLower" "$S/Foundgine.Core" "$S/Foundgine.Runtime" --include=*.cs | xargs -r sed -i -E 's/Convert\.ToHexStringLower\(([^;]*)\)/Convert.ToHexString(\1).ToLowerInvariant()/'
cp "$HERE/DiShim.cs" "$HERE/LockShim.cs" "$WORK/rt/"; cp "$HERE/Main.cs" "$HERE/XunitShim.cs" "$WORK/tests/"
COMMON='<ImplicitUsings>enable</ImplicitUsings><Nullable>enable</Nullable><LangVersion>latest</LangVersion><EnableDefaultCompileItems>false</EnableDefaultCompileItems><TreatWarningsAsErrors>false</TreatWarningsAsErrors><InvariantGlobalization>true</InvariantGlobalization><NoWarn>$(NoWarn);CS1591;CS8618;CS8625;CS0436;CS1573;CS1572;CS1587;CS1570;CS1574;CS1580;CS1584;CS1658;CS8981;CS0618;CS0168;CS0219;CS0649;CS0169</NoWarn>'
cat > "$WORK/rt/Foundgine.Runtime.csproj" <<XML
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup><TargetFramework>net8.0</TargetFramework><AssemblyName>Foundgine.Runtime</AssemblyName><RootNamespace>Foundgine.Runtime</RootNamespace>$COMMON</PropertyGroup>
  <ItemGroup>
    <Compile Include="DiShim.cs;LockShim.cs" />
    <ProjectReference Include="$S/Foundgine.Core/Foundgine.Core.csproj" />
    <Compile Include="$S/Foundgine.Runtime/**/*.cs" Exclude="$S/Foundgine.Runtime/obj/**;$S/Foundgine.Runtime/bin/**" />
    <Compile Include="$YD/**/*.cs" Exclude="$YD/Properties/**;$YD/obj/**;$YD/bin/**" />
  </ItemGroup>
</Project>
XML
# Extras some test projects need (generic, read from the project's own csproj):
#  - EmbeddedResource items that point at src/conformance are re-pointed at the repo and embedded with the same LogicalName.
#  - A LedgerChild reference (Security.Tests) is built as an exe from the same sources and located through the LedgerChildDll
#    assembly metadata, as the real csproj does. Its Runtime reference is the harness Runtime project.
TCSPROJ="$REPO/src/csharp/tests/$PROJECT/$PROJECT.csproj"
EMB="$(grep -E 'EmbeddedResource Include="[^"]*conformance/' "$TCSPROJ" | sed -E "s#Include=\"(\.\./)+conformance/#Include=\"$REPO/src/conformance/#" || true)"
CHILDATTR=""
if grep -q 'Foundgine.Security.LedgerChild.Tests' "$TCSPROJ"; then
  CHILD="Foundgine.Security.LedgerChild.Tests"; mkdir -p "$WORK/child"
  cat > "$WORK/child/$CHILD.csproj" <<XML
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup><OutputType>Exe</OutputType><TargetFramework>net8.0</TargetFramework>$COMMON</PropertyGroup>
  <ItemGroup>
    <Compile Include="$S/tests/$CHILD/Program.cs" />
    <ProjectReference Include="$WORK/rt/Foundgine.Runtime.csproj" />
    <ProjectReference Include="$S/Foundgine.Core/Foundgine.Core.csproj" />
  </ItemGroup>
</Project>
XML
  (cd "$WORK/child" && dotnet build -p:NuGetAudit=false -o "$WORK/child/out" 2>&1 | grep -E "error|Build succeeded" | sed 's/ \[.*//' | sort -u)
  CHILDATTR="<AssemblyAttribute Include=\"System.Reflection.AssemblyMetadataAttribute\"><_Parameter1>LedgerChildDll</_Parameter1><_Parameter2>$WORK/child/out/$CHILD.dll</_Parameter2></AssemblyAttribute>"
fi
cat > "$WORK/tests/$PROJECT.csproj" <<XML
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup><OutputType>Exe</OutputType><TargetFramework>net8.0</TargetFramework><StartupObject>HarnessMain</StartupObject><AssemblyName>$PROJECT</AssemblyName>$COMMON</PropertyGroup>
  <ItemGroup>
    <Compile Include="Main.cs;XunitShim.cs" />
    <ProjectReference Include="$WORK/rt/Foundgine.Runtime.csproj" />
    <ProjectReference Include="$S/Foundgine.Core/Foundgine.Core.csproj" />
    <Compile Include="$S/tests/$PROJECT/**/*.cs" Exclude="$S/tests/$PROJECT/obj/**;$S/tests/$PROJECT/bin/**" />
    $EMB
    $CHILDATTR
  </ItemGroup>
</Project>
XML
[ -d "$REPO/src/conformance/configuration" ] && mkdir -p "$WORK/out" && cp -r "$REPO/src/conformance/configuration" "$WORK/out/configuration"   # Configuration.Tests reads it from the output dir
# Built from $WORK: it has the net8 copy of Directory.Build.props above and no global.json (which pins SDK 10).
(cd "$WORK/tests" && dotnet build -p:NuGetAudit=false -o "$WORK/out" 2>&1 | grep -E "error|Build succeeded" | sed 's/ \[.*//' | sort -u)
FOUNDGINE_CONFORMANCE_DIR="$REPO/src/conformance" dotnet "$WORK/out/$PROJECT.dll" "$@"
