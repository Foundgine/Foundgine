"""Reference executor for compiled grounding plans (spec 12).

Pure and deterministic: adapters, the source-permission check and the clock are injected. Authorization (claims, tenant,
source permissions) is enforced before any result is returned, so nothing unauthorized can reach an AI context.
"""

from __future__ import annotations

import statistics
from dataclasses import dataclass


class GroundingAuthorizationError(Exception):
    pass


@dataclass(frozen=True)
class GroundingContext:
    principal: str
    tenant: str
    claims: tuple = ()


def _normalize(hits: list[dict], mode: str) -> list[dict]:
    if mode == "none" or not hits:
        return hits
    scores = [h["score"] for h in hits]
    if mode == "min_max":
        low, high = min(scores), max(scores)
        return [
            dict(h, score=(h["score"] - low) / (high - low) if high > low else 1.0)
            for h in hits
        ]
    mean = statistics.fmean(scores)
    spread = statistics.pstdev(scores)
    return [
        dict(h, score=(h["score"] - mean) / spread if spread else 0.0) for h in hits
    ]


def execute(
    plan: list[dict],
    ranking: dict,
    query: dict,
    context: GroundingContext,
    adapters: dict,
    authorize,
    now: str,
) -> dict:
    gate = plan[0]
    if not context.principal:
        raise GroundingAuthorizationError("An authenticated principal is required.")
    if gate.get("tenantScoped") and not context.tenant:
        raise GroundingAuthorizationError("A tenant is required.")
    missing = sorted(set(gate.get("requiredClaims", [])) - set(context.claims))
    if missing:
        raise GroundingAuthorizationError(f"Missing required claims {missing}.")
    normalization = next(
        (s.get("scoreNormalization", "none") for s in plan if s["step"] == "normalize"),
        "none",
    )
    lists, denied = [], 0
    for step in (s for s in plan if s["step"] == "retrieve"):
        raw = adapters[(step["adapter"], step["capability"])](query, context)
        allowed = []
        for hit in raw:
            if gate.get("tenantScoped") and hit.get("tenant") != context.tenant:
                denied += 1
            elif gate.get("enforceSourcePermissions") and not authorize(
                context, step["source"], hit
            ):
                denied += 1
            else:
                allowed.append(hit)
        allowed.sort(key=lambda h: (-h["score"], h["recordId"]))
        lists.append((step, _normalize(allowed[: step["topK"]], normalization)))
    algorithm = ranking["algorithm"]
    if (
        algorithm in ("weighted", "provider_relevance")
        and normalization == "none"
        and len(lists) > 1
    ):
        raise ValueError(
            "Scores from several sources are not comparable without normalization."
        )
    k = ranking.get("parameters", {}).get("k", 60)
    weights = ranking.get("parameters", {}).get("weights", {})
    merged: dict[str, dict] = {}
    for step, hits in lists:
        for position, hit in enumerate(hits, start=1):
            if algorithm == "reciprocal_rank_fusion":
                gain = 1.0 / (k + position)
            elif algorithm == "weighted":
                gain = weights.get(step["source"], 1) * hit["score"]
            else:
                gain = hit["score"]
            entry = merged.setdefault(
                hit["entity"],
                {
                    "entity": hit["entity"],
                    "content": hit.get("content"),
                    "score": 0.0,
                    "relationships": [],
                    "provenance": [],
                    "untrusted": True,
                },
            )
            entry["score"] = (
                max(entry["score"], gain)
                if algorithm == "provider_relevance"
                else entry["score"] + gain
            )
            for relation in hit.get("relationships", []):
                if relation not in entry["relationships"]:
                    entry["relationships"].append(relation)
            entry["provenance"].append(
                {
                    "sourceId": hit["recordId"],
                    "source": step["source"],
                    "sourceProvider": step["provider"],
                    "retrievalStrategy": step["strategy"],
                    "retrievedAt": now,
                    "relevance": hit["score"],
                    "authorizationContext": {
                        "principal": context.principal,
                        "tenant": context.tenant,
                    },
                }
            )
    top_k = max((s["topK"] for s in plan if s["step"] == "rank"), default=10)
    results = sorted(merged.values(), key=lambda e: (-e["score"], e["entity"]))[:top_k]
    return {"results": results, "denied": denied}
