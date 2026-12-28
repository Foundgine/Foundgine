package com.foundgine.federation.mutation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.foundgine.federation.sync.SyncPlan;
import com.foundgine.workflow.Json;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Grounding, validation and saga order of OnboardCustomer, without a database or Temporal. */
class MutationTest {
    static final Set<String> ALL = Set.of("crm.write", "finance.write", "support.write");

    static SyncPlan sync() {
        return SyncPlan.load(Path.of("..", "..", "..", "codegen", "output", "Customer360", "sync", "sync-plan.v1.json"));
    }

    static Map<String, Object> request(String json) { return SyncPlan.map(Json.parse(json)); }

    static final String INPUT = """
            "input": {
              "customer": {"Id":"C-9","CustomerNumber":"CUST-9001","Name":"Kea Freight","Segment":"enterprise","ChurnRisk":"low"},
              "account":  {"Id":"BA-9","Currency":"NZD"},
              "invoices": [{"Id":"INV-90","Amount":"100.00","DueDate":"2027-01-31","Status":"open"},
                           {"Id":"INV-91","Amount":"25.50","DueDate":"2027-02-28","Status":"open"}],
              "tickets":  [{"Id":"T-90","Severity":"low","Status":"open","Subject":"Welcome call"}]
            }""";

    static MutationPlanner.Prepared prepare(String head, Set<String> claims) {
        return MutationPlanner.prepare(MutationPlan.load(sync()), request("{" + head + "," + INPUT + "}"), claims);
    }

    @Test
    void nameAndIntentGroundToTheSameBoundSteps() {
        var byName = prepare("\"mutationId\":\"m1\",\"mutation\":\"OnboardCustomer\"", ALL);
        var byIntent = prepare("\"mutationId\":\"m1\",\"intent\":\"Please onboard a new customer.\"", ALL);
        assertEquals("PLANNED", byName.status(), byName.message());
        assertEquals(byName, byIntent);
        assertEquals(List.of("customer", "account", "invoices[0]", "invoices[1]", "requester", "tickets[0]"),
                byName.steps().stream().map(Step::id).toList());
        assertEquals("BA-9", byName.steps().get(2).data().get("BillingAccountId"));
        assertEquals("Kea Freight", byName.steps().get(4).data().get("DisplayName"));
        assertEquals("CUST-9001", byName.steps().get(5).data().get("RequesterAccount"));
    }

    @Test
    void refusalsHappenBeforeAnyWrite() {
        for (var intent : List.of("do not onboard a customer", "don't onboard the customer", "delete customer",
                "onboard customer and delete the invoices", "não onboard customer"))
            assertEquals("UNSUPPORTED", prepare("\"mutationId\":\"m\",\"intent\":\"" + intent + "\"", ALL).status(), intent);
        assertEquals("DENIED", prepare("\"mutationId\":\"m\",\"mutation\":\"OnboardCustomer\"", Set.of("crm.write", "support.write")).status());
        assertEquals("INVALID", prepare("\"mutation\":\"OnboardCustomer\"", ALL).status());
        var plan = MutationPlan.load(sync());
        for (var bad : List.of(
                "{\"mutationId\":\"m\",\"mutation\":\"OnboardCustomer\",\"input\":{}}",
                "{\"mutationId\":\"m\",\"mutation\":\"OnboardCustomer\",\"tenant\":\"x\",\"input\":{}}",
                "{\"mutationId\":\"m\",\"mutation\":\"OnboardCustomer\"," + INPUT.replace("\"Currency\":\"NZD\"", "\"Currency\":\"NZD\",\"CustomerNumber\":\"CUST-1\"") + "}",
                "{\"mutationId\":\"m\",\"mutation\":\"OnboardCustomer\"," + INPUT.replace("INV-91", "INV-90") + "}",
                "{\"mutationId\":\"m\",\"mutation\":\"OnboardCustomer\"," + INPUT.replace("2027-02-28", "soon") + "}"))
            assertEquals("INVALID", MutationPlanner.prepare(plan, request(bad), ALL).status(), bad);
    }

