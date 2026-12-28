#!/usr/bin/env python3
"""
build-token-summary.py - where do the agent-facing tokens go, per benchmark run?

Reads the published per-run aggregates (docs-site/assets/agent-benchmark/runN-aggregate.json)
and writes docs-site/assets/agent-benchmark/token-summary.json for the benchmark page and wiki.

For every run and customer tier it compares the conventional agent flow with the Foundgine flow:

  * tool calls per task (each call is a round trip the agent pays for in its own context;
    Run 1 and Run 3 store calls summed over the concurrent tasks, so they are divided by concurrency);
  * estimated context tokens per LOGICAL OPERATION (the aggregate stores tokens per tool call,
    so a batch call that carries N operations is divided by N before it is compared - the same
    normalisation the benchmark page applies).

Honesty rules baked in:
  * The token figures are the benchmark's chars/4 heuristic over tool payloads (replay mode).
    They are NOT provider-billed usage, and they exclude model reasoning/response tokens.
  * No dollar figure is produced here. Service-side compute is not tokens and is not priced.
  * A negative saving is published as negative. Nothing is clamped or dropped.

Usage: python3 build-token-summary.py [--repo-root PATH] [--out PATH]
"""

import argparse
import json
import statistics
from pathlib import Path

RUNS = [
    ("1", "run1-aggregate.json", "Customer exposure review, graph read + mutation"),
    ("2", "run2-aggregate.json", "Stateful remediation scenario"),
    ("3", "run3-aggregate.json", "Customer exposure review, repeat harness"),
    (
        "4",
        "run4-aggregate.json",
        "MCP + Foundgine vs GraphQL + Hot Chocolate + EF Core",
    ),
    (
        "5",
        "run5-aggregate.json",
        "High-assurance TransferFunds, single transfer vs UNNEST batch",
    ),
    ("5b", "run5b-aggregate.json", "Same client: 8 individual calls vs 1 batch call"),
]


def load(path: Path):
    with open(path, "r", encoding="utf-8-sig") as f:
        return json.load(f)["aggregate"]


def ops_per_call(row):
    ops, calls = row.get("logicalOps"), row.get("toolCalls")
    return ops / calls if ops and calls else 1.0


def main() -> int:
    ap = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    ap.add_argument("--repo-root", default=None)
    ap.add_argument("--out", default=None)
    args = ap.parse_args()
    root = (
        Path(args.repo_root).resolve()
        if args.repo_root
        else Path(__file__).resolve().parents[5]
    )
    base = root / "docs-site/assets/agent-benchmark"
    out = Path(args.out).resolve() if args.out else base / "token-summary.json"

    runs = []
    for run_id, fname, label in RUNS:
        path = base / fname
        if not path.exists():
            continue
        cells = {}
        for r in load(path):
            side = "foundgine" if "Foundgine" in r["implementation"] else "conventional"
            cells.setdefault((r["customers"], r["concurrency"]), {})[side] = r
        tiers = {}
        for (customers, conc), v in sorted(cells.items()):
            if len(v) != 2:
                continue
            c, f = v["conventional"], v["foundgine"]
            if not c.get("estimatedContextTokens") or not f.get(
                "estimatedContextTokens"
            ):
                continue
            c_op = c["estimatedContextTokens"] / ops_per_call(c)
            f_op = f["estimatedContextTokens"] / ops_per_call(f)
            t = tiers.setdefault(
                customers,
                {
                    "c_op": [],
                    "f_op": [],
                    "c_calls": [],
                    "f_calls": [],
                    "c_ops": [],
                    "f_ops": [],
                },
            )
            t["c_op"].append(c_op)
            t["f_op"].append(f_op)
            # Run 1 and Run 3 store tool calls summed over every concurrent task in the cell
            # (56 = 8 tasks x 7 calls); the other runs already store calls per task.
            div = conc if run_id in ("1", "3") else 1
            t["c_calls"].append(c["toolCalls"] / div)
            t["f_calls"].append(f["toolCalls"] / div)
            t["c_ops"].append(c.get("logicalOps") or 1)
            t["f_ops"].append(f.get("logicalOps") or 1)
        rows = []
        for customers, t in sorted(tiers.items()):
            c_op, f_op = statistics.mean(t["c_op"]), statistics.mean(t["f_op"])
            c_calls, f_calls = (
                statistics.mean(t["c_calls"]),
                statistics.mean(t["f_calls"]),
            )
            c_task_ops = statistics.mean(t["c_ops"]) if run_id != "5" else 1
            rows.append(
                {
                    "customers": customers,
                    "cells": len(t["c_op"]),
                    "conventionalToolCalls": round(c_calls, 2),
                    "foundgineToolCalls": round(f_calls, 2),
                    "toolCallReductionPercent": round((1 - f_calls / c_calls) * 100, 1)
                    if c_calls
                    else None,
                    "conventionalContextTokensPerOperation": round(c_op, 1),
                    "foundgineContextTokensPerOperation": round(f_op, 1),
                    # positive = Foundgine puts fewer tokens through the agent; negative = more.
                    "contextReductionPercent": round((1 - f_op / c_op) * 100, 1)
                    if c_op
                    else None,
                }
            )
        if not rows:
            continue
        reds = [r["contextReductionPercent"] for r in rows]
        calls = [r["toolCallReductionPercent"] for r in rows]
        runs.append(
            {
                "run": run_id,
                "label": label,
                "tiers": rows,
                "meanContextReductionPercent": round(statistics.mean(reds), 1),
                "minContextReductionPercent": min(reds),
                "maxContextReductionPercent": max(reds),
                "meanToolCallReductionPercent": round(statistics.mean(calls), 1),
            }
        )

    doc = {
        "schemaVersion": 1,
        "kind": "estimated",
        "method": "chars/4 heuristic over tool payloads, replay mode, normalised per logical operation",
        "caveats": [
            "Estimated agent-facing context, not provider-billed tokens; model reasoning and response tokens are not included.",
            "Service-side work is not tokens: it runs on your own compute and is not priced here.",
            "Absolute figures differ between benchmark sessions; compare the two flows within one run.",
            "Negative values mean the Foundgine flow carried more estimated context per operation than the conventional flow.",
        ],
        "runs": runs,
    }
    out.parent.mkdir(parents=True, exist_ok=True)
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        json.dump(doc, f, indent=2)
        f.write("\n")
    print(f"Wrote {out} ({len(runs)} runs)")
    for r in runs:
        print(
            f"  Run {r['run']:>2}: context {r['meanContextReductionPercent']:>7.1f}% "
            f"[{r['minContextReductionPercent']:.1f}..{r['maxContextReductionPercent']:.1f}]  tool calls {r['meanToolCallReductionPercent']:.0f}% fewer"
        )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
