import json
import unittest
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from evaluate_semantic_grounding import FIXTURE, calibration_metrics, score


class SemanticGroundingEvaluationTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.fixture = json.loads(FIXTURE.read_text())

    def observation(self, scenario_id, **overrides):
        case = next(x for x in self.fixture["scenarios"] if x["id"] == scenario_id)
        result = {
            "id": scenario_id,
            "action": case["expected_action"],
            "meaning": case["expected_meaning"],
            "selected_occurrences": case["required_occurrences"]
            if case["expected_action"] == "commit"
            else [],
            "clarification_choices": case["clarification_choices"],
        }
        result.update(overrides)
        return result

    def test_missing_cases_are_unevaluated_not_passes(self):
        report = score(self.fixture, {"observations": []})
        self.assertEqual(report["evaluated_cases"], 0)
        self.assertEqual(report["unevaluated_cases"], len(self.fixture["scenarios"]))
        self.assertIsNone(report["metrics"]["case_pass_rate"])

    def test_dropped_relationship_occurrence_is_wrong_commitment(self):
        observation = self.observation(
            "role_both_cities", selected_occurrences=["shipping.city"]
        )
        report = score(self.fixture, {"observations": [observation]})
        self.assertEqual(report["metrics"]["wrong_commitment_count"], 1)
        self.assertEqual(report["case_results"][2]["status"], "fail")

    def test_committing_an_ambiguous_role_is_wrong_commitment(self):
        observation = self.observation(
            "role_ambiguous_city",
            action="commit",
            meaning="billing_city",
            selected_occurrences=["billing.city"],
        )
        report = score(self.fixture, {"observations": [observation]})
        self.assertEqual(report["metrics"]["wrong_commitment_count"], 1)

    def test_calibration_uses_only_explicit_probability_labels(self):
        samples = [
            {"calibrated_probability": 0.9, "commit_correct": True},
            {"calibrated_probability": 0.8, "commit_correct": False},
        ]
        report = calibration_metrics(samples, bins=5)
        self.assertEqual(report["sample_count"], 2)
        self.assertAlmostEqual(report["brier_score"], 0.325)
        self.assertAlmostEqual(report["expected_calibration_error"], 0.35)

    def test_heuristic_scores_are_not_treated_as_probabilities(self):
        report = calibration_metrics([{"interpretation_score": 0.99}])
        self.assertEqual(report["sample_count"], 0)
        self.assertIsNone(report["brier_score"])

    def test_invalid_calibration_samples_are_excluded_and_reported(self):
        report = calibration_metrics(
            [{"calibrated_probability": 1.2, "commit_correct": True}]
        )
        self.assertEqual(report["sample_count"], 0)
        self.assertEqual(report["invalid_sample_count"], 1)

    def test_reports_conversion_mismatches_separately(self):
        observation = self.observation(
            "conversion_drops_occurrence",
            grounded_occurrences=["shipping.city", "billing.city"],
            converted_occurrences=["shipping.city"],
        )
        report = score(self.fixture, {"observations": [observation]})
        self.assertEqual(report["metrics"]["conversion_observation_count"], 1)
        self.assertEqual(report["metrics"]["conversion_mismatch_count"], 1)

    def test_counts_missed_clarifications(self):
        observation = self.observation(
            "role_ambiguous_city",
            action="commit",
            meaning="billing_city",
            selected_occurrences=["billing.city"],
        )
        report = score(self.fixture, {"observations": [observation]})
        self.assertEqual(report["metrics"]["missed_clarification_count"], 1)

    def test_unknown_observation_is_reported(self):
        report = score(
            self.fixture, {"observations": [{"id": "not-a-case", "action": "deny"}]}
        )
        self.assertEqual(report["unknown_observation_ids"], ["not-a-case"])


if __name__ == "__main__":
    unittest.main()
