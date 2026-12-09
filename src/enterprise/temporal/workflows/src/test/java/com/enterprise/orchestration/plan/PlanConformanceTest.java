package com.enterprise.orchestration.plan;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class PlanConformanceTest {
    /** Maven runs from temporal/workflows; the IR and vectors live in the enterprise root. */
    @Test void sharedVectorsPassOnTheJavaInterpreter() throws Exception {
        var failures = PlanConformance.run(Path.of("../../generated/workflow-ir.v1.json"), Path.of("../../contracts/workflow-conformance"));
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }
}
