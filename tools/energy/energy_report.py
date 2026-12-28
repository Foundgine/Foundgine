#!/usr/bin/env python3
"""Joins power samples (energy_meter.py) with the runner's marks and reports energy per run, scenario and arm.

marks.jsonl, one object per measured run, written by the benchmark runner:
  {"arm": "foundgine", "scenario": "c-dynamic-two-domains", "run": 1, "startUtc": "...Z", "endUtc": "...Z",
   "correct": true, "totalTokens": 812, "promptTokens": 700, "completionTokens": 112, "llmCalls": 2, "toolCalls": 1}
An optional {"phase": "idle", "startUtc": ..., "endUtc": ...} mark gives the idle baseline: the machine doing nothing, with
the model server loaded. Active energy = measured energy - idle watts * duration, so the arm that runs longer is not
charged for the machine merely being on.

Energy is the trapezoid integral of watts between the marks, interpolated at the edges, summed over all sources.
"""

import argparse, json, statistics, sys
from datetime import datetime, timezone


def parse_time(value):
    if isinstance(value, (int, float)):
        return float(value)
    return (
        datetime.fromisoformat(value.replace("Z", "+00:00"))
        .astimezone(timezone.utc)
        .timestamp()
    )


def load_samples(path):
    samples = []
    for line in open(path, encoding="utf-8"):
        line = line.strip()
        if line:
            row = json.loads(line)
            samples.append((row["t"], row["watts"]))
    samples.sort(key=lambda s: s[0])
    return samples


def total(watts):
    return sum(watts.values())


def power_at(samples, t):
    """Linear interpolation of total watts at time t; clamps to the nearest sample outside the sampled range."""
    if t <= samples[0][0]:
        return total(samples[0][1])
    if t >= samples[-1][0]:
        return total(samples[-1][1])
    lo, hi = 0, len(samples) - 1
    while hi - lo > 1:
        mid = (lo + hi) // 2
        if samples[mid][0] <= t:
            lo = mid
        else:
            hi = mid
    (t0, w0), (t1, w1) = samples[lo], samples[hi]
    return total(w0) + (total(w1) - total(w0)) * (t - t0) / (t1 - t0)


def energy_joules(samples, start, end):
    if end <= start or not samples:
        return 0.0
    points = [(start, power_at(samples, start))]
    points += [(t, total(w)) for t, w in samples if start < t < end]
    points.append((end, power_at(samples, end)))
    return sum((b[0] - a[0]) * (a[1] + b[1]) / 2 for a, b in zip(points, points[1:]))


def covered(samples, start, end, max_gap=2.0):
    """True when samples exist inside the window with no hole longer than max_gap seconds."""
    inside = [t for t, _ in samples if start <= t <= end]
    edges = [start] + inside + [end]
    return bool(inside) and all(b - a <= max_gap for a, b in zip(edges, edges[1:]))


def build_report(samples, marks):
    idle_windows = [m for m in marks if m.get("phase") == "idle"]
    idle_watts = None
    if idle_windows:
        values = []
        for m in idle_windows:
            s, e = parse_time(m["startUtc"]), parse_time(m["endUtc"])
            values += [total(w) for t, w in samples if s <= t <= e]
        idle_watts = statistics.median(values) if values else None
    runs, skipped = [], []
    for m in marks:
        if m.get("phase") == "idle":
            continue
        s, e = parse_time(m["startUtc"]), parse_time(m["endUtc"])
        if not covered(samples, s, e):
            skipped.append(
                f"{m.get('arm')}/{m.get('scenario')}/run{m.get('run')}: no power samples cover this run"
            )
            continue
        joules = energy_joules(samples, s, e)
        active = joules - idle_watts * (e - s) if idle_watts is not None else None
        runs.append({**m, "seconds": e - s, "joules": joules, "activeJoules": active})
    arms = {}
    for r in runs:
        arms.setdefault(r["arm"], []).append(r)
    summary = {}
    for arm, rs in arms.items():
        n = len(rs)
        correct = sum(1 for r in rs if r.get("correct"))
        tokens = sum(r.get("totalTokens") or 0 for r in rs)
        joules = sum(r["joules"] for r in rs)
        active = sum(r["activeJoules"] for r in rs) if idle_watts is not None else None
        basis = active if active is not None else joules
        summary[arm] = {
            "runs": n,
            "correct": correct,
            "seconds": sum(r["seconds"] for r in rs),
            "totalTokens": tokens,
            "llmCalls": sum(r.get("llmCalls") or 0 for r in rs),
            "toolCalls": sum(r.get("toolCalls") or 0 for r in rs),
            "joules": joules,
            "activeJoules": active,
            "wattHours": joules / 3600,
            "joulesPerRun": joules / n,
            "activeJoulesPerRun": active / n if active is not None else None,
            "joulesPerCorrect": joules / correct if correct else None,
            "activeJoulesPerCorrect": active / correct
            if (active is not None and correct)
            else None,
            "joulesPer1kTokens": joules / tokens * 1000 if tokens else None,
            "tokensPerCorrect": tokens / correct if correct else None,
        }
    return {"idleWatts": idle_watts, "arms": summary, "runs": runs, "skipped": skipped}


def fmt(v, spec=".1f"):
    return "-" if v is None else format(v, spec)


def render(report):
    lines = [
        f"idle baseline: {fmt(report['idleWatts'])} W (active energy subtracts it)"
        if report["idleWatts"] is not None
        else "idle baseline: none recorded; only gross energy is reported",
        "",
    ]
    head = f"{'arm':<16}{'runs':>5}{'ok':>4}{'tokens':>9}{'calls':>6}{'J/run':>9}{'actJ/run':>10}{'J/ok':>9}{'J/1ktok':>9}{'Wh':>9}"
    lines.append(head)
    for arm, s in sorted(report["arms"].items()):
        lines.append(
            f"{arm:<16}{s['runs']:>5}{s['correct']:>4}{s['totalTokens']:>9}{s['llmCalls']:>6}"
            f"{fmt(s['joulesPerRun']):>9}{fmt(s['activeJoulesPerRun']):>10}{fmt(s['joulesPerCorrect']):>9}"
            f"{fmt(s['joulesPer1kTokens']):>9}{fmt(s['wattHours'], '.4f'):>9}"
        )
    lines += [""] + report["skipped"]
    return "\n".join(lines)


def main(argv=None):
    ap = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    ap.add_argument("--samples", required=True)
    ap.add_argument("--marks", required=True)
    ap.add_argument("--json", help="also write the full report here")
    args = ap.parse_args(argv)
    samples = load_samples(args.samples)
    if not samples:
        raise SystemExit("no power samples")
    marks = [json.loads(l) for l in open(args.marks, encoding="utf-8") if l.strip()]
    report = build_report(samples, marks)
    print(render(report))
    if args.json:
        json.dump(report, open(args.json, "w", encoding="utf-8"), indent=2)
    return 1 if report["skipped"] and not report["runs"] else 0


if __name__ == "__main__":
    sys.exit(main())
