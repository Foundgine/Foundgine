package com.foundgine.federation.services.customerhealthapi;

import com.foundgine.federation.GeneratedPaths;
import com.foundgine.federation.stitching.OwnerEndpoint;
import com.foundgine.federation.stitching.StitchingWorker;
import java.util.List;

/** Stitching worker of customer-health-api (domain 'customer-health', asset 'customer-health-postgres'), generated from services.yaml. */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        System.exit(StitchingWorker.run(args, "customer-health-api", List.of(
            new OwnerEndpoint("FOUNDGINE_CRM_API", "http://localhost:4811"),
            new OwnerEndpoint("FOUNDGINE_FINANCE_API", "http://localhost:4812"),
            new OwnerEndpoint("FOUNDGINE_SUPPORT_API", "http://localhost:4813")),
                GeneratedPaths.syncPlan()));
    }
}
