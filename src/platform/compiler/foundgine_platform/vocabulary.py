"""Vocabulary generation (compiler pass vocabulary-generation).

One vocabulary per model domain, in the foundgine.semantic-vocabulary.v1 shape used by the enterprise CRM/ERP
vocabularies. A field is readable unless the model says `semantic: false`, or classifies it sensitive/personal without
the explicit opt-in `semantic: true`. Everything else is listed as an internal field and never offered to a composer.
Join properties stay out of the vocabulary even when they are internal: joins live in the relationship graph.

Aliases come from `aliases` (default weight 80) and `aliasWeights`; an exact repeat takes the explicit weight.
Diagnostics: VOCABULARY_ALIAS_DUPLICATE (error); VOCABULARY_ALIAS_AMBIGUOUS, VOCABULARY_ALIAS_SHADOWS_ENTITY,
VOCABULARY_KEY_MISSING (warnings).
"""

from __future__ import annotations

from .diagnostics import Diagnostics
from .registry import Registries
from .relationships import model_id, readable_property, unique_models

SCHEMA = "foundgine.semantic-vocabulary.v1"
DEFAULT_ALIAS_WEIGHT = 80


def merged_aliases(owner: str, source: dict, d: Diagnostics) -> list[dict]:
    weights = {a: DEFAULT_ALIAS_WEIGHT for a in source.get("aliases", [])}
    weights.update(source.get("aliasWeights", {}))
    seen: dict[str, str] = {}
    for alias in sorted(weights):
        folded = alias.strip().casefold()
        if not folded:
            d.error("VOCABULARY_ALIAS_DUPLICATE", owner, "Aliases must not be blank.")
        elif folded in seen:
            d.error(
                "VOCABULARY_ALIAS_DUPLICATE",
                owner,
                f"Aliases {seen[folded]!r} and {alias!r} differ only in case.",
            )
        seen[folded] = alias
    return [{"alias": a, "weight": weights[a]} for a in sorted(weights)]


def build_vocabularies(r: Registries, graph: dict, d: Diagnostics) -> dict[str, dict]:
    by_domain: dict[str, list] = {}
    for model in unique_models(r):
        by_domain.setdefault(model.spec["domain"], []).append(model)
    edges: dict[str, list] = {}
    for e in graph["edges"]:
        edges.setdefault(e["from"], []).append(e)
    vocabularies = {}
    for domain, models in sorted(by_domain.items()):
        entities = []
        for model in models:
            spec, mid = model.spec, model_id(model)
            fields = sorted(
                p["name"] for p in spec["properties"] if readable_property(p)
            )
            internal = sorted(
                p["name"] for p in spec["properties"] if not readable_property(p)
            )
            key = (
                spec.get("identity")
                or [
                    p["name"]
                    for p in spec["properties"]
                    if p.get("classification") == "identifier"
                ]
                or [None]
            )[0]
            if key is None:
                d.warning(
                    "VOCABULARY_KEY_MISSING",
                    mid,
                    "The model declares no identity or identifier property.",
                )
            rel_source = {r_["name"]: r_ for r_ in spec.get("relationships", [])}
            relationships = []
            for edge in edges.get(mid, []):
                target = graph["nodes"][edge["to"]]
                relationships.append(
                    {
                        "name": edge["name"],
                        "target": target["name"],
                        "targetDomain": target["domain"],
                        "targetVersion": target["version"],
                        "cardinality": edge["cardinality"].upper(),
                        "aliases": merged_aliases(
                            f"{mid}.{edge['name']}", rel_source[edge["name"]], d
                        ),
                    }
                )
            entity = {
                "name": spec["name"],
                "version": spec["version"],
                "readable": bool(fields),
                "key": key,
                "aliases": merged_aliases(mid, spec, d),
                "fields": fields,
                "internalFields": internal,
                "relationships": relationships,
                "values": {},
            }
            if spec.get("description"):
                entity["description"] = spec["description"]
            entities.append(entity)
        _check_alias_collisions(domain, entities, d)
        vocabularies[domain] = {
            "schema": SCHEMA,
            "domain": domain,
            "entities": entities,
            "generatedFrom": sorted(model_id(m) for m in models),
        }
    return vocabularies


def _check_alias_collisions(domain: str, entities: list, d: Diagnostics) -> None:
    names = {e["name"].casefold(): e["name"] for e in entities}
    best: dict[str, dict[str, int]] = {}
    for entity in (
        entities
    ):  # versions of one entity are one concept: keep the best weight per entity name
        for a in entity["aliases"]:
            slot = best.setdefault(a["alias"].casefold(), {})
            slot[entity["name"]] = max(slot.get(entity["name"], 0), a["weight"])
    for folded, owners in sorted(best.items()):
        if folded in names and names[folded] not in owners:
            d.warning(
                "VOCABULARY_ALIAS_SHADOWS_ENTITY",
                domain,
                f"Alias {folded!r} of {sorted(owners)} is also the name of entity {names[folded]!r}.",
            )
        top = max(owners.values())
        leaders = sorted(n for n, w in owners.items() if w == top)
        if len(leaders) > 1:
            d.warning(
                "VOCABULARY_ALIAS_AMBIGUOUS",
                domain,
                f"Alias {folded!r} resolves equally (weight {top}) to {leaders}; give one a higher weight.",
            )
