package com.foundgine.federation.services.logisticsapi;

import com.foundgine.federation.FederationCli;
import com.foundgine.federation.GeneratedPaths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Owner write API of logistics-api (domain 'logistics', asset 'logistics-postgres'), generated from services.yaml. */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        var forwarded = new ArrayList<String>(List.of("api", GeneratedPaths.definitions(), "--service", "logistics-api"));
        var given = Arrays.asList(args);
        if (!given.contains("--port")) forwarded.addAll(List.of("--port", "4862"));
        forwarded.addAll(given);
        FederationCli.main(forwarded.toArray(String[]::new));
    }
}
