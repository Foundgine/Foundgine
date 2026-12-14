package com.foundgine.federation.services.supplierhealthapi;

import com.foundgine.federation.GeneratedPaths;
import com.foundgine.federation.stitching.OwnerEndpoint;
import com.foundgine.federation.stitching.StitchingWorker;
import java.util.List;

/** Stitching worker of supplier-health-api (domain 'supplier-health', asset 'supplier-health-postgres'), generated from services.yaml. */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        System.exit(StitchingWorker.run(args, "supplier-health-api", List.of(
            new OwnerEndpoint("compliance-api", "FOUNDGINE_COMPLIANCE_API", "http://localhost:4863"),
            new OwnerEndpoint("logistics-api", "FOUNDGINE_LOGISTICS_API", "http://localhost:4862"),
            new OwnerEndpoint("procurement-api", "FOUNDGINE_PROCUREMENT_API", "http://localhost:4861")),
                GeneratedPaths.syncPlan(), GeneratedPaths.definitions()));
    }
}
