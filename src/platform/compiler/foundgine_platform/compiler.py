"""Deterministic compiler driver (spec 15-16): contracts in, versioned canonical artifacts and a manifest out.

Pure function of its inputs: no clocks, absolute paths, environment or credentials reach the artifacts.
"""

from __future__ import annotations

import hashlib
import json
from dataclasses import dataclass, field
from pathlib import Path

from . import __version__
from .contracts import (
    PACKAGED,
    PLATFORM_ROOT,
    Contract,
    SchemaRegistry,
    load_contracts,
    validate_document,
)
from .diagnostics import Diagnostics
from .composition import compile_composition, stitching_model
from .grounding import compile_grounding
from .relationships import build_graph, correlation_keys
from .registry import Registries, build
from .v1_import import import_v1
from .vocabulary import build_vocabularies
from .workflows import compile_workflow
from .services import compile_service
from .domain_metadata import build_domain_metadata
from .resolution import resolve_integration

REPO_ROOT = PLATFORM_ROOT.parents[1]
REGISTRY_ROOT = PLATFORM_ROOT / "registries"
PASSES = [
    "contract-discovery-and-schema-resolution",
    "yaml-parsing-and-structural-validation",
    "model-registry-resolution",
    "integration-classification",
    "protocol-and-provider-resolution",
    "adapter-and-extension-compatibility",
    "capability-validation",
    "property-mapping-normalization",
    "mapping-and-transformation-validation",
    "provider-binding-generation",
    "fingerprinting-and-manifest-generation",
    "grounding-contract-resolution",
    "retrieval-provider-resolution",
    "retrieval-capability-validation",
    "grounding-strategy-compilation",
    "retrieval-source-binding",
    "query-plan-generation",
    "ranking-and-fusion-configuration",
    "provenance-and-lineage-generation",
    "grounding-manifest-generation",
    # Executed in dependency order: workflow mapping reads the relationship graph and the vocabularies.
    "relationship-and-correlation-generation",
    "vocabulary-generation",
    "workflow-mapping-generation",
    "semantic-composition-compilation",
    "stitching-model-generation",
    "evidence-contract-resolution",
    "business-service-compilation",
    "intent-domain-metadata-generation",
]
PASSES_NOT_YET: list[str] = []


def canonical(data) -> bytes:
    return (
        json.dumps(data, indent=2, sort_keys=True, ensure_ascii=False) + "\n"
    ).encode("utf-8")


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def display_path(path) -> str:
    """Repository-relative POSIX path; files outside the repository keep only their name (no absolute paths)."""
    path = Path(path).resolve()
    if (
        PACKAGED
    ):  # same names as in a checkout, so the package generates byte-identical manifests
        if path.is_relative_to(PLATFORM_ROOT):
            return "src/platform/" + path.relative_to(PLATFORM_ROOT).as_posix()
        return path.name
    try:
        return path.relative_to(REPO_ROOT).as_posix()
    except ValueError:
        return path.name


@dataclass
class CompileResult:
    diagnostics: Diagnostics
    registries: Registries | None = None
    artifacts: dict = field(default_factory=dict)

    @property
    def ok(self) -> bool:
        return self.diagnostics.ok

    def render(self) -> dict[str, bytes]:
        return {
            path: canonical(content) for path, content in sorted(self.artifacts.items())
        }


def _entries(contracts, build_entry) -> dict:
    return {
        "entries": {
            c.name: build_entry(c) for c in sorted(contracts, key=lambda c: c.name)
        }
    }


