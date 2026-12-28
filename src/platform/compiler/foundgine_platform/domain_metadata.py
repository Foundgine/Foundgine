"""Generated cross-domain intent metadata and deterministic workflow grounding primitives.

Domain metadata is a public semantic catalogue, not an execution grant. It deliberately
contains logical contracts and capability identifiers only; provider bindings and secrets
remain private to the domain host.
"""

from __future__ import annotations

import hashlib
import json
import re
from collections import defaultdict

from .relationships import unique_models, model_id, readable_property

SCHEMA = "foundgine.intent-domain-metadata.v1"


def _canonical(value) -> bytes:
    return (
        json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
        + "\n"
    ).encode()


def _weighted_aliases(aliases, weights=None, default=80):
    weights = weights or {}
    values = {value: default for value in aliases or []}
    values.update(weights)
    return [
        {
            "value": value,
            "weight": round(float(weight) / 100.0, 4),
            "weightPercent": int(weight),
        }
        for value, weight in sorted(values.items(), key=lambda item: item[0].casefold())
    ]


def build_domain_metadata(
    r, vocabularies: dict, services: dict, workflows: dict
) -> dict[str, dict]:
    """Build one metadata catalogue per domain from the validated semantic registry."""
    domains: dict[str, dict] = defaultdict(
        lambda: {
            "models": [],
            "mutations": [],
            "services": [],
            "subworkflows": [],
            "evidence": [],
        }
    )
    integrations_by_model: dict[str, list] = defaultdict(list)
    for integration_name, contract in sorted(r.integrations.items()):
        spec = contract.spec
        reference = spec["model"]
        integration = r.models.get(reference)
        if integration:
            integrations_by_model[model_id(integration)].append(integration_name)

    for model in unique_models(r):
        spec = model.spec
        mid = model_id(model)
        vocab_entity = next(
            (
                e
                for e in vocabularies.get(spec["domain"], {}).get("entities", [])
                if e["name"] == spec["name"] and e["version"] == spec["version"]
            ),
            {},
        )
        fields = []
        for prop in sorted(
            (p for p in spec["properties"] if readable_property(p)),
            key=lambda p: p["name"],
        ):
            fields.append(
                {
                    "name": prop["name"],
                    "type": prop["type"],
                    "semantic": True,
                    "aliases": _weighted_aliases(
                        prop.get("aliases"), prop.get("aliasWeights")
                    ),
                }
            )
        relationships = []
        for rel in sorted(spec.get("relationships", []), key=lambda x: x["name"]):
            relationships.append(
                {
                    "name": rel["name"],
                    "target": rel["target"],
                    "cardinality": rel["cardinality"],
                    "aliases": _weighted_aliases(
                        rel.get("aliases"), rel.get("aliasWeights")
                    ),
                }
            )
        domains[spec["domain"]]["models"].append(
            {
                "name": spec["name"],
                "version": spec["version"],
                "description": spec.get("description", ""),
                "aliases": _weighted_aliases(
                    spec.get("aliases"), spec.get("aliasWeights")
                ),
                "fields": fields,
                "relationships": relationships,
                "integrations": sorted(integrations_by_model.get(mid, [])),
            }
        )

    # Services are associated with their explicit integration, or with the domains touched by
    # their referenced workflow. Cross-domain services are emitted in each participating domain.
    for name, contract in sorted(r.services.items()):
        spec = contract.spec
        implementation = spec["implementation"]
        touched = set()
        if spec.get("domain"):
            touched.add(spec["domain"])
        if spec.get("integration") in r.integrations:
            model = r.models.get(r.integrations[spec["integration"]].spec["model"])
            if model:
                touched.add(model.spec["domain"])
        if implementation["type"] == "workflow":
            wf = r.workflows.get(implementation["workflow"])
            if wf:
                for step in wf.spec["steps"]:
                    model = r.models.get(step["model"]) or next(
                        (
                            m
                            for m in unique_models(r)
                            if f"{m.spec['domain']}.{m.spec['name']}@{m.spec['version']}"
                            == step["model"]
                        ),
                        None,
                    )
                    if model:
                        touched.add(model.spec["domain"])
        if not touched and spec.get("domain"):
            touched.add(spec["domain"])
        if not touched:
            continue
        service_meta = {
            "name": name,
            "version": contract.version,
            "description": spec["description"],
            "aliases": _weighted_aliases(
                spec["intent"].get("terms", []), spec["intent"].get("aliasWeights")
            ),
            "intentExamples": sorted(spec["intent"]["examples"]),
            "capabilities": sorted(spec["capabilities"]),
            "input": spec.get("input"),
            "output": spec.get("output"),
            "implementation": {
                "type": implementation["type"],
                **(
                    {"workflow": implementation["workflow"]}
                    if implementation["type"] == "workflow"
                    else {}
                ),
            },
            "requiredClaims": sorted(spec.get("requiredClaims", [])),
        }
        for domain in sorted(touched):
            domains[domain]["services"].append(service_meta)
            for boundary in ("input", "output"):
                evidence_ref = spec.get(boundary)
                if evidence_ref:
                    evidence_key = f"{evidence_ref['name']}@{evidence_ref['version']}"
                    evidence_contract = r.evidence.get(evidence_key)
                    if evidence_contract:
                        domains[domain]["evidence"].append(
                            {
                                "name": evidence_contract.name,
                                "version": evidence_contract.version,
                                "fields": evidence_contract.spec["fields"],
                            }
                        )

    # Workflows are independently discoverable subworkflow candidates, including workflows
    # spanning multiple model domains. Service references are links, not ownership boundaries.
    service_by_workflow: dict[str, list[str]] = defaultdict(list)
    for service_name, service_contract in r.services.items():
        impl = service_contract.spec["implementation"]
        if impl["type"] == "workflow":
            service_by_workflow[impl["workflow"]].append(service_name)
    for workflow_name, workflow_contract in sorted(r.workflows.items()):
        spec = workflow_contract.spec
        touched = set()
        step_models = []
        capabilities = set()
        for step in spec["steps"]:
            model = r.models.get(step["model"]) or next(
                (
                    m
                    for m in unique_models(r)
                    if f"{m.spec['domain']}.{m.spec['name']}@{m.spec['version']}"
                    == step["model"]
                ),
                None,
            )
            if model:
                touched.add(model.spec["domain"])
                step_models.append(
                    {
                        "domain": model.spec["domain"],
                        "name": model.spec["name"],
                        "version": model.spec["version"],
                        "step": step["id"],
                    }
                )
            capabilities.add(step["capability"])
        intent = spec.get("intent", {})
        subworkflow = {
            "name": workflow_name,
            "version": workflow_contract.version,
            "description": spec.get("description", ""),
            "aliases": _weighted_aliases(
                intent.get("terms", []), intent.get("aliasWeights")
            ),
            "intentExamples": sorted(intent.get("examples", [])),
            "models": sorted(
                step_models, key=lambda x: (x["domain"], x["name"], x["step"])
            ),
            "capabilities": sorted(capabilities),
            "services": sorted(service_by_workflow.get(workflow_name, [])),
            "requiredClaims": sorted(spec.get("requiredClaims", [])),
        }
        for domain in sorted(touched):
            domains[domain]["subworkflows"].append(subworkflow)

    # Mutations are represented as declared domain capabilities. This catalogue does not
    # infer writable fields from read metadata; actual mutation contracts remain authoritative.
    for integration_name, contract in sorted(r.integrations.items()):
        model = r.models.get(contract.spec["model"])
        if not model:
            continue
        capabilities = sorted(
            r.capability_closure(contract.spec.get("capabilities", []))
        )
        mutating = [
            c
            for c in capabilities
            if any(
                token in c.casefold()
                for token in (
                    "mutation",
                    "create",
                    "update",
                    "delete",
                    "write",
                    "transaction",
                )
            )
        ]
        if mutating:
            domains[model.spec["domain"]]["mutations"].append(
                {
                    "integration": integration_name,
                    "model": model.spec["name"],
                    "modelVersion": model.spec["version"],
                    "capabilities": mutating,
                }
            )

    result = {}
    for domain, sections in sorted(domains.items()):
        payload = {
            "schema": SCHEMA,
            "domain": domain,
            "metadataVersion": "1.0.0",
            "models": sorted(
                sections["models"], key=lambda x: (x["name"], x["version"])
            ),
            "mutations": sorted(
                sections["mutations"], key=lambda x: (x["model"], x["integration"])
            ),
            "services": sorted(
                sections["services"], key=lambda x: (x["name"], x["version"])
            ),
            "evidence": sorted(
                {(x["name"], x["version"]): x for x in sections["evidence"]}.values(),
                key=lambda x: (x["name"], x["version"]),
            ),
            "subworkflows": sorted(
                sections["subworkflows"],
                key=lambda x: (x["name"], x.get("service", "")),
            ),
        }
        payload["fingerprint"] = hashlib.sha256(_canonical(payload)).hexdigest()
        result[domain] = payload
    return result


