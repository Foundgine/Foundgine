"""Workflow mapping generation (compiler pass workflow-mapping-generation).

Binds each step of a Workflow contract to a model, an integration binding and a capability, resolves `via`
relationship traversals against the relationship graph, and orders steps into dependency waves.
Diagnostics: WORKFLOW_STEP_DUPLICATE, WORKFLOW_MODEL_UNKNOWN, WORKFLOW_CAPABILITY_UNKNOWN,
WORKFLOW_INTEGRATION_UNKNOWN, WORKFLOW_INTEGRATION_MODEL_MISMATCH, WORKFLOW_INTEGRATION_UNRESOLVED,
WORKFLOW_INTEGRATION_UNBOUND, WORKFLOW_INTEGRATION_AMBIGUOUS, WORKFLOW_CAPABILITY_UNSUPPORTED,
WORKFLOW_AFTER_UNKNOWN, WORKFLOW_VIA_UNKNOWN_STEP, WORKFLOW_VIA_RELATIONSHIP_UNKNOWN, WORKFLOW_VIA_TARGET_MISMATCH,
WORKFLOW_SELECT_UNKNOWN, WORKFLOW_SELECT_NOT_READABLE, WORKFLOW_CYCLE.
"""

from __future__ import annotations

from .contracts import Contract
from .diagnostics import Diagnostics
from .registry import Registries
from .relationships import model_id, resolve_model


def _supporting(
    model: str, capability: str, r: Registries, bindings: dict
) -> list[str]:
    result = []
    for name, binding in sorted(bindings.items()):
        bound = resolve_model(binding["model"], "", r)
        if (
            bound is not None
            and model_id(bound) == model
            and capability
            in r.capability_closure(binding["resolution"]["capabilities"])
        ):
            result.append(name)
    return result


def waves(deps: dict[str, set]) -> tuple[list[list[str]], list[str]]:
    remaining, done, result = {k: set(v) for k, v in deps.items()}, set(), []
    while remaining:
        ready = sorted(k for k, v in remaining.items() if v <= done)
        if not ready:
            return result, sorted(remaining)
        result.append(ready)
        done.update(ready)
        for k in ready:
            del remaining[k]
    return result, []


