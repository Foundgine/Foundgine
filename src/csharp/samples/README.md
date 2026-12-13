# C# Samples

## Supply Chain learning path

The Advanced YAML definition is shared by Java and .NET and has one canonical home: [`../../samples/supply-chain/definitions`](../../../codegen/samples/supply-chain/definitions). Language-specific sample folders contain hosts and tests only.

- [`Foundgine.SupplyChain`](Foundgine.SupplyChain/README.md) — starter: one application, fluent semantic model, EF Core persistence, PostgreSQL, MCP.
- [`Foundgine.SupplyChain.Advanced`](Foundgine.SupplyChain.Advanced/README.md) — advanced semantic/security proving ground with MCP, tests, retrieval and agent tooling.
- [`Foundgine.SupplyChain.Advanced.Yaml`](Foundgine.SupplyChain.Advanced.Yaml/README.md) — the same domain declared entirely in YAML with a thin host.

## Extension integration sketch

- [`Foundgine.Extensions.Temporal`](Foundgine.Extensions.Temporal/README.md) — API + worker integration sketches for Temporal workflows and Keycloak-backed warrants. **Not a standalone runnable sample yet**; host registrations are placeholders.

Provider gateway samples are maintained with the provider projects in [`Foundgine.Providers/Samples`](../Foundgine.Providers/Samples/README.md).