def _tokens(value: str) -> set[str]:
    return {
        token for token in re.findall(r"[a-z0-9]+", value.casefold()) if len(token) > 1
    }


def _text_similarity(query: str, candidate: str) -> float:
    q, c = _tokens(query), _tokens(candidate)
    if not q or not c:
        return 0.0
    if query.casefold().strip() == candidate.casefold().strip():
        return 1.0
    return len(q & c) / len(q | c)


def _candidate_score(requirement: str, candidate: dict) -> tuple[float, dict]:
    aliases = candidate.get("aliases", [])
    alias_score = max(
        (
            float(a.get("weight", 0)) * _text_similarity(requirement, a["value"])
            for a in aliases
        ),
        default=0.0,
    )
    field_alias_score = max(
        (
            float(a.get("weight", 0)) * _text_similarity(requirement, a["value"])
            for field in candidate.get("fields", [])
            for a in field.get("aliases", [])
        ),
        default=0.0,
    )
    relationship_alias_score = max(
        (
            float(a.get("weight", 0)) * _text_similarity(requirement, a["value"])
            for rel in candidate.get("relationships", [])
            for a in rel.get("aliases", [])
        ),
        default=0.0,
    )
    description_score = _text_similarity(requirement, candidate.get("description", ""))
    examples_score = max(
        (_text_similarity(requirement, x) for x in candidate.get("intentExamples", [])),
        default=0.0,
    )
    name_score = _text_similarity(requirement, candidate.get("name", ""))
    # Domain aliases, field aliases and relationship aliases all contribute independently.
    # A strong lexical score is still only a proposal, never an execution grant.
    score = (
        0.40 * alias_score
        + 0.15 * examples_score
        + 0.10 * description_score
        + 0.10 * name_score
        + 0.15 * field_alias_score
        + 0.10 * relationship_alias_score
    )
    return round(score, 6), {
        "alias": round(alias_score, 6),
        "intentExample": round(examples_score, 6),
        "description": round(description_score, 6),
        "name": round(name_score, 6),
        "fieldAlias": round(field_alias_score, 6),
        "relationshipAlias": round(relationship_alias_score, 6),
    }