def compile_platform(
    inputs, v1_configs=(), registry_root: Path = REGISTRY_ROOT, v1_bound_configs=()
) -> CompileResult:
    d = Diagnostics()
    schemas = SchemaRegistry()
    loaded = load_contracts([registry_root, *inputs], schemas, d)
    loaded = [
        Contract(c.kind, c.name, c.version, c.body, display_path(c.source), c.schema_id)
        for c in loaded
    ]
    loaded += import_v1(v1_configs, v1_bound_configs, schemas, d, display_path)
    if not d.ok:
        return CompileResult(d)
    r = build(loaded, d)
    if not d.ok:
        return CompileResult(d, r)

    bindings, used_adapters, used_ext, used_caps, used_providers = (
        {},
        {},
        set(),
        set(),
        set(),
    )
    for integration in sorted(r.integrations.values(), key=lambda c: c.name):
        binding = resolve_integration(integration, r, d)
        if binding:
            bindings[integration.name] = binding
    grounded = {}
    for grounding in sorted(r.groundings.values(), key=lambda c: c.name):
        compiled = compile_grounding(grounding, r, bindings, d)
        if compiled:
            grounded[grounding.name] = compiled
    if not d.ok:
        return CompileResult(d, r)

    graph = build_graph(r, d)
    vocabularies = build_vocabularies(r, graph, d) if d.ok else {}
    workflows, services, compositions, stitching = {}, {}, {}, {}
    if d.ok:
        for wf in sorted(r.workflows.values(), key=lambda c: c.name):
            compiled = compile_workflow(wf, r, graph, vocabularies, bindings, d)
            if compiled:
                workflows[wf.name] = compiled
        for service in sorted(r.services.values(), key=lambda c: c.name):
            compiled = compile_service(service, r, bindings, workflows, d)
            if compiled:
                services[service.name] = compiled
        for comp in sorted(r.compositions.values(), key=lambda c: c.name):
            compiled = compile_composition(comp, graph, vocabularies, d)
            if compiled:
                compositions[comp.name] = compiled
                stitching[comp.name] = stitching_model(compiled, vocabularies)
    if not d.ok:
        return CompileResult(d, r)

    domain_metadata = build_domain_metadata(r, vocabularies, services, workflows)

    for binding in bindings.values():
        res = binding["resolution"]
        used_adapters[res["adapter"]] = res["adapterVersion"]
        used_ext.update(res["extensions"])
        used_caps.update(res["capabilities"])
        used_providers.add(res["provider"])
    for compiled in grounded.values():
        for source in compiled["sources"]:
            used_adapters[source["adapter"]] = source["adapterVersion"]
            used_ext.update(source["extensions"])
            used_caps.update(source["capabilities"])
            used_providers.add(source["provider"])

    artifacts = {
        "schemas/schema-manifest.v1.json": {
            "entries": {
                sid: {"sha256": sha256(canonical(schema))}
                for sid, schema in sorted(schemas.schemas.items())
            }
        },
        "protocols/protocol-manifest.v1.json": _entries(
            r.protocols.values(),
            lambda c: {
                "versions": c.spec["versions"],
                "integrationKinds": c.spec["integrationKinds"],
            },
        ),
        "providers/provider-manifest.v1.json": _entries(
            r.providers.values(),
            lambda c: {
                "family": c.spec["family"],
                "status": c.spec["status"],
                "lifecycle": c.spec["lifecycle"],
            },
        ),
        "adapters/adapter-manifest.v1.json": _entries(
            r.adapters.values(),
            lambda c: {
                "version": c.version,
                "provider": c.spec["provider"]["name"],
                "protocol": c.spec["protocol"]["name"],
                "integrationKinds": c.spec["integrationKinds"],
                "lifecycle": c.spec["lifecycle"],
                "capabilities": sorted(x["id"] for x in c.spec["capabilities"]),
                "conformance": c.spec["conformance"]["status"],
            },
        ),
        "extensions/extension-manifest.v1.json": _entries(
            r.extensions.values(),
            lambda c: {"family": c.spec["family"], "lifecycle": c.spec["lifecycle"]},
        ),
        "capabilities/capability-manifest.v1.json": {
            "entries": {
                cid: {
                    "interface": c.spec["interface"],
                    "implies": c.spec.get("implies", []),
                }
                for cid, c in sorted(r.capabilities.items())
            }
        },
        "integrations/integration-manifest.v1.json": {
            "entries": dict(sorted(bindings.items()))
        },
        "mappings/property-mappings.v1.json": {
            "entries": {
                name: {
                    "model": b["model"],
                    "validationMode": b["validationMode"],
                    "mappings": b["mappings"],
                }
                for name, b in sorted(bindings.items())
            }
        },
        "grounding/query-plans.v1.json": {
            "entries": {n: g["plan"] for n, g in grounded.items()}
        },
        "grounding/ranking-strategies.v1.json": {
            "entries": {n: g["ranking"] for n, g in grounded.items()}
        },
        "grounding/retrieval-sources.v1.json": {
            "entries": {n: g["sources"] for n, g in grounded.items()}
        },
        "grounding/retrieval-capabilities.v1.json": {
            "entries": {n: g["capabilities"] for n, g in grounded.items()}
        },
        "grounding/grounding-provenance.v1.json": {
            "entries": {n: g["provenance"] for n, g in grounded.items()}
        },
        "grounding/grounding-manifest.v1.json": {
            "entries": {n: g["manifest"] for n, g in grounded.items()}
        },
        "relationships/relationship-graph.v1.json": graph,
        "relationships/correlation-keys.v1.json": correlation_keys(graph),
        "workflows/workflow-mappings.v1.json": {"entries": workflows},
        "services/service-manifest.v1.json": {"entries": services},
        "services/intent-domain-metadata.v1.json": {"entries": domain_metadata},
        "services/evidence-manifest.v1.json": {
            "entries": {
                key: {
                    "description": evidence.spec.get("description"),
                    "fields": evidence.spec["fields"],
                }
                for key, evidence in sorted(r.evidence.items())
            }
        },
        "semantic/compositions.v1.json": {"entries": compositions},
        "stitching/stitching-model.v1.json": {"entries": stitching},
    }
    for domain, vocab in vocabularies.items():
        artifacts[f"vocabulary/{domain.lower()}.vocabulary.v1.json"] = vocab
    contracts = {
        c.key: {
            "fingerprint": sha256(canonical(c.body)),
            "schema": c.schema_id,
            "source": c.source,
            "version": c.version,
        }
        for c in r.all_contracts()
    }
    dependencies = {
        "adapters": dict(sorted(used_adapters.items())),
        "capabilities": {c: r.capabilities[c].version for c in sorted(used_caps)},
        "extensions": {e: r.extensions[e].version for e in sorted(used_ext)},
        "providers": {
            p: {"status": r.providers[p].spec["status"]} for p in sorted(used_providers)
        },
    }
    rendered = {
        path: sha256(canonical(content)) for path, content in sorted(artifacts.items())
    }
    manifest = {
        "artifacts": rendered,
        "compiler": {"name": "foundgine-platform-compiler", "version": __version__},
        "contracts": dict(sorted(contracts.items())),
        "dependencies": dependencies,
        "passes": PASSES,
        "passesNotYetImplemented": PASSES_NOT_YET,
        "security": {
            "credentialsInline": False,
            "groundingAuthorizationBeforeAiContext": True,
            "mandatoryChecks": [
                "authorization",
                "model-constraints",
                "tenant-isolation",
            ],
        },
    }
    manifest["fingerprint"] = sha256(
        canonical(
            {
                "contracts": manifest["contracts"],
                "artifacts": rendered,
                "dependencies": dependencies,
            }
        )
    )
    artifacts["manifest.v1.json"] = manifest
    return CompileResult(d, r, artifacts)