def compile_workflow(
    workflow: Contract,
    r: Registries,
    graph: dict,
    vocabularies: dict,
    bindings: dict,
    d: Diagnostics,
) -> dict | None:
    where, spec = workflow.key, workflow.spec
    before = len(d.errors)
    edges = {(e["from"], e["name"]): e for e in graph["edges"]}
    input_contract = None
    if spec.get("input") is not None:
        input_ref = spec["input"]
        input_key = f"{input_ref['name']}@{input_ref['version']}"
        input_contract = r.evidence.get(input_key)
        if input_contract is None:
            d.error(
                "WORKFLOW_INPUT_EVIDENCE_UNKNOWN",
                where,
                f"Input Evidence contract {input_key!r} is not registered.",
            )
    ids: dict[str, dict] = {}
    for step in spec["steps"]:
        if step["id"] in ids:
            d.error(
                "WORKFLOW_STEP_DUPLICATE",
                f"{where}.{step['id']}",
                "Step ids must be unique.",
            )
        ids[step["id"]] = step
    resolved: dict[str, dict] = {}
    for step in spec["steps"]:
        sw = f"{where}.{step['id']}"
        model = resolve_model(step["model"], "", r)
        if model is None:
            d.error(
                "WORKFLOW_MODEL_UNKNOWN",
                sw,
                f"Model {step['model']!r} is not registered.",
            )
            continue
        mid, capability = model_id(model), step["capability"]
        if capability not in r.capabilities:
            d.error(
                "WORKFLOW_CAPABILITY_UNKNOWN", sw, f"Unknown capability {capability!r}."
            )
            continue
        name = step.get("integration")
        if name:
            if name not in r.integrations:
                d.error(
                    "WORKFLOW_INTEGRATION_UNKNOWN",
                    sw,
                    f"Integration {name!r} is not registered.",
                )
                continue
            if name not in bindings:
                d.error(
                    "WORKFLOW_INTEGRATION_UNRESOLVED",
                    sw,
                    f"Integration {name!r} did not compile; fix it first.",
                )
                continue
            bound = resolve_model(bindings[name]["model"], "", r)
            if bound is None or model_id(bound) != mid:
                d.error(
                    "WORKFLOW_INTEGRATION_MODEL_MISMATCH",
                    sw,
                    f"Integration {name!r} is bound to "
                    f"{bindings[name]['model']!r}, not {mid!r}.",
                )
                continue
            if capability not in r.capability_closure(
                bindings[name]["resolution"]["capabilities"]
            ):
                d.error(
                    "WORKFLOW_CAPABILITY_UNSUPPORTED",
                    sw,
                    f"Integration {name!r} does not declare {capability!r}.",
                )
                continue
        else:
            candidates = _supporting(mid, capability, r, bindings)
            if not candidates:
                d.error(
                    "WORKFLOW_INTEGRATION_UNBOUND",
                    sw,
                    f"No integration binds {mid!r} with capability {capability!r}.",
                )
                continue
            if len(candidates) > 1:
                d.error(
                    "WORKFLOW_INTEGRATION_AMBIGUOUS",
                    sw,
                    f"Integrations {candidates} all bind {mid!r}; name one.",
                )
                continue
            name = candidates[0]
        entity = next(
            e
            for e in vocabularies[model.spec["domain"]]["entities"]
            if (e["name"], e["version"]) == (model.spec["name"], model.spec["version"])
        )
        select = step.get("select") or entity["fields"]
        input_bindings = {}
        for model_field, binding in sorted(step.get("where", {}).items()):
            model_property = next(
                (
                    p
                    for p in model.spec.get("properties", [])
                    if p["name"] == model_field
                ),
                None,
            )
            if model_property is None or model_field not in entity["fields"]:
                d.error(
                    "WORKFLOW_FILTER_FIELD_UNKNOWN",
                    sw,
                    f"Filter field {model_field!r} is not a readable field of {mid!r}.",
                )
                continue
            if input_contract is None:
                d.error(
                    "WORKFLOW_FILTER_INPUT_UNDECLARED",
                    sw,
                    "A step input filter requires spec.input Evidence.",
                )
                continue
            input_field = binding["input"]
            evidence_field = next(
                (f for f in input_contract.spec["fields"] if f["name"] == input_field),
                None,
            )
            if evidence_field is None:
                d.error(
                    "WORKFLOW_FILTER_INPUT_FIELD_UNKNOWN",
                    sw,
                    f"Input Evidence has no field {input_field!r}.",
                )
                continue
            input_bindings[model_field] = input_field
        for field in select:
            if field in entity["internalFields"]:
                d.error(
                    "WORKFLOW_SELECT_NOT_READABLE",
                    sw,
                    f"Field {field!r} of {mid!r} is internal.",
                )
            elif field not in entity["fields"]:
                d.error(
                    "WORKFLOW_SELECT_UNKNOWN",
                    sw,
                    f"Field {field!r} is not a property of {mid!r}.",
                )
        res = bindings[name]["resolution"]
        resolved[step["id"]] = {
            "id": step["id"],
            "operation": step["operation"],
            "model": mid,
            "integration": name,
            "adapter": res["adapter"],
            "provider": res["provider"],
            "capability": capability,
            "select": sorted(select),
            "requiredClaims": sorted(
                set(spec.get("requiredClaims", []))
                | set(step.get("requiredClaims", []))
            ),
            **({"inputBindings": input_bindings} if input_bindings else {}),
        }
    deps: dict[str, set] = {}
    for step in spec["steps"]:
        wanted = set(step.get("after", []))
        for dep in sorted(wanted):
            if dep not in ids:
                d.error(
                    "WORKFLOW_AFTER_UNKNOWN",
                    f"{where}.{step['id']}",
                    f"Step {dep!r} does not exist.",
                )
        via = step.get("via")
        if via:
            wanted.add(via["from"])
            sw = f"{where}.{step['id']}"
            parent = resolved.get(via["from"])
            if via["from"] not in ids or via["from"] == step["id"]:
                d.error(
                    "WORKFLOW_VIA_UNKNOWN_STEP",
                    sw,
                    f"via.from {via['from']!r} is not another step.",
                )
            elif parent and step["id"] in resolved:
                edge = edges.get((parent["model"], via["relationship"]))
                if edge is None:
                    d.error(
                        "WORKFLOW_VIA_RELATIONSHIP_UNKNOWN",
                        sw,
                        f"{parent['model']!r} declares no relationship {via['relationship']!r}.",
                    )
                elif edge["to"] != resolved[step["id"]]["model"]:
                    d.error(
                        "WORKFLOW_VIA_TARGET_MISMATCH",
                        sw,
                        f"Relationship {via['relationship']!r} leads to "
                        f"{edge['to']!r}, not {resolved[step['id']]['model']!r}.",
                    )
                else:
                    resolved[step["id"]]["via"] = {
                        "from": via["from"],
                        "relationship": via["relationship"],
                        "cardinality": edge["cardinality"],
                        "parentProperty": edge["sourceProperty"],
                        "childProperty": edge["targetProperty"],
                    }
                    resolved[via["from"]].setdefault("_joinFields", set()).add(
                        edge["sourceProperty"]
                    )
                    resolved[step["id"]].setdefault("_joinFields", set()).add(
                        edge["targetProperty"]
                    )
        deps[step["id"]] = {x for x in wanted if x in ids and x != step["id"]}
    ordered, stuck = waves(deps)
    if stuck:
        d.error("WORKFLOW_CYCLE", where, f"Steps {stuck} depend on each other.")
    if len(d.errors) > before:
        return None
    for step in resolved.values():
        step["after"] = sorted(deps[step["id"]])
        step["joinFields"] = sorted(step.pop("_joinFields", set()))
    compiled = {
        "requiredClaims": sorted(spec.get("requiredClaims", [])),
        "waves": ordered,
        "steps": [resolved[s["id"]] for s in spec["steps"]],
    }
    if spec.get("input") is not None:
        compiled["input"] = dict(spec["input"])
    if spec.get("description"):
        compiled["description"] = spec["description"]
    if spec.get("intent"):
        compiled["intent"] = {
            "examples": sorted(spec["intent"]["examples"]),
            "terms": sorted(spec["intent"].get("terms", [])),
            "aliasWeights": dict(
                sorted(spec["intent"].get("aliasWeights", {}).items())
            ),
        }
    return compiled