def ground_workflow_requirements(
    requirements: list[str],
    domain_metadata: list[dict],
    *,
    minimum_score: float = 0.20,
    minimum_margin: float = 0.05,
    top_k: int = 5,
) -> dict:
    """Rank services/models for each interpreted requirement; ambiguity is explicit, never auto-executed."""
    if not 0 <= minimum_score <= 1 or not 0 <= minimum_margin <= 1 or top_k < 1:
        raise ValueError("Invalid grounding thresholds or top_k.")
    candidates = []
    for metadata in domain_metadata:
        domain = metadata.get("domain", "")
        for service in metadata.get("services", []):
            candidates.append((domain, "service", service))
        for subworkflow in metadata.get("subworkflows", []):
            candidates.append((domain, "subworkflow", subworkflow))
        for model in metadata.get("models", []):
            candidates.append((domain, "model", model))
    grounded = []
    for requirement in requirements:
        ranked = []
        for domain, kind, candidate in candidates:
            score, evidence = _candidate_score(requirement, candidate)
            if score > 0:
                ranked.append(
                    {
                        "domain": domain,
                        "kind": kind,
                        "name": candidate["name"],
                        "version": candidate.get("version"),
                        "score": score,
                        "evidence": evidence,
                        "capabilities": candidate.get("capabilities", []),
                    }
                )
        ranked.sort(
            key=lambda x: (
                -x["score"],
                x["domain"],
                x["kind"],
                x["name"],
                x.get("version") or "",
            )
        )
        ranked = ranked[:top_k]
        best = ranked[0] if ranked else None
        second = ranked[1]["score"] if len(ranked) > 1 else 0.0
        margin = round(best["score"] - second, 6) if best else 0.0
        status = (
            "unmatched"
            if not best or best["score"] < minimum_score
            else ("ambiguous" if margin < minimum_margin else "candidate")
        )
        grounded.append(
            {
                "requirement": requirement,
                "status": status,
                "confidence": best["score"] if best else 0.0,
                "margin": margin,
                "candidates": ranked,
            }
        )
    return {
        "schema": "foundgine.workflow-grounding.v1",
        "requirements": grounded,
        "complete": bool(grounded)
        and all(x["status"] == "candidate" for x in grounded),
    }
