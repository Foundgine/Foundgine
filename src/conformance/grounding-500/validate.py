#!/usr/bin/env python3
"""Validate the 500 scenario files and report fixture gaps. Needs PyYAML."""

import collections, pathlib, re, sys
import yaml

here = pathlib.Path(__file__).resolve().parent
repo = here.parents[2]
defaults = yaml.safe_load((here / "defaults.yaml").read_text())
models = {}
for f in (repo / defaults["fixture"] / "domains").glob("*/model.yaml"):
    for m in yaml.safe_load(f.read_text())["models"]:
        models[m["name"]] = {p["name"] for p in m["properties"]}
known = set(models) | set(defaults["concepts"])
OUTCOMES = {
    "RESOLVED",
    "NEEDS_CLARIFICATION",
    "UNSUPPORTED",
    "DENIED",
    "EXECUTION_FAILURE",
}


def refs(node):
    """Yield every Entity or Entity.Field named in expected semantics."""
    if isinstance(node, dict):
        for key, value in node.items():
            if key == "root":
                yield value
            elif key == "path":
                yield from value
            elif key == "exists" and isinstance(value, str):
                yield value
            elif key == "field":
                yield value
            elif key in ("where", "range", "count"):
                yield value[0]
            elif key == "aggregate":
                yield value[1]
            else:
                yield from refs(value)
    elif isinstance(node, list):
        if node and isinstance(node[0], str) and re.match(r"[A-Z]\w*\.\w+$", node[0]):
            yield node[0]
        else:
            for item in node:
                yield from refs(item)


def missing(ref):
    entity, _, field = ref.partition(".")
    if entity not in known:
        return entity
    if field and field not in models.get(entity, set()):
        return ref
    return None


errors, seen, suites, outcomes, gaps = (
    [],
    set(),
    collections.Counter(),
    collections.Counter(),
    {},
)
review = golden = 0
for path in sorted((here / "scenarios").glob("*/*.yaml")):
    doc = yaml.safe_load(path.read_text())
    for s in doc["scenarios"]:
        i, e = s["id"], s["expect"]
        if i in seen:
            errors.append(f"{i}: duplicate id")
        seen.add(i)
        suites[doc["suite"]] += 1
        outcomes[e["outcome"]] += 1
        review += bool(s.get("review"))
        golden += "result" in e
        if e["outcome"] not in OUTCOMES:
            errors.append(f"{i}: unknown outcome")
        if not s["input"]["text"]:
            errors.append(f"{i}: empty input")
        if (
            e["outcome"] in OUTCOMES - {"RESOLVED", "EXECUTION_FAILURE"}
            and e["dispatch"] != "forbidden"
        ):
            errors.append(f"{i}: negative outcome must forbid dispatch")
        m = sorted({x for x in map(missing, refs(e.get("semantics", {}))) if x})
        if m:
            gaps[i] = m
            if e["outcome"] == "RESOLVED":
                errors.append(f"{i}: RESOLVED but fixture lacks {m}")

expected = {"A-grounding": 300, "B-security": 100, "C-integrity": 100}
if dict(suites) != expected:
    errors.append(f"suite counts {dict(suites)} != {expected}")
print("scenarios:", len(seen), dict(suites))
print("outcomes:", dict(outcomes))
print("flagged for review:", review)
print("with expected result identities:", golden)
print("scenarios naming something the fixture lacks:", len(gaps))
top = collections.Counter(x for m in gaps.values() for x in m)
print("most referenced gaps:", top.most_common(8))
print("\n".join(errors) or "OK")
sys.exit(bool(errors))
