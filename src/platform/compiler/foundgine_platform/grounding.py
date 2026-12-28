"""Grounding compilation (spec 9-12; compiler passes 12-20).

Resolves each Grounding contract's sources through the Integration bindings or the registries, validates strategies,
composition and authorization, and emits query plans, ranking strategies, retrieval sources and provenance rules.
Describes behaviour only: execution lives in an adapter and in the reference executor (grounding_runtime).
"""

from __future__ import annotations

from .contracts import Contract
from .diagnostics import Diagnostics
from .registry import Registries
from .resolution import (
    adapter_capabilities,
    candidate_adapters,
    resolve_extensions,
    select_adapter,
)

STRATEGY_CAPABILITY = {
    "lexical": "lexical_search",
    "vector": "vector_search",
    "graph": "graph_search",
    "structured": "structured_query",
    "semantic": "semantic_search",
}
PROVENANCE_FIELDS = [
    "sourceId",
    "sourceProvider",
    "sourceDatasetOrIndex",
    "retrievalStrategy",
    "retrievedAt",
    "authorizationContext",
    "relevance",
    "classification",
]


def _bind_source(
    source: dict, where: str, r: Registries, bindings: dict, d: Diagnostics
) -> dict | None:
    wanted = set(source["capabilities"])
    for cid in sorted(wanted):
        if cid not in r.capabilities:
            d.error("CAPABILITY_UNKNOWN", where, f"Unknown capability {cid!r}.")
            return None
    if source.get("integration"):
        name = source["integration"]
        if name not in r.integrations:
            d.error(
                "INTEGRATION_UNKNOWN", where, f"Integration {name!r} is not registered."
            )
            return None
        binding = bindings.get(name)
        if binding is None:
            d.error(
                "INTEGRATION_UNRESOLVED",
                where,
                f"Integration {name!r} did not compile; fix it first.",
            )
            return None
        res = binding["resolution"]
        if source.get("provider") and source["provider"] != res["provider"]:
            d.error(
                "GROUNDING_SOURCE_MISMATCH",
                where,
                f"Source provider {source['provider']!r} differs from integration provider {res['provider']!r}.",
            )
            return None
        extensions = set(res["extensions"]) | set(source.get("extensions", []))
        adapter = r.adapters[res["adapter"]]
        if not wanted <= adapter_capabilities(adapter, extensions, r):
            missing = sorted(wanted - adapter_capabilities(adapter, extensions, r))
            d.error(
                "CAPABILITY_UNSUPPORTED",
                where,
                f"Adapter {adapter.name!r} bound by integration {name!r} does not implement {missing}.",
            )
            return None
        result = {
            "name": source["name"],
            "integration": name,
            "provider": res["provider"],
            "protocol": res["protocol"],
            "adapter": adapter.name,
            "adapterVersion": adapter.version,
            "capabilities": sorted(wanted),
            "extensions": sorted(extensions),
        }
        connection = binding.get("connection") or {}
        if connection.get("secretRef"):
            result["secretRef"] = connection["secretRef"]
        if connection.get("target"):
            result["target"] = connection["target"]
        return result
    provider_name = source["provider"]
    provider = r.providers.get(provider_name)
    if provider is None:
        d.error(
            "PROVIDER_UNKNOWN",
            where,
            f"Provider {provider_name!r} is not in the Provider Registry.",
        )
        return None
    extensions = resolve_extensions(
        source.get("extensions", []), provider_name, r, d, where
    )
    if extensions is None:
        return None
    candidates = []
    for protocol in provider.spec.get("protocols", []):
        for version in (
            r.protocols[protocol].spec["versions"] if protocol in r.protocols else []
        ):
            for adapter in candidate_adapters(
                r, "grounding", protocol, version, provider_name, None
            ):
                if adapter not in candidates:
                    candidates.append(adapter)
    adapter = select_adapter(candidates, wanted, extensions, r, d, where, provider_name)
    if adapter is None:
        return None
    return {
        "name": source["name"],
        "provider": provider_name,
        "protocol": adapter.spec["protocol"]["name"],
        "adapter": adapter.name,
        "adapterVersion": adapter.version,
        "capabilities": sorted(wanted),
        "extensions": sorted(extensions),
    }


