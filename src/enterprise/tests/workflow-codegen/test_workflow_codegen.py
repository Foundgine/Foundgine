import copy
import json
import pathlib
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts/workflow-codegen"))
import expr  # noqa: E402
import generate  # noqa: E402
import plan_ir  # noqa: E402
import planio  # noqa: E402

NAMES = generate.contract_names()


def native(domain, name):
    workflows, _, _ = generate.load_domain(domain, dict(generate.SOURCES)[domain])
    return next(w for w in workflows if w["name"] == name)


def normalize(wf):
    return plan_ir.normalize(wf, NAMES, "test")


def minimal(**over):
    wf = {"name": "W", "domain": "ERP", "taskQueue": "orchestration", "input": "Contracts.QuoteAccepted", "result": "Contracts.QuoteToOrderResult",
          "status": {"initial": "Started", "values": ["Started", "Done"]}, "retryPolicies": {"r": {"maximumAttempts": 3}},
          "steps": [{"kind": "return", "value": {"status": "Done"}}]}
    wf.update(over)
    return wf


class LayoutTests(unittest.TestCase):
    def test_every_workflow_is_owned_by_its_domain_and_declares_a_generation_mode(self):
        expected = {"CRM": {"BotNegotiationWorkflow", "CustomerFulfilmentWorkflow", "CustomerOnboardingWorkflow", "CustomerToCashWorkflow"},
                    "ERP": {"QuoteToOrderWorkflow", "ReturnProcessingWorkflow", "ReturnResolutionWorkflow"}}
        for domain, path in generate.SOURCES:
            workflows, files, fingerprint = generate.load_domain(domain, path)
            self.assertEqual(expected[domain], {w["name"] for w in workflows})
            self.assertRegex(fingerprint, "^[0-9a-f]{64}$")
            self.assertTrue(all(f.startswith(f"{domain.lower()}/definition/") for f in files))

    def test_native_and_deferred_split(self):
        ir = generate.build()[0]["workflow-ir.v1.json"]
        self.assertEqual(["BotNegotiationWorkflow", "CustomerFulfilmentWorkflow", "CustomerOnboardingWorkflow", "QuoteToOrderWorkflow", "ReturnProcessingWorkflow", "ReturnResolutionWorkflow"],
                         [w["name"] for w in ir["workflows"]])

    def test_generation_is_deterministic(self):
        self.assertEqual(json.dumps(generate.build()), json.dumps(generate.build()))

    def test_include_must_stay_inside_the_folder_and_be_listed_once(self):
        with tempfile.TemporaryDirectory() as d:
            d = pathlib.Path(d)
            (d / "a.yaml").write_text("schemaVersion: 3\nworkflows: []\n")
            (d / "root.yaml").write_text("schemaVersion: 3\ninclude: [a.yaml, a.yaml]\n")
            with self.assertRaisesRegex(planio.PlanLoadError, "more than once"):
                planio.load_root(d / "root.yaml")
            (d / "root.yaml").write_text("schemaVersion: 3\ninclude: ['../x.yaml']\n")
            with self.assertRaisesRegex(planio.PlanLoadError, "leaves"):
                planio.load_root(d / "root.yaml")

    def test_include_order_changes_the_fingerprint(self):
        with tempfile.TemporaryDirectory() as d:
            d = pathlib.Path(d)
            for n in "ab": (d / f"{n}.yaml").write_text(f"schemaVersion: 3\nworkflows: [{{name: {n}}}]\n")
            (d / "r1.yaml").write_text("include: [a.yaml, b.yaml]\n")
            (d / "r2.yaml").write_text("include: [b.yaml, a.yaml]\n")
            self.assertNotEqual(planio.load_root(d / "r1.yaml")[2], planio.load_root(d / "r2.yaml")[2])


