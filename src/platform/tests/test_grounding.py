"""Grounding compilation and the reference executor (spec 9-12; acceptance 23: grounding and retrieval)."""

import unittest
import sys
from pathlib import Path

TESTS_DIR = Path(__file__).resolve().parent
if str(TESTS_DIR) not in sys.path:
    sys.path.insert(0, str(TESTS_DIR))

from support import compile_with, example_grounding

from foundgine_platform.grounding_runtime import (
    GroundingAuthorizationError,
    GroundingContext,
    execute,
)

NOW = "2026-12-10T00:00:00Z"


def compiled(result, name="product-knowledge"):
    a = result.artifacts
    return (
        a["grounding/query-plans.v1.json"]["entries"][name],
        a["grounding/ranking-strategies.v1.json"]["entries"][name],
    )


def fake_adapters(tenant="t1"):
    lexical = [
        {
            "recordId": "es-1",
            "entity": "product:1",
            "score": 12.0,
            "content": "Blue mug",
            "tenant": tenant,
        },
        {
            "recordId": "es-2",
            "entity": "product:2",
            "score": 9.5,
            "content": "Red mug",
            "tenant": tenant,
        },
        {
            "recordId": "es-9",
            "entity": "product:9",
            "score": 30.0,
            "content": "Secret",
            "tenant": "t2",
        },
    ]
    vector = [
        {
            "recordId": "pg-2",
            "entity": "product:2",
            "score": 0.91,
            "content": "Red mug",
            "tenant": tenant,
        },
        {
            "recordId": "pg-3",
            "entity": "product:3",
            "score": 0.88,
            "content": "Teapot",
            "tenant": tenant,
            "classification": "restricted",
        },
    ]
    graph = [
        {
            "recordId": "age-2",
            "entity": "product:2",
            "score": 1.0,
            "content": "Red mug",
            "tenant": tenant,
            "relationships": [{"type": "SIMILAR_TO", "target": "product:1"}],
        }
    ]
    return {
        ("foundgine-elasticsearch", "lexical_search"): lambda q, c: lexical,
        ("foundgine-pgvector", "vector_search"): lambda q, c: vector,
        ("foundgine-pgvector", "structured_query"): lambda q, c: [],
        ("foundgine-postgresql-age", "graph_search"): lambda q, c: graph,
    }


def no_restricted(ctx, source, hit):
    return hit.get("classification") != "restricted"


