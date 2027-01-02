# Foundgine.SupplyChain.Advanced.Yaml

The Advanced Supply Chain domain declared **entirely in YAML**, with a thin .NET host. The original
[`Foundgine.SupplyChain.Advanced`](../Foundgine.SupplyChain.Advanced/README.md) sample is unchanged; this one is a separate project.

What the YAML declares (`codegen/input/supply-chain/definitions/`): 17 models (Product has v1 and v2), every property with
type, nullability and classification, entity and relationship aliases with weights, 34 relationships with join properties,
dimensions and measures, the PostgreSQL asset, DB bindings (table, key, column mappings), 27 operations (timeout, retry, required
claims) and read-security requirements (`tenantRequired`, claims, `policyRef`) for the tenant-owned models.

What the host does (`SupplyChainYamlHost.cs`): loads the embedded YAML, runs the existing compilers (activation plan, integration plan,
semantic model, integration metadata) and registers the results in the ordinary `MetadataRegistry` and `FoundgineModelCatalog`.
Product v1 or v2 is selected explicitly; there is no fallback.

## The ported Advanced sample

`Semantic/`, `Agent/` and `Database/` hold the full Advanced sample, documented in [ADVANCED-README.md](ADVANCED-README.md). It is a copy of the original Advanced sample under its own namespace and artifact names, so the two can be compared; the original is still in place. The sections below describe the YAML-first host, which on its own opens no database connection.

The host compiles `advanced.yaml` directly. The complete C# domain records are generated from that root and linked from `codegen/output/supply-chain/targets/domain-yaml`; the Java counterpart compiles the generated contract entities from `codegen/output/supply-chain/java`. Persistence providers, transport adapters and application-specific workflows remain host code.

## Limits (by design of the v1 YAML contract)

- `dimensions`, `measures`, operation declarations and security declarations are validated and carried in the normalized plan/metadata, but
  the semantic-model compiler does not turn dimensions/measures into field capabilities or constraints.
- YAML fields use the compiler's scalar types (`int32`, `decimal`, ...). The original sample maps typed ids (`ProductId`, ...) with host property types; this one does not.
- Nothing here opens a database connection or executes an operation. `supplychain-postgres` is a reference the host must resolve; the authorization
  policy named `same-tenant` must be registered by the host. Compiling successfully does not prove either exists.
- `codegen/input/supply-chain/reference/schema.sql` creates the 17 tables the YAML maps (generated from the YAML; checked to parse as PostgreSQL, not executed). It is not the Java Advanced Flyway schema: that one's `suppliers` and `purchase_orders` use different columns, so give this sample its own database or schema. No seed data is shipped. Table names match the Advanced sample's persistence mappings.

## Checking the YAML without .NET or Java

`python3 tools/check-advanced-yaml-sample.py` (needs `pyyaml` and `jsonschema`) validates the merged YAML against the v1 JSON Schema, re-checks the
semantic rules and confirms `codegen/input/supply-chain/reference/schema.sql` declares exactly the tables and columns the YAML maps. It is a drift check, not a replacement for the compiler tests below.

## Java counterpart

[`foundgine-supply-chain-advanced-yaml`](../../../java/samples/foundgine-supply-chain-advanced-yaml/README.md) is the Java host for this same contract.
The YAML lives only in `codegen/input/supply-chain/definitions/`: the Maven build packages these files, so both hosts compile identical input and must report the same
fingerprint, entity count (17), relationship count (34), database sources (17) and operations (27). The two hosts and their test suites
mirror each other one to one (`SupplyChainYamlHost`, `Program`/`SupplyChainYamlMain`, `SupplyChainYamlTests`/`SupplyChainYamlTest`).
Change the YAML or a host behaviour in both places together.

## Run

```bash
cd src/csharp
dotnet run --project samples/Foundgine.SupplyChain.Advanced.Yaml -- 2   # Product v2 (argument is 1 or 2; default 1; anything else fails)
dotnet test samples/Foundgine.SupplyChain.Advanced.Yaml/Tests/Foundgine.SupplyChain.Advanced.Yaml.Tests.csproj
```
