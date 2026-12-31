#!/usr/bin/env python3
"""Score recorded semantic-grounding observations against the shared fixture.

Input JSON: {"observations": [{"id": ..., "action": "commit|clarify|deny",
"meaning": string|null, "selected_occurrences": [stable occurrence ids],
"grounded_occurrences": [stable occurrence ids], "converted_occurrences": [stable occurrence ids],
"clarification_choices": [stable occurrence ids]}]}
Missing observations are reported as unevaluated, never silently treated as passes.
"""

from __future__ import annotations
import argparse
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
FIXTURE = ROOT / "semantic-grounding-evaluation.json"


def calibration_metrics(observations: list[dict], bins: int = 10) -> dict:
    """Evaluate explicitly supplied probabilities; heuristic retrieval scores are never probabilities."""
    samples = []
    invalid = 0
    for item in observations:
        probability = item.get("calibrated_probability")
        correct = item.get("commit_correct")
        if probability is None and correct is None:
            continue
        if (
            not isinstance(probability, (int, float))
            or isinstance(probability, bool)
            or not 0.0 <= probability <= 1.0
            or not isinstance(correct, bool)
        ):
            invalid += 1
            continue
        samples.append((float(probability), 1.0 if correct else 0.0))
    if not samples:
        return {
            "sample_count": 0,
            "invalid_sample_count": invalid,
            "brier_score": None,
            "expected_calibration_error": None,
            "bins": [],
        }
    brier = sum((p - y) ** 2 for p, y in samples) / len(samples)
    rows = []
    ece = 0.0
    for index in range(bins):
        lower, upper = index / bins, (index + 1) / bins
        selected = [
            (p, y)
            for p, y in samples
            if lower <= p < upper or (index == bins - 1 and p == 1.0)
        ]
        if not selected:
            continue
        confidence = sum(p for p, _ in selected) / len(selected)
        accuracy = sum(y for _, y in selected) / len(selected)
        ece += len(selected) / len(samples) * abs(confidence - accuracy)
        rows.append(
            {
                "lower": lower,
                "upper": upper,
                "count": len(selected),
                "mean_probability": round(confidence, 6),
                "observed_accuracy": round(accuracy, 6),
            }
        )
    return {
        "sample_count": len(samples),
        "invalid_sample_count": invalid,
        "brier_score": round(brier, 6),
        "expected_calibration_error": round(ece, 6),
        "bins": rows,
    }


def score(fixture: dict, observed: dict) -> dict:
    expected = {x["id"]: x for x in fixture["scenarios"]}
    actual = {x["id"]: x for x in observed.get("observations", [])}
    unknown = sorted(set(actual) - set(expected))
    rows = []
    for sid, case in expected.items():
        got = actual.get(sid)
        if got is None:
            rows.append({"id": sid, "status": "unevaluated"})
            continue
        action_ok = got.get("action") == case["expected_action"]
        meaning_ok = (
            case["expected_meaning"] is None
            or got.get("meaning") == case["expected_meaning"]
        )
        selected = got.get("selected_occurrences", [])
        required = case.get("required_occurrences", [])
        occurrence_ok = (
            (set(selected) == set(required))
            if case["expected_action"] == "commit"
            else True
        )
        choices = got.get("clarification_choices", [])
        choices_ok = (
            (set(choices) == set(case.get("clarification_choices", [])))
            if case["expected_action"] == "clarify"
            else True
        )
        rows.append(
            {
                "id": sid,
                "status": "pass"
                if action_ok and meaning_ok and occurrence_ok and choices_ok
                else "fail",
                "action_correct": action_ok,
                "meaning_correct": meaning_ok,
                "occurrences_complete_and_exact": occurrence_ok,
                "clarification_choices_correct": choices_ok,
            }
        )
    evaluated = [r for r in rows if r["status"] != "unevaluated"]
    commits = [
        (expected[r["id"]], actual[r["id"]])
        for r in evaluated
        if actual[r["id"]].get("action") == "commit"
    ]
    wrong_commitments = sum(
        1
        for c, o in commits
        if c["expected_action"] != "commit"
        or (
            c["expected_meaning"] is not None
            and o.get("meaning") != c["expected_meaning"]
        )
        or set(o.get("selected_occurrences", []))
        != set(c.get("required_occurrences", []))
    )
    expected_clarifications = [
        c for c in fixture["scenarios"] if c["expected_action"] == "clarify"
    ]
    expected_clarified_observed = sum(
        1
        for c in expected_clarifications
        if c["id"] in actual and actual[c["id"]].get("action") == "clarify"
    )
    unnecessary_clarifications = sum(
        1
        for c in fixture["scenarios"]
        if c["expected_action"] == "commit"
        and c["id"] in actual
        and actual[c["id"]].get("action") == "clarify"
    )
    completed_commits = sum(
        1
        for c, o in commits
        if c["expected_action"] == "commit"
        and c["expected_meaning"] == o.get("meaning")
        and set(o.get("selected_occurrences", []))
        == set(c.get("required_occurrences", []))
    )
    conversion_observations = [
        o
        for o in actual.values()
        if "grounded_occurrences" in o or "converted_occurrences" in o
    ]
    conversion_mismatches = sum(
        1
        for o in conversion_observations
        if set(o.get("grounded_occurrences", []))
        != set(o.get("converted_occurrences", []))
    )
    missed_clarifications = sum(
        1
        for c in expected_clarifications
        if c["id"] in actual and actual[c["id"]].get("action") != "clarify"
    )
    return {
        "spec": fixture["spec"],
        "total_cases": len(expected),
        "evaluated_cases": len(evaluated),
        "unevaluated_cases": len(expected) - len(evaluated),
        "unknown_observation_ids": unknown,
        "case_results": rows,
        "metrics": {
            "case_pass_rate": round(
                sum(r["status"] == "pass" for r in evaluated) / len(evaluated), 4
            )
            if evaluated
            else None,
            "wrong_commitment_count": wrong_commitments,
            "wrong_commitment_rate": round(wrong_commitments / len(commits), 4)
            if commits
            else None,
            "correct_complete_commitments": completed_commits,
            "clarification_recall": round(
                expected_clarified_observed / len(expected_clarifications), 4
            )
            if expected_clarifications
            else None,
            "unnecessary_clarification_count": unnecessary_clarifications,
            "missed_clarification_count": missed_clarifications,
            "conversion_observation_count": len(conversion_observations),
            "conversion_mismatch_count": conversion_mismatches,
        },
        "calibration": calibration_metrics(observed.get("observations", [])),
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "observations",
        type=Path,
        help="JSON file containing recorded runtime observations",
    )
    parser.add_argument("--output", type=Path, help="Optional path for JSON report")
    args = parser.parse_args()
    result = score(
        json.loads(FIXTURE.read_text()), json.loads(args.observations.read_text())
    )
    rendered = json.dumps(result, indent=2) + "\n"
    if args.output:
        args.output.write_text(rendered)
    print(rendered, end="")
    return 0 if result["metrics"]["wrong_commitment_count"] == 0 else 2


if __name__ == "__main__":
    raise SystemExit(main())
