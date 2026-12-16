package com.foundgine.federation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Selection order of an entry's router: availability, then depth from the domains, then registration order. */
class RouterTest {
    private static Router.Candidate candidate(String workflow, Integer running, int depth) {
        return new Router.Candidate(workflow, running, depth, null);
    }

    @Test
    void leastBusyWorkflowWinsEvenWhenItIsDeeperAndRegisteredLater() {
        var chosen = Router.choose(List.of(candidate("customer-health", 3, 1), candidate("customer-collections", 1, 4)));
        assertEquals("customer-collections", chosen.workflow());
    }

    @Test
    void equalAvailabilityFallsBackToTheShallowerPlan() {
        var chosen = Router.choose(List.of(candidate("customer-health", 2, 3), candidate("customer-collections", 2, 1)));
        assertEquals("customer-collections", chosen.workflow());
    }

    @Test
    void fullTieKeepsTheFirstRegisteredWorkflow() {
        assertEquals("customer-health", Router.choose(List.of(candidate("customer-health", 0, 1), candidate("customer-collections", 0, 1))).workflow());
        assertEquals("customer-health", Router.choose(List.of(candidate("customer-health", 5, 2), candidate("customer-collections", 5, 2))).workflow());
    }

    @Test
    void unknownLoadNeverBeatsAKnownLoad() {
        var chosen = Router.choose(List.of(candidate("customer-health", null, 1), candidate("customer-collections", 9, 1)));
        assertEquals("customer-collections", chosen.workflow());
        assertEquals("customer-health", Router.choose(List.of(candidate("customer-health", null, 1), candidate("customer-collections", null, 1))).workflow());
    }

    @Test
    void inFlightLoadCountsOnlyWhileATaskIsRunning() throws Exception {
        var load = new Router.InFlightLoad();
        assertEquals(0, load.running("customer-health"));
        var first = load.begin("customer-health");
        var second = load.begin("customer-health");
        assertEquals(2, load.running("customer-health"));
        first.close();
        first.close(); // closing twice must not undercount
        assertEquals(1, load.running("customer-health"));
        second.close();
        assertEquals(0, load.running("customer-health"));
    }
}
