package com.foundgine.federation.services.procurementapi;

import com.foundgine.federation.FederationCli;
import com.foundgine.federation.GeneratedPaths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Owner write API of procurement-api (domain 'procurement', asset 'procurement-postgres'), generated from services.yaml. */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        var forwarded = new ArrayList<String>(List.of("api", GeneratedPaths.definitions(), "--service", "procurement-api"));
        var given = Arrays.asList(args);
        if (!given.contains("--port")) forwarded.addAll(List.of("--port", "4861"));
        forwarded.addAll(given);
        FederationCli.main(forwarded.toArray(String[]::new));
    }
}