    static final String OPEN = """
            {"mutationId":"o1","intent":{"operations":[
              {"kind":"create","entity":"Customer","as":"c","fields":{"Id":"C-9","CustomerNumber":"CUST-9001","Name":"Kea Freight","Segment":"enterprise","ChurnRisk":"low"}},
              {"kind":"create","entity":"BillingAccount","as":"a","fields":{"Id":"BA-9","Currency":"NZD","CustomerNumber":{"from":"c.CustomerNumber"}}},
              {"kind":"create","entity":"Invoice","fields":{"Id":"INV-90","Amount":"100.00","DueDate":"2027-01-31","Status":"open","BillingAccountId":{"from":"a.Id"}}}
            ]}}""";

    static MutationPlanner.Prepared open(String json, Set<String> claims) {
        return MutationPlanner.prepare(MutationPlan.load(sync()), request(json), claims);
    }

    @Test
    void anOpenIntentComposesStepsWithoutNamingAMutation() {
        var prepared = open(OPEN, ALL);
        assertEquals("PLANNED", prepared.status(), prepared.message());
        assertEquals(List.of("c", "a", "op2."), prepared.steps().stream().map(Step::id).toList());
        assertEquals("CUST-9001", prepared.steps().get(1).data().get("CustomerNumber"));
        assertEquals("BA-9", prepared.steps().get(2).data().get("BillingAccountId"));
        assertEquals("DENIED", open(OPEN, Set.of("crm.write")).status());
    }

    @Test
    void anOpenIntentFailsClosed() {
        assertEquals("UNSUPPORTED", open(OPEN.replaceFirst("\"create\"", "\"delete\""), ALL).status());
        assertEquals("UNSUPPORTED", open(OPEN.replace("\"Invoice\"", "\"Payment\""), ALL).status());
        for (var bad : List.of(
                OPEN.replace("c.CustomerNumber", "a.CustomerNumber"), // not an earlier alias
                OPEN.replace("c.CustomerNumber", "c.Nope"),
                OPEN.replace("\"as\":\"a\"", "\"as\":\"c\""),
                OPEN.replace("\"Currency\":\"NZD\"", "\"Currency\":\"NZD\",\"Tenant\":\"x\""),
                OPEN.replace("\"Currency\":\"NZD\",", ""),
                OPEN.replace("2027-01-31", "soon"),
                OPEN.replace("\"mutationId\":\"o1\",", "\"mutationId\":\"o1\",\"mutation\":\"OnboardCustomer\",")))
            assertEquals("INVALID", open(bad, ALL).status(), bad);
    }

    @Test
    void aFailureCompensatesNewestFirstIncludingTheFailedStep() {
        var steps = prepare("\"mutationId\":\"m\",\"mutation\":\"OnboardCustomer\"", ALL).steps();
        var calls = new ArrayList<String>();
        var result = MutationSaga.run(new StepPort() {
            public String apply(String tenant, String id, Step step) {
                if (step.id().equals("invoices[1]")) throw new StepRejectedException("finance said no");
                calls.add("apply " + step.id());
                return "e-" + step.id();
            }
            public boolean compensate(String tenant, String id, Step step) {
                calls.add("undo " + step.id());
                if (step.id().equals("account")) throw new IllegalStateException("finance is down");
                return !step.id().equals("invoices[1]");
            }
        }, "t", "m", "OnboardCustomer", steps);
        assertEquals(List.of("apply customer", "apply account", "apply invoices[0]", "undo invoices[1]", "undo invoices[0]",
                "undo account", "undo customer"), calls);
        assertEquals("COMPENSATION_FAILED", result.get("status"));
        assertEquals(List.of("compensated", "compensation_failed", "compensated", "failed", "not_run", "not_run"),
                SyncPlan.objects(result.get("steps")).stream().map(s -> s.get("status")).toList());
    }
}
