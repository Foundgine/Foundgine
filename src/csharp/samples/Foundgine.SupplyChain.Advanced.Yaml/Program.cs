using Foundgine.SupplyChain.Advanced.Yaml;

// Thin host: load the YAML contract, compile it, print what it declares.
// Product contract version: 1 (default) or 2. A non-numeric argument is an error, not a silent fallback.
var version = args.Length == 0 ? 1
    : int.TryParse(args[0], out var parsed) ? parsed
    : throw new ArgumentException($"Product version must be 1 or 2, got '{args[0]}'.");
var contract = SupplyChainYamlHost.Compile(version);

Console.WriteLine($"Domain       : {contract.Activation.DomainName} {contract.Activation.DomainVersion}");
Console.WriteLine($"Fingerprint  : {contract.Compilation.Fingerprint}");
Console.WriteLine($"Product      : v{version}");
Console.WriteLine($"Entities     : {contract.SemanticModel.Entities.Count}");
Console.WriteLine($"Relationships: {contract.SemanticModel.Entities.Sum(entity => entity.Relationships.Count)}");
Console.WriteLine($"DB sources   : {contract.Integration.DatabaseSources.Count}");
Console.WriteLine($"Operations   : {contract.Integration.Operations.Count}");
foreach (var entity in contract.SemanticModel.Entities.OrderBy(entity => entity.Name, StringComparer.Ordinal))
    Console.WriteLine($"  {entity.Name,-24} {entity.Fields.Count,2} fields  {entity.Relationships.Count,2} relationships");
