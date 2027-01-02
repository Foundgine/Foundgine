# foundgine-supply-chain-advanced-yaml

Java host for the Advanced Supply Chain domain declared **entirely in YAML**. The YAML files are **not copied**: the Maven build
packages them from `codegen/input/supply-chain/definitions/`, so the .NET and Java hosts compile the same contract.
The original [`foundgine-supply-chain-advanced`](../foundgine-supply-chain-advanced/README.md) sample is unchanged.

## The ported Advanced sample

This module also holds the full Advanced sample, documented in [ADVANCED-README.md](ADVANCED-README.md). It is a copy of the original Advanced sample under its own namespace and artifact names, so the two can be compared; the original is still in place. The sections below describe the thin YAML-only host, which on its own opens no database connection.

The copy still compiles the `advanced.yaml` overlay and keeps its hand-written persistence, authorization and API code. It is not generated from `yaml-only.yaml`. Only the semantic and authorization configuration classes are generated. Change behaviour in both samples together.

## What the YAML declares and its limits

See the [.NET sample README](../../../csharp/samples/Foundgine.SupplyChain.Advanced.Yaml/README.md): 17 models (Product has v1 and v2),
34 relationships, the PostgreSQL asset, DB bindings, 27 operations and read-security requirements. The same limits apply here: nothing
opens a database connection, `supplychain-postgres` is a reference the host must resolve, and the `same-tenant` policy must be registered
by the host.

## What the host does

`SupplyChainYamlHost` loads the contract from the classpath (`/foundgine/yaml-only.yaml`), runs the existing runtime compilers
(activation plan, integration plan, semantic model, integration metadata) and registers the results in the ordinary `MetadataRegistry`
and `FoundgineModelCatalog`. Product v1 or v2 is selected explicitly; there is no fallback. `SupplyChainYamlMain` prints a summary.
It mirrors `SupplyChainYamlHost.cs` and `Program.cs` in the .NET sample.

## Checking the YAML without .NET or Java

`python3 tools/check-advanced-yaml-sample.py` (needs `pyyaml` and `jsonschema`) from the repository root. It is a drift check, not a
replacement for the tests below.

## Run

```bash
cd src/java
mvn -pl samples/foundgine-supply-chain-advanced-yaml -am test
# Summary for Product v2 (argument is 1 or 2; default 1; anything else fails). Needs the modules installed first:
mvn -q -DskipTests install
mvn -q -pl samples/foundgine-supply-chain-advanced-yaml exec:java \
  -Dexec.mainClass=com.foundgine.samples.supplychain.advanced.yaml.SupplyChainYamlMain -Dexec.args=2
```

The `exec:java` command has not been run (no Maven in the authoring environment).