class GroundingCompilation(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.result = compile_with(examples=True)

    def test_example_compiles_to_a_plan(self):
        self.assertTrue(self.result.ok, self.result.diagnostics.sorted())
        plan, ranking = compiled(self.result)
        self.assertEqual([s["step"] for s in plan][:1], ["authorize"])
        retrieve = [
            (s["strategy"], s["source"], s["adapter"])
            for s in plan
            if s["step"] == "retrieve"
        ]
        self.assertEqual(
            retrieve,
            [
                ("lexical", "product-lexical", "foundgine-elasticsearch"),
                ("vector", "product-vectors", "foundgine-pgvector"),
                ("graph", "product-graph", "foundgine-postgresql-age"),
                ("structured", "product-vectors", "foundgine-pgvector"),
            ],
        )
        self.assertEqual(ranking["algorithm"], "reciprocal_rank_fusion")
        manifest = self.result.artifacts["grounding/grounding-manifest.v1.json"][
            "entries"
        ]["product-knowledge"]
        self.assertTrue(manifest["authorization"]["enforceSourcePermissions"])
        sources = self.result.artifacts["grounding/retrieval-sources.v1.json"][
            "entries"
        ]["product-knowledge"]
        self.assertEqual(
            {s["secretRef"] for s in sources},
            {"secrets/catalog/elasticsearch", "secrets/catalog/postgres"},
        )

    def test_lexical_and_vector_work_independently(self):
        for strategy, source in (
            ("lexical", "product-lexical"),
            ("vector", "product-vectors"),
        ):

            def only(spec, strategy=strategy, source=source):
                spec["retrieval"]["strategies"] = [strategy]
                spec["sources"] = [s for s in spec["sources"] if s["name"] == source]
                spec["composition"]["strategy"] = "single"

            result = compile_with(example_grounding(only), examples=True)
            self.assertTrue(result.ok, result.diagnostics.sorted())
            plan, _ = compiled(result, "probe-grounding")
            self.assertEqual(
                [s["strategy"] for s in plan if s["step"] == "retrieve"], [strategy]
            )

    def test_direct_provider_sources_resolve_through_registries(self):
        def direct(spec):
            spec["sources"] = [
                {
                    "name": "pg",
                    "provider": "postgresql",
                    "extensions": ["pgvector"],
                    "capabilities": ["vector_search"],
                }
            ]
            spec["retrieval"]["strategies"] = ["vector"]
            spec["composition"]["strategy"] = "single"

        result = compile_with(example_grounding(direct), examples=True)
        self.assertTrue(result.ok, result.diagnostics.sorted())

    def test_compile_errors(self):
        def unsupported(spec):
            spec["sources"] = [
                {
                    "name": "pg",
                    "provider": "postgresql",
                    "capabilities": ["vector_search"],
                }
            ]
            spec["retrieval"]["strategies"] = ["vector"]

        def unserved(spec):
            spec["retrieval"]["strategies"] = ["semantic"]

        def no_authz(spec):
            spec["authorization"]["enforceSourcePermissions"] = False

        def no_provenance(spec):
            spec["composition"]["preserveProvenance"] = False

        def raw_weighted(spec):
            spec["composition"]["ranking"] = {
                "algorithm": "weighted",
                "parameters": {
                    "weights": {
                        "product-lexical": 1,
                        "product-vectors": 1,
                        "product-graph": 1,
                    }
                },
            }

        def catalogue_only(spec):
            spec["sources"].append(
                {"name": "qd", "provider": "qdrant", "capabilities": ["vector_search"]}
            )

        def hybrid_without_halves(spec):
            spec["retrieval"]["strategies"] = ["hybrid"]

        cases = {
            "CAPABILITY_UNSUPPORTED": unsupported,
            "GROUNDING_STRATEGY_UNSERVED": unserved,
            "GROUNDING_AUTHORIZATION_REQUIRED": no_authz,
            "GROUNDING_PROVENANCE_REQUIRED": no_provenance,
            "RANKING_SCORES_NOT_COMPARABLE": raw_weighted,
            "ADAPTER_NOT_FOUND": catalogue_only,
        }
        cases["GROUNDING_STRATEGY_UNSERVED "] = hybrid_without_halves
        for code, mutate in cases.items():
            with self.subTest(code=code):
                result = compile_with(example_grounding(mutate), examples=True)
                self.assertIn(
                    code.strip(),
                    result.diagnostics.error_codes(),
                    result.diagnostics.sorted(),
                )

    def test_weighted_ranking_is_allowed_once_scores_are_normalized(self):
        def weighted(spec):
            spec["composition"]["ranking"] = {
                "algorithm": "weighted",
                "scoreNormalization": "min_max",
                "parameters": {
                    "weights": {
                        "product-lexical": 2,
                        "product-vectors": 1,
                        "product-graph": 0.5,
                    }
                },
            }

        self.assertTrue(compile_with(example_grounding(weighted), examples=True).ok)


class GroundingExecution(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        result = compile_with(examples=True)
        cls.plan, cls.ranking = compiled(result)
        cls.context = GroundingContext("alice", "t1", ("catalog.read",))

    def run_plan(self, context=None, authorize=no_restricted, ranking=None):
        return execute(
            self.plan,
            ranking or self.ranking,
            {"text": "mug"},
            context or self.context,
            fake_adapters(),
            authorize,
            NOW,
        )

    def test_cross_provider_hybrid_is_fused_with_provenance(self):
        out = self.run_plan()
        entities = [r["entity"] for r in out["results"]]
        self.assertEqual(
            entities[0], "product:2"
        )  # found by lexical, vector and graph: RRF puts it first
        top = out["results"][0]
        self.assertEqual(
            {p["sourceProvider"] for p in top["provenance"]},
            {"elasticsearch", "postgresql"},
        )
        self.assertEqual(
            {p["retrievalStrategy"] for p in top["provenance"]},
            {"lexical", "vector", "graph"},
        )
        for p in top["provenance"]:
            self.assertEqual(p["retrievedAt"], NOW)
            self.assertEqual(
                p["authorizationContext"], {"principal": "alice", "tenant": "t1"}
            )
        self.assertEqual(
            top["relationships"], [{"type": "SIMILAR_TO", "target": "product:1"}]
        )
        self.assertTrue(all(r["untrusted"] for r in out["results"]))
        self.assertEqual(len(entities), len(set(entities)))  # deduplicated by entity

    def test_authorization_is_enforced_before_results_are_returned(self):
        out = self.run_plan()
        entities = {r["entity"] for r in out["results"]}
        self.assertNotIn("product:9", entities)  # other tenant
        self.assertNotIn("product:3", entities)  # source permission denied
        self.assertEqual(out["denied"], 2)
        with self.assertRaises(GroundingAuthorizationError):
            self.run_plan(GroundingContext("", "t1", ("catalog.read",)))
        with self.assertRaises(GroundingAuthorizationError):
            self.run_plan(GroundingContext("alice", "t1"))  # missing catalog.read

    def test_execution_is_deterministic(self):
        self.assertEqual(self.run_plan(), self.run_plan())

    def test_weighted_needs_normalized_scores_at_runtime_too(self):
        ranking = {
            "algorithm": "weighted",
            "parameters": {
                "weights": {
                    "product-lexical": 1,
                    "product-vectors": 1,
                    "product-graph": 1,
                }
            },
        }
        plan = [
            dict(s, scoreNormalization="min_max") if s["step"] == "normalize" else s
            for s in self.plan
        ]
        out = execute(
            plan, ranking, {}, self.context, fake_adapters(), no_restricted, NOW
        )
        self.assertLessEqual(max(r["score"] for r in out["results"]), 3.0)


if __name__ == "__main__":
    unittest.main()
