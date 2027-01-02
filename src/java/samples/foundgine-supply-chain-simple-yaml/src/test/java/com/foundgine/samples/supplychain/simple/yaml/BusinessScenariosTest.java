package com.foundgine.samples.supplychain.simple.yaml;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class BusinessScenariosTest {
    @Test
    void everyBusinessScenarioPasses() {
        var failed = BusinessScenarios.run().stream().filter(r -> !r.passed()).toList();
        assertEquals(java.util.List.of(), failed);
    }
}
