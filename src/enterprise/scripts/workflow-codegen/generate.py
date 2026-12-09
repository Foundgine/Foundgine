#!/usr/bin/env python3
"""Validate CRM/ERP workflow plans and emit deterministic artifacts.

Usage: python generate.py [--check]
Reads <domain>/definition/workflows.yaml (root + include list), validates every plan, normalizes `native` plans to the
execution IR and writes generated/workflow-ir.v1.json: the native plans as IR plus source fingerprints, which is what the runtimes
interpret. Deferred plans are validated but have no generated output; the YAML is their only representation.
Handwritten workflows stay registered until the parity gate (scripts/workflow-codegen/README.md) passes.
"""
from __future__ import annotations

import argparse
import json
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import plan_ir  # noqa: E402
import planio  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parents[2]
SOURCES = [("CRM", ROOT / "crm/definition/workflows.yaml"), ("ERP", ROOT / "erp/definition/workflows.yaml")]
CONTRACTS_JAVA = ROOT / "temporal/workflows/src/main/java/com/enterprise/orchestration/Contracts.java"
GENERATED = ROOT / "generated"
MODES = {"native", "deferred"}


class PlanError(plan_ir.PlanError):
    pass


# Java types a plan may name besides Contracts records: nested types of a workflow interface or of the stitch library.
TYPE_SOURCES = [ROOT / "temporal/workflows/src/main/java", ROOT.parents[1] / "src/java/foundgine-workflow/src/main/java"]


def contract_names():
    """Fully qualified type names a plan's input/result may use: `Contracts.X` plus nested `Outer.Inner` types."""
    names = {"Contracts." + n for n in re.findall(r"public record (\w+)\(", CONTRACTS_JAVA.read_text(encoding="utf-8"))}
    for base in TYPE_SOURCES:
        if not base.exists(): continue
        for path in base.rglob("*.java"):
            text = path.read_text(encoding="utf-8")
            outer = re.search(r"public\s+(?:final\s+)?(?:class|interface)\s+(\w+)", text)
            if outer and path.stem == outer.group(1):
                for inner in re.findall(r"^\s+(?:public\s+)?record\s+(\w+)\(", text, re.M):
                    names.add(f"{outer.group(1)}.{inner}")
    # C# records of the CRM workflow contracts (CustomerToCashStart, ApprovalDecision, ...): the CRM workflows are C#.
    for path in (ROOT / "crm/src").rglob("*.cs"):
        names.update(re.findall(r"public sealed record (\w+)\(", path.read_text(encoding="utf-8")))
    return names


def load_domain(domain, path):
    doc, files, fingerprint = planio.load_root(path)
    rel = path.relative_to(ROOT)
    plan_ir.req(doc.get("schemaVersion") == 3, f"{rel}: schemaVersion must be 3")
    plan_ir.req(doc.get("domain") == domain, f"{rel}: domain must be {domain}")
    workflows, names = doc["workflows"], set()
    plan_ir.req(workflows, f"{rel}: no workflows included")
    for wf in workflows:
        name = wf.get("name", "<unnamed>")
        where = f"{rel}:{name}"
        plan_ir.req(name not in names, f"{where}: duplicate workflow")
        names.add(name)
        plan_ir.req(wf.get("engine") == "temporal", f"{where}: engine must be temporal")
        plan_ir.req(wf.get("domain") == domain, f"{where}: workflow must remain in the {domain} domain")
        plan_ir.req(wf.get("definitionStatus") == "declarative", f"{where}: definitionStatus must be declarative")
        plan_ir.req(wf.get("implementation") == "handwritten-parity-required", f"{where}: handwritten implementation must remain until parity")
        plan_ir.req(wf.get("taskQueue") and wf.get("input") and wf.get("result"), f"{where}: taskQueue, input and result are required")
        gen = wf.get("generation") or {}
        plan_ir.req(gen.get("mode") in MODES, f"{where}: generation.mode must be one of {sorted(MODES)}")
        if gen["mode"] == "deferred":
            plan_ir.req(gen.get("reason"), f"{where}: a deferred plan states why")
    return workflows, [str(f.relative_to(ROOT)) for f in files], fingerprint


def build():
    names = contract_names()
    authored, native, sources = [], [], {}
    for domain, path in SOURCES:
        workflows, files, fingerprint = load_domain(domain, path)
        sources[domain] = {"files": files, "fingerprint": fingerprint}
        for wf in workflows:
            authored.append(wf)
            if wf["generation"]["mode"] == "native":
                native.append(plan_ir.normalize(wf, names, str(path.relative_to(ROOT))))
    authored.sort(key=lambda w: (w["domain"], w["name"]))
    native.sort(key=lambda w: (w["domain"], w["name"]))
    ir = {"schema": "foundgine.workflow-ir.v1", "sources": sources, "workflows": native}
    return {"workflow-ir.v1.json": ir}, len(authored)


def main():
    ap = argparse.ArgumentParser(); ap.add_argument("--check", action="store_true"); args = ap.parse_args()
    try:
        outputs, total = build()
    except (plan_ir.PlanError, planio.PlanLoadError) as exc:
        print(f"ERROR {exc}", file=sys.stderr); return 1
    drift = False
    for name, doc in outputs.items():
        path, text = GENERATED / name, json.dumps(doc, indent=2, ensure_ascii=False) + "\n"
        if args.check:
            if not path.exists() or path.read_text(encoding="utf-8").replace("\r\n", "\n") != text:
                print(f"DRIFT {path.relative_to(ROOT)}"); drift = True
            else:
                print(f"ok    {path.relative_to(ROOT)}")
        else:
            path.parent.mkdir(parents=True, exist_ok=True); path.write_text(text, encoding="utf-8")
            print(f"wrote {path.relative_to(ROOT)}")
    n = len(outputs["workflow-ir.v1.json"]["workflows"])
    print(f"Validated {total} plans ({n} native, rest deferred).")
    return 1 if drift else 0


if __name__ == "__main__":
    raise SystemExit(main())
