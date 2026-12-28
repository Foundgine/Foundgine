"""Business service contract compilation.

A Service names a reusable business capability and its natural-language intent examples.
The implementation is either a host-owned handler or an existing compiled Workflow;
services never become protocol endpoints or an alternative workflow engine.
"""

from __future__ import annotations

from .contracts import Contract
from .diagnostics import Diagnostics
from .registry import Registries


def compile_service(
    service: Contract, r: Registries, bindings: dict, workflows: dict, d: Diagnostics
) -> dict | None:
    where, spec = service.key, service.spec
    before = len(d.errors)
    capability_ids = sorted(spec["capabilities"])
    for capability in capability_ids:
        if capability not in r.capabilities:
            d.error(
                "SERVICE_CAPABILITY_UNKNOWN",
                where,
                f"Unknown capability {capability!r}.",
            )

    integration = spec.get("integration")
    declared_domain = spec.get("domain")
    if declared_domain and not any(
        m.spec["domain"] == declared_domain for m in r.models.values()
    ):
        d.error(
            "SERVICE_DOMAIN_UNKNOWN",
            where,
            f"Domain {declared_domain!r} has no registered semantic models.",
        )
    if integration:
        if integration not in r.integrations:
            d.error(
                "SERVICE_INTEGRATION_UNKNOWN",
                where,
                f"Integration {integration!r} is not registered.",
            )
        elif integration not in bindings:
            d.error(
                "SERVICE_INTEGRATION_UNRESOLVED",
                where,
                f"Integration {integration!r} did not compile; fix it first.",
            )
        else:
            supported = r.capability_closure(
                bindings[integration]["resolution"]["capabilities"]
            )
            for capability in capability_ids:
                if capability in r.capabilities and capability not in supported:
                    d.error(
                        "SERVICE_CAPABILITY_UNSUPPORTED",
                        where,
                        f"Integration {integration!r} does not declare {capability!r}.",
                    )

    evidence_refs = {}
    for boundary in ("input", "output"):
        reference = spec.get(boundary)
        if reference is None:
            continue
        evidence_key = f"{reference['name']}@{reference['version']}"
        evidence = r.evidence.get(evidence_key)
        if evidence is None:
            d.error(
                "SERVICE_EVIDENCE_UNKNOWN",
                where,
                f"{boundary} Evidence contract {evidence_key!r} is not registered.",
            )
        else:
            evidence_refs[boundary] = {
                "name": evidence.name,
                "version": evidence.version,
                "fields": evidence.spec["fields"],
            }

    implementation = spec["implementation"]
    compiled_implementation = dict(implementation)
    if implementation["type"] == "workflow":
        workflow_name = implementation["workflow"]
        if workflow_name not in r.workflows:
            d.error(
                "SERVICE_WORKFLOW_UNKNOWN",
                where,
                f"Workflow {workflow_name!r} is not registered.",
            )
        elif workflow_name not in workflows:
            d.error(
                "SERVICE_WORKFLOW_UNRESOLVED",
                where,
                f"Workflow {workflow_name!r} did not compile; fix it first.",
            )
        else:
            workflow_input = workflows[workflow_name].get("input")
            service_input = spec.get("input")
            if service_input != workflow_input:
                d.error(
                    "SERVICE_WORKFLOW_INPUT_MISMATCH",
                    where,
                    "A workflow-backed Service must declare the same input Evidence contract as its Workflow.",
                )

    if len(d.errors) > before:
        return None

    result = {
        "version": service.version,
        "description": spec["description"],
        "intent": {
            "examples": list(spec["intent"]["examples"]),
            "terms": sorted(spec["intent"].get("terms", [])),
            "aliasWeights": dict(
                sorted(spec["intent"].get("aliasWeights", {}).items())
            ),
        },
        "capabilities": capability_ids,
        "implementation": compiled_implementation,
        "requiredClaims": sorted(spec.get("requiredClaims", [])),
    }
    if integration:
        result["integration"] = integration
    if declared_domain:
        result["domain"] = declared_domain
    result.update(evidence_refs)
    return result
