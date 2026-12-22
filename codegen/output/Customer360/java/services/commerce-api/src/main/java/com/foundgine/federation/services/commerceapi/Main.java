package com.foundgine.federation.services.commerceapi;

import com.foundgine.federation.FederationCli;
import com.foundgine.federation.GeneratedPaths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Owner write API of commerce-api (domain 'commerce', asset 'commerce-postgres'), generated from services.yaml. */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        var forwarded = new ArrayList<String>(List.of("api", GeneratedPaths.definitions(), "--service", "commerce-api"));
        var given = Arrays.asList(args);
        if (!given.contains("--port")) forwarded.addAll(List.of("--port", "4814"));
        forwarded.addAll(given);
        FederationCli.main(forwarded.toArray(String[]::new));
    }
}
