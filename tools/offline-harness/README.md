# Offline harness: run the Semantics tests on .NET 8 without NuGet

`run-semantics.sh [filter]` builds `Foundgine.Core` and `Foundgine.Runtime` from source in a scratch copy (default `/tmp/fgh`,
the repo is untouched), compiles YamlDotNet 16.3.0 from its GitHub source tag, replaces xunit and DependencyInjection with
`XunitShim.cs` / `DiShim.cs`, and runs `src/csharp/tests/Foundgine.Semantics.Tests`. Verified (item15-wip27, .NET 8.0.134 from
apt): 584 passed, 0 failed (460 facts, 17 theories, 50 inline rows, plus MemberData rows); a deliberately flipped assertion
gives 583 passed, 1 failed. Scratch-only patches: net10.0 -> net8.0, `IsAotCompatible` removed, `Convert.ToHexStringLower`
rewritten, `System.Threading.Lock` shimmed (`LockShim.cs`). It proves the code and tests behave on net8; it is not a .NET 10 run.

`PROJECT=<name> run-semantics.sh` runs any test project that needs only Core and Runtime (plus xunit). Verified on .NET 8.0.134: Semantics 584/0, Planning 198/0, Configuration 92/0 (reads `src/conformance/configuration`), Intent.Json 10/0, Security.Tests 168/0. The script reads the project's own csproj: `EmbeddedResource` items under `src/conformance` are embedded with the same `LogicalName`, and a `Security.LedgerChild.Tests` reference is built as an exe and exposed through the `LedgerChildDll` assembly metadata, so the real child-process ledger tests run. Security.Tests' reference to `HighAssurance.Postgres` (Npgsql) is a build-order dependency only; no test source uses it, so the harness omits it. Not covered: every project that references `Foundgine.Providers` (InMemory, Sql, Gateway, MCP, Aot, EventStore, Orm, Redis, Postgres.Vector, AgentFramework, GraphQL.HotChocolate, E2E), because Providers needs EF Core, Npgsql, ModelContextProtocol and Microsoft.Extensions.AI from NuGet; and HighAssurance.Tests (Banking fixture).

The notes below are the older ones from before the first compile.

# Offline harness notes (checkpoint 10, unverified in this snapshot)

`DiShim.cs` replaces Microsoft.Extensions.DependencyInjection when NuGet is unreachable.
It compiled cleanly against Foundgine.Runtime (Hosting, Authorization, ControlPlane tool
governance) in the earlier session; it has NOT been re-built since being copied here.

Conformance vectors for Foundgine.Semantics.Tests live in `src/conformance/`
(semantic-query-vectors, warrant-canonicalization, warrant-signatures, delegation-scenarios).
The tests walk up from the binary directory looking for a `conformance/` folder, so a harness
output directory placed at the repo root will not find them (the cause of the earlier
FileNotFoundException). Either run the harness from under `src/`, or set:

    export FOUNDGINE_CONFORMANCE_DIR=$PWD/src/conformance

The real test project uses Microsoft.Extensions.DependencyInjection 10.0.11, so this shim is
only for offline runs; do not reference it from a shipped csproj.

## Blind-written runner (checkpoint 11, UNCOMPILED)

- `XunitShim.cs`: Assert/Fact/Theory/InlineData/MemberData, sized from a static scan of the
  Semantics tests (503 Equal, 158 Throws, 123 Contains, ... 460 Fact, 17 Theory, 50 InlineData, 4 MemberData).
- `Main.cs`: reflection runner; optional substring filter as argv[0]; exit 0 pass / 1 fail / 2 nothing ran.
- `Harness.csproj.template`: starting point only. The Recovery slice needed scratch files
  (`MutationRecovery.cs` patch, `LockShim.cs`) that are not in the repo.

None of these has been through a compiler. Likely first-build issues: overload ambiguity between
`Equal<T>(T,T)` and `Equal<T>(IEnumerable<T>,IEnumerable<T>)` for collection-expression arguments,
`Throws<T>(Action)` versus `Throws<T>(Func<object?>)` for expression-bodied lambdas, and nullable warnings.