class SemanticTests(unittest.TestCase):
    def test_minimal_plan_normalizes(self):
        self.assertEqual("W", normalize(minimal())["name"])

    def test_native_plans_normalize_durations_and_inline_retry(self):
        ir = normalize(native("ERP", "ReturnProcessingWorkflow"))
        wait = next(n for n in ir["steps"] if n["kind"] == "wait")
        self.assertEqual(30 * 86_400_000, wait["timeoutMs"])
        auth = ir["steps"][0]["body"][0]
        self.assertEqual({"initialIntervalMs": 1000, "backoffCoefficient": 2.0, "maximumIntervalMs": 60000, "maximumAttempts": 10, "doNotRetry": ["ValidationFailed"]}, auth["retry"])

    def reject(self, wf, pattern):
        with self.assertRaisesRegex(plan_ir.PlanError, pattern): normalize(wf)

    def test_contract_records_must_exist_in_contracts_java(self):
        self.reject(minimal(input="Contracts.Nope"), "not a record")

    def test_nested_java_types_are_accepted_and_unknown_ones_are_not(self):
        self.assertEqual("W", normalize(minimal(input="CustomerFulfilmentWorkflow.Input", result="StitchSession.StitchedResult"))["name"])
        self.reject(minimal(result="StitchSession.Nope"), "not a record")
        self.reject(minimal(result="Nope.Input"), "not a record")

    def fan(self, **over):
        node = {"kind": "fanOut", "items": "input.items", "activity": "read", "taskQueue": "${item.queue}", "timeout": "30s",
                "input": {"id": "${item.id}"}, "into": "answers"}
        node.update(over)
        return minimal(steps=[node, {"kind": "return", "value": "${steps.answers}"}])

    def test_fanout_normalizes_and_item_is_in_scope_for_queue_and_input(self):
        node = normalize(self.fan(retry={"maximumAttempts": 3}))["steps"][0]
        self.assertEqual({"$expr": "item.queue"}, node["taskQueue"])
        self.assertEqual({"id": {"$expr": "item.id"}}, node["input"])
        self.assertEqual(30_000, node["timeoutMs"])
        self.assertEqual("answers", node["into"])

    def test_item_is_only_in_scope_inside_fanout(self):
        self.reject(self.fan(items="item.list"), "'item' is not available")
        self.reject(minimal(steps=[{"kind": "return", "value": "${item.id}"}]), "'item' is not available")

    def test_fanout_needs_into_and_is_not_allowed_inside_parallel(self):
        node = {"kind": "fanOut", "items": "input.items", "activity": "read", "taskQueue": "q", "timeout": "30s"}
        self.reject(minimal(steps=[node, {"kind": "return", "value": 1}]), "requires \\['into'\\]")
        self.reject(minimal(steps=[{"kind": "parallel", "branches": [[{**node, "into": "a"}], [{**node, "into": "b"}]]}, {"kind": "return", "value": 1}]),
                    "fanOut is not allowed inside parallel")

    def test_status_values_are_checked_statically(self):
        self.reject(minimal(steps=[{"kind": "return", "status": "Nowhere", "value": 1}]), "not declared in status.values")

    def test_retry_attempt_count_is_explicit_and_policies_must_exist(self):
        act = {"kind": "activity", "activity": "a", "taskQueue": "q", "timeout": "1s"}
        self.reject(minimal(steps=[{**act, "retry": {"initialInterval": "1s"}}, {"kind": "return", "value": 1}]), "maximumAttempts is required")
        self.reject(minimal(steps=[{**act, "retry": "nope"}, {"kind": "return", "value": 1}]), "unknown retry policy")

    def test_durations_need_units(self):
        self.reject(minimal(steps=[{"kind": "activity", "activity": "a", "taskQueue": "q", "timeout": "30"}]), "duration")

    def test_failure_is_only_in_scope_in_catch(self):
        self.reject(minimal(steps=[{"kind": "return", "value": "${failure.reason}"}]), "'failure' is not available")

    def test_steps_must_be_stored_before_they_are_read(self):
        self.reject(minimal(steps=[{"kind": "return", "value": "${steps.x.y}"}]), "read before any step stores it")

    def test_state_must_be_declared(self):
        self.reject(minimal(steps=[{"kind": "set", "state": {"n": 1}}, {"kind": "return", "value": 1}]), "not declared in state")

    def test_expression_errors_are_reported_with_the_location(self):
        self.reject(minimal(steps=[{"kind": "if", "cond": "1 +", "then": [{"kind": "return", "value": 1}]}]), r"\.cond: .*offset")

    def test_unknown_keys_and_kinds_are_rejected(self):
        self.reject(minimal(steps=[{"kind": "return", "value": 1, "bogus": 1}]), "unknown keys")
        self.reject(minimal(steps=[{"kind": "teleport"}]), "kind must be one of")

    def test_parallel_branches_cannot_return(self):
        self.reject(minimal(steps=[{"kind": "parallel", "branches": [[{"kind": "return", "value": 1}], [{"kind": "set", "state": {}}]]}]), "not allowed inside")

    def test_signal_handlers_are_restricted_and_cannot_read_steps(self):
        sig = {"input": "Contracts.GoodsReceived", "handler": [{"kind": "activity", "activity": "a", "taskQueue": "q", "timeout": "1s"}]}
        self.reject(minimal(signals={"s": sig}), "may only use")

    def test_procedure_args_must_match_params(self):
        wf = minimal(procedures={"p": {"params": ["a"], "steps": [{"kind": "return", "value": "${args.a}"}]}},
                     steps=[{"kind": "invoke", "procedure": "p", "args": {"b": 1}}])
        self.reject(wf, "args must be exactly")

    def test_ids_are_unique(self):
        s = {"kind": "set", "id": "x", "state": {"n": 1}}
        self.reject(minimal(state={"n": 0}, steps=[s, copy.deepcopy(s), {"kind": "return", "value": 1}]), "duplicate step id")


class ExpressionTests(unittest.TestCase):
    def test_accepts_the_documented_grammar(self):
        for e in ["input.a == 'x' && !blank(input.b)", "a" if False else "state.n + 1", "coalesce(input.a, 'd')", "input.a ? 1 : 2", "-1.5 < 2"]:
            expr.parse(e)

    def test_rejects_bad_expressions(self):
        for e in ["", "1 +", "foo(1)", "blank()", "(input", "input.", "x.y", "a % b", "'open"]:
            with self.assertRaises(expr.ExprError, msg=e): expr.parse(e)


class DriftTests(unittest.TestCase):
    def test_generated_artifacts_are_current(self):
        for name, doc in generate.build()[0].items():
            on_disk = (ROOT / "generated" / name).read_text(encoding="utf-8")
            self.assertEqual(json.dumps(doc, indent=2, ensure_ascii=False) + "\n", on_disk, f"{name} is stale; run generate.py")


if __name__ == "__main__":
    unittest.main()
