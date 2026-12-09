package com.foundgine.samples.supplychain.advanced.yaml;

import java.util.Comparator;

/** Thin host: load the YAML contract, compile it, print what it declares. */
public final class SupplyChainYamlMain {
    private SupplyChainYamlMain() {}

    public static void main(String[] args) {
        int version = 1;
        if (args.length > 0) {
            try {
                version = Integer.parseInt(args[0]);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Product version must be 1 or 2, got '" + args[0] + "'.", e);
            }
        }
        var contract = SupplyChainYamlHost.compile(version);
        System.out.println("Domain       : " + contract.activation().domainName() + " " + contract.activation().domainVersion());
        System.out.println("Fingerprint  : " + contract.compilation().fingerprint());
        System.out.println("Product      : v" + version);
        System.out.println("Entities     : " + contract.semanticModel().entities().size());
        System.out.println("Relationships: " + contract.semanticModel().entities().stream()
                .mapToInt(entity -> entity.relationships().size()).sum());
        System.out.println("DB sources   : " + contract.integration().databaseSources().size());
        System.out.println("Operations   : " + contract.integration().operations().size());
        contract.semanticModel().entities().stream()
                .sorted(Comparator.comparing(entity -> entity.name()))
                .forEach(entity -> System.out.printf("  %-24s %2d fields  %2d relationships%n",
                        entity.name(), entity.fields().size(), entity.relationships().size()));
    }
}
