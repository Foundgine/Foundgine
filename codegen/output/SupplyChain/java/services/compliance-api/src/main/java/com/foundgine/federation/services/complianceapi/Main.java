package com.foundgine.federation.services.complianceapi;

import com.foundgine.federation.FederationCli;
import com.foundgine.federation.GeneratedPaths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Owner write API of compliance-api (domain 'compliance', asset 'compliance-postgres'), generated from services.yaml. */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        var forwarded = new ArrayList<String>(List.of("api", GeneratedPaths.definitions(), "--service", "compliance-api"));
        var given = Arrays.asList(args);
        if (!given.contains("--port")) forwarded.addAll(List.of("--port", "4863"));
        forwarded.addAll(given);
        FederationCli.main(forwarded.toArray(String[]::new));
    }
}
