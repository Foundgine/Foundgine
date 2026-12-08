# foundgine-supply-chain-advanced-yaml

Java host for the Advanced Supply Chain domain declared entirely in YAML. The YAML files are **not copied**: the Maven build
packages them from `src/csharp/samples/Foundgine.SupplyChain.Advanced.Yaml/`, so the .NET and Java hosts compile the same contract.
The original [`foundgine-supply-chain-advanced`](../foundgine-supply-chain-advanced/README.md) sample is unchanged.

See the [.NET sample README](../../../csharp/samples/Foundgine.SupplyChain.Advanced.Yaml/README.md) for what the YAML declares and its limits.
`SupplyChainYamlHost` loads the contract and runs the existing runtime compilers; `SupplyChainYamlMain` prints a summary.

```bash
cd src/java
mvn -pl samples/foundgine-supply-chain-advanced-yaml -am test
```
