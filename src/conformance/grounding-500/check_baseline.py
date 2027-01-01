#!/usr/bin/env python3
"""Compare a runner report with baseline-results.json. Known failures may remain; nothing may get worse.

usage: check_baseline.py REPORT [BASELINE]
"""

import json
import pathlib
import sys


def load(path):
    with open(path, encoding="utf-8-sig") as file:
        return {r["Id"]: r for r in json.load(file)}


def compare(baseline, report):
    problems = [
        f"{i}: missing from the report" for i in sorted(baseline.keys() - report.keys())
    ]
    problems += [
        f"{i}: not in the baseline" for i in sorted(report.keys() - baseline.keys())
    ]
    for ident, new in sorted(report.items()):
        old = baseline.get(ident)
        ran = new["Actual"] == "RESOLVED"
        if new["Verdict"] == "ERROR":
            problems.append(f"{ident}: error: {new['Problems']}")
        elif ran and new["Expected"] != "RESOLVED":
            problems.append(
                f"{ident}: ran, but {new['Expected']} is expected: {new['Text']}"
            )
        elif old is None:
            continue
        elif old["Verdict"] == "OUTCOME_OK" and new["Verdict"] != "OUTCOME_OK":
            problems.append(f"{ident}: no longer matches: {new['Problems']}")
        elif ran and (
            old["Actual"] != "RESOLVED"
            or old.get("Capabilities") != new.get("Capabilities")
        ):
            problems.append(
                f"{ident}: now runs {new.get('Capabilities')}, was {old['Actual']} {old.get('Capabilities')}"
            )
    return problems


def main(argv):
    if len(argv) not in (2, 3):
        print(__doc__, file=sys.stderr)
        return 2
    baseline = (
        argv[2]
        if len(argv) == 3
        else pathlib.Path(__file__).with_name("baseline-results.json")
    )
    problems = compare(load(baseline), load(argv[1]))
    for problem in problems:
        print(problem)
    print(f"{len(problems)} regression(s)")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