def compile_grounding(
    grounding: Contract, r: Registries, bindings: dict, d: Diagnostics
) -> dict | None:
    spec, where = grounding.spec, grounding.key
    before = len(d.errors)
    authorization, composition = spec["authorization"], spec["composition"]
    if not authorization["enforceSourcePermissions"]:
        d.error(
            "GROUNDING_AUTHORIZATION_REQUIRED",
            where,
            "enforceSourcePermissions must be true: authorization precedes any AI context.",
        )
    if not authorization["tenantScoped"]:
        d.error("GROUNDING_AUTHORIZATION_REQUIRED", where, "tenantScoped must be true.")
    if composition.get("preserveProvenance") is False:
        d.error(
            "GROUNDING_PROVENANCE_REQUIRED",
            where,
            "preserveProvenance cannot be disabled.",
        )
    sources, names = [], set()
    for source in spec["sources"]:
        here = f"{where}/sources/{source['name']}"
        if source["name"] in names:
            d.error(
                "GROUNDING_SOURCE_DUPLICATE",
                here,
                f"Source {source['name']!r} is declared twice.",
            )
            continue
        names.add(source["name"])
        bound = _bind_source(source, here, r, bindings, d)
        if bound:
            sources.append(bound)
    strategies = spec["retrieval"]["strategies"]
    retrieve, offered = [], set()
    for strategy in strategies:
        if strategy == "hybrid":
            continue
        capability = STRATEGY_CAPABILITY[strategy]
        matching = [
            s for s in sources if capability in r.capability_closure(s["capabilities"])
        ]
        if not matching:
            d.error(
                "GROUNDING_STRATEGY_UNSERVED",
                where,
                f"Strategy {strategy!r} needs a source with {capability!r}.",
            )
        for source in matching:
            retrieve.append(
                {
                    "strategy": strategy,
                    "source": source["name"],
                    "capability": capability,
                    "adapter": source["adapter"],
                    "provider": source["provider"],
                }
            )
        offered.add(strategy)
    if "hybrid" in strategies:
        served = {"lexical", "vector"} <= set(strategies) and {
            "lexical",
            "vector",
        } <= offered
        if not served and not any(
            "hybrid_search" in r.capability_closure(s["capabilities"]) for s in sources
        ):
            d.error(
                "GROUNDING_STRATEGY_UNSERVED",
                where,
                "Strategy 'hybrid' needs lexical and vector strategies (or a hybrid_search source).",
            )
    ranking = composition["ranking"]
    normalization = ranking.get("scoreNormalization", "none")
    retrieving = {s["source"] for s in retrieve}
    if (
        ranking["algorithm"] in ("weighted", "provider_relevance")
        and normalization == "none"
        and len(retrieving) > 1
    ):
        d.error(
            "RANKING_SCORES_NOT_COMPARABLE",
            where,
            f"{ranking['algorithm']!r} across several sources needs scoreNormalization min_max or z_score.",
        )
    for weighted in ranking.get("parameters", {}).get("weights") or {}:
        if weighted not in names:
            d.error(
                "GROUNDING_WEIGHT_SOURCE_UNKNOWN",
                where,
                f"Weight for unknown source {weighted!r}.",
            )
    if composition["strategy"] == "single" and len(retrieve) != 1:
        d.error(
            "GROUNDING_COMPOSITION_SINGLE",
            where,
            "Composition 'single' needs exactly one retrieval step.",
        )
    if len(d.errors) > before:
        return None

    top_k = spec["retrieval"].get("topK", 10)
    output = spec.get("output", {})
    plan = [
        {
            "order": 0,
            "step": "authorize",
            "requiredClaims": sorted(authorization.get("requiredClaims", [])),
            "tenantScoped": True,
            "enforceSourcePermissions": True,
        }
    ]
    for step in retrieve:
        plan.append({"order": len(plan), "step": "retrieve", "topK": top_k, **step})
    plan.append(
        {"order": len(plan), "step": "normalize", "scoreNormalization": normalization}
    )
    if composition.get("deduplication", True):
        plan.append({"order": len(plan), "step": "deduplicate", "key": "entity"})
    plan.append(
        {
            "order": len(plan),
            "step": "rank",
            "algorithm": ranking["algorithm"],
            "topK": top_k,
        }
    )
    if output.get("includeRelationships", True):
        plan.append({"order": len(plan), "step": "resolveRelationships"})
    plan.append({"order": len(plan), "step": "provenance"})
    plan.append(
        {
            "order": len(plan),
            "step": "assemble",
            "includeSources": output.get("includeSources", True),
            "includeRelevance": output.get("includeRelevance", True),
        }
    )
    return {
        "plan": plan,
        "ranking": {
            "algorithm": ranking["algorithm"],
            "scoreNormalization": normalization,
            "parameters": ranking.get("parameters", {}),
        },
        "sources": sorted(sources, key=lambda s: s["name"]),
        "capabilities": {
            s["name"]: s["capabilities"]
            for s in sorted(sources, key=lambda s: s["name"])
        },
        "provenance": {"required": True, "fields": PROVENANCE_FIELDS},
        "manifest": {
            "grounding": grounding.name,
            "version": grounding.version,
            "strategies": strategies,
            "topK": top_k,
            "composition": composition["strategy"],
            "deduplication": composition.get("deduplication", True),
            "authorization": {
                "enforceSourcePermissions": True,
                "tenantScoped": True,
                "requiredClaims": sorted(authorization.get("requiredClaims", [])),
                "beforeAiContext": True,
            },
            "output": {
                "includeSources": output.get("includeSources", True),
                "includeRelationships": output.get("includeRelationships", True),
                "includeRelevance": output.get("includeRelevance", True),
            },
            "sources": sorted(names),
        },
    }
