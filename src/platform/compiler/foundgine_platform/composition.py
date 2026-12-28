"""Semantic composition compilation and stitching model generation
(compiler passes semantic-composition-compilation and stitching-model-generation).

A Composition contract holds references only. Every entity, field and relationship is checked against the generated
vocabularies and relationship graph; join properties come from the graph, never from the contract. A join property that
is not a readable field (for example a `semantic: false` foreign key) is recorded as internal: the executor may read it
to bind a fragment but must not return it.

The stitching model embeds the exact vocabularies the composition was validated against and carries a SHA-256
fingerprint, so a deployed model cannot drift from the vocabulary it was checked with.
Diagnostics: COMPOSITION_DOMAIN_UNKNOWN, COMPOSITION_DOMAIN_DUPLICATE, COMPOSITION_ENTITY_UNKNOWN,
COMPOSITION_ENTITY_AMBIGUOUS, COMPOSITION_ENTITY_NOT_READABLE, COMPOSITION_FIELD_NOT_READABLE,
COMPOSITION_LINK_DUPLICATE, COMPOSITION_RELATIONSHIP_UNKNOWN, COMPOSITION_LINK_DOMAIN_UNREGISTERED,
COMPOSITION_CONCEPT_DUPLICATE, COMPOSITION_FRAGMENT_LIMIT, COMPOSITION_FRAGMENT_DUPLICATE, COMPOSITION_AFTER_INVALID,
COMPOSITION_FIRST_FRAGMENT, COMPOSITION_LINK_MISSING, COMPOSITION_LINK_UNKNOWN, COMPOSITION_LINK_TARGET_MISMATCH,
COMPOSITION_LINK_SOURCE_MISMATCH, COMPOSITION_PARENT_MISSING, COMPOSITION_BIND_INVALID, COMPOSITION_LIST_LIMIT;
STITCHING_FINGERPRINT, STITCHING_REFERENCE (from check_stitching_model).
"""

from __future__ import annotations

import hashlib
import json

from .contracts import Contract
from .diagnostics import Diagnostics

SCHEMA = "foundgine.stitching-model.v1"
MAX_FRAGMENTS = 8
MAX_LIST_VALUES = 50
DEFAULT_TAKE = 100


def _canonical(data) -> str:
    return json.dumps(data, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


def _find(vocab: dict, name: str, version: str | None, where: str, d: Diagnostics):
    versions = [e for e in vocab["entities"] if e["name"] == name]
    if not versions:
        d.error(
            "COMPOSITION_ENTITY_UNKNOWN",
            where,
            f"Domain {vocab['domain']!r} has no entity {name!r}.",
        )
        return None
    if version:
        found = [e for e in versions if e["version"] == version]
        if not found:
            d.error(
                "COMPOSITION_ENTITY_UNKNOWN",
                where,
                f"Entity {name!r} has no version {version!r}.",
            )
            return None
        entity = found[0]
    elif len(versions) > 1:
        d.error(
            "COMPOSITION_ENTITY_AMBIGUOUS",
            where,
            f"Entity {name!r} has versions {sorted(e['version'] for e in versions)}; pin one with `version`.",
        )
        return None
    else:
        entity = versions[0]
    if not entity["readable"]:
        d.error(
            "COMPOSITION_ENTITY_NOT_READABLE",
            where,
            f"Entity {name!r} has no readable fields.",
        )
        return None
    return entity


def _readable(entity: dict, fields, where: str, d: Diagnostics) -> bool:
    ok = True
    for f in fields:
        if f not in entity["fields"]:
            d.error(
                "COMPOSITION_FIELD_NOT_READABLE",
                where,
                f"{entity['name']}.{f} is not a readable field.",
            )
            ok = False
    return ok


def compile_composition(
    contract: Contract, graph: dict, vocabularies: dict, d: Diagnostics
) -> dict | None:
    spec, where = contract.spec, contract.key
    before = len(d.errors)
    domains = {}
    for dom in spec["domains"]:
        if dom["name"] in domains:
            d.error(
                "COMPOSITION_DOMAIN_DUPLICATE",
                where,
                f"Domain {dom['name']!r} is registered twice.",
            )
        elif dom["modelDomain"] not in vocabularies:
            d.error(
                "COMPOSITION_DOMAIN_UNKNOWN",
                where,
                f"Model domain {dom['modelDomain']!r} has no models.",
            )
        else:
            domains[dom["name"]] = dom
    by_model_domain = {dom["modelDomain"]: name for name, dom in domains.items()}
    edges = {(e["from"], e["name"]): e for e in graph["edges"]}
    entity_index = {
        f"{v['domain']}.{e['name']}@{e['version']}": e
        for v in vocabularies.values()
        for e in v["entities"]
    }

    def entity(domain, name, version, w):
        if domain not in domains:
            if domain not in {x["name"] for x in spec["domains"]}:
                d.error(
                    "COMPOSITION_DOMAIN_UNKNOWN",
                    w,
                    f"Domain {domain!r} is not registered by this composition.",
                )
            return None, None
        vocab = vocabularies[domains[domain]["modelDomain"]]
        found = _find(vocab, name, version, w, d)
        return found, (
            f"{vocab['domain']}.{found['name']}@{found['version']}" if found else None
        )

    links = {}
    for link in spec["links"]:
        lw = f"{where}.link.{link['name']}"
        if link["name"] in links:
            d.error("COMPOSITION_LINK_DUPLICATE", lw, "Link names must be unique.")
            continue
        src = link["from"]
        _, sid = entity(src["domain"], src["entity"], src.get("version"), lw)
        if sid is None:
            continue
        edge = edges.get((sid, link["relationship"]))
        if edge is None:
            d.error(
                "COMPOSITION_RELATIONSHIP_UNKNOWN",
                lw,
                f"{sid!r} declares no relationship {link['relationship']!r}.",
            )
            continue
        target_domain = graph["nodes"][edge["to"]]["domain"]
        if target_domain not in by_model_domain:
            d.error(
                "COMPOSITION_LINK_DOMAIN_UNREGISTERED",
                lw,
                f"The relationship leads into model domain {target_domain!r}, which is not registered.",
            )
            continue
        links[link["name"]] = {
            "name": link["name"],
            "from": sid,
            "relationship": edge["name"],
            "to": edge["to"],
            "cardinality": edge["cardinality"],
            "sourceProperty": edge["sourceProperty"],
            "targetProperty": edge["targetProperty"],
        }

    concepts, seen_concepts = [], set()
    for concept in spec["concepts"]:
        cw = f"{where}.concept.{concept['name']}"
        if concept["name"] in seen_concepts:
            d.error(
                "COMPOSITION_CONCEPT_DUPLICATE", cw, "Concept names must be unique."
            )
            continue
        seen_concepts.add(concept["name"])
        sub = concept["subject"]
        sub_entity, sub_id = entity(
            sub["domain"], sub["entity"], sub.get("version"), cw + ".subject"
        )
        if sub_entity:
            _readable(sub_entity, [sub["field"], sub["selectedBy"]], cw + ".subject", d)
        anchors = []
        for anchor in concept["anchors"]:
            a_entity, a_id = entity(
                anchor["domain"],
                anchor["entity"],
                anchor.get("version"),
                cw + ".anchor",
            )
            if a_entity:
                _readable(a_entity, anchor.get("orFields", []), cw + ".anchor", d)
                anchors.append(
                    {"entity": a_id, "orFields": sorted(anchor.get("orFields", []))}
                )
        if not 1 <= len(concept["fragments"]) <= MAX_FRAGMENTS:
            d.error(
                "COMPOSITION_FRAGMENT_LIMIT",
                cw,
                f"A concept needs 1 to {MAX_FRAGMENTS} fragments.",
            )
        done: dict[str, dict] = {}
        for index, fr in enumerate(concept["fragments"]):
            fw = f"{cw}.fragment.{fr['id']}"
            if fr["id"] in done:
                d.error(
                    "COMPOSITION_FRAGMENT_DUPLICATE", fw, "Fragment ids must be unique."
                )
                continue
            f_entity, f_id = entity(fr["domain"], fr["entity"], fr.get("version"), fw)
            if f_entity:
                _readable(f_entity, fr["select"], fw, d)
                _readable(f_entity, fr.get("filters", {}), fw, d)
            after = fr.get("after", [])
            for a in after:
                if a not in done:
                    d.error(
                        "COMPOSITION_AFTER_INVALID",
                        fw,
                        f"after {a!r} must be an earlier fragment.",
                    )
            compiled = {
                "id": fr["id"],
                "entity": f_id,
                "select": sorted(fr["select"]),
                "after": sorted(after),
                "take": fr.get("take", DEFAULT_TAKE),
                "filters": dict(sorted(fr.get("filters", {}).items())),
            }
            if index == 0:
                if fr.get("link") or after or f_id != sub_id:
                    d.error(
                        "COMPOSITION_FIRST_FRAGMENT",
                        fw,
                        "The first fragment must read the concept subject, "
                        "with no link and no after.",
                    )
                compiled["wave"] = 0
            else:
                lk = fr.get("link")
                link = links.get(lk) if lk else None
                parent = done.get(after[0]) if after else None
                if not lk:
                    d.error(
                        "COMPOSITION_LINK_MISSING",
                        fw,
                        "A fragment after the first needs a link.",
                    )
                elif lk not in {l["name"] for l in spec["links"]}:
                    d.error("COMPOSITION_LINK_UNKNOWN", fw, f"Unknown link {lk!r}.")
                elif link is None:
                    pass  # the link itself failed and was reported
                elif parent is None:
                    d.error(
                        "COMPOSITION_PARENT_MISSING",
                        fw,
                        "A linked fragment needs its parent first in `after`.",
                    )
                else:
                    if link["to"] != f_id:
                        d.error(
                            "COMPOSITION_LINK_TARGET_MISMATCH",
                            fw,
                            f"Link {lk!r} ends at {link['to']!r}, not {f_id!r}.",
                        )
                    if link["from"] != parent["entity"]:
                        d.error(
                            "COMPOSITION_LINK_SOURCE_MISMATCH",
                            fw,
                            f"Link {lk!r} starts at {link['from']!r}, "
                            f"not parent {parent['id']!r}.",
                        )
                    if fr.get("bind") is None:
                        d.error(
                            "COMPOSITION_BIND_INVALID",
                            fw,
                            "A linked fragment must declare bind: single, first or map.",
                        )
                    elif fr["bind"] == "map" and parent["take"] > MAX_LIST_VALUES:
                        d.error(
                            "COMPOSITION_LIST_LIMIT",
                            fw,
                            f"Parent {parent['id']!r} may return {parent['take']} rows; "
                            f"a map bind is limited to {MAX_LIST_VALUES}.",
                        )
                    parent_entity = entity_index.get(link["from"])
                    readable = (
                        bool(parent_entity)
                        and link["sourceProperty"] in parent_entity["fields"]
                    )
                    compiled.update(
                        {
                            "link": lk,
                            "bind": fr.get("bind"),
                            "parent": parent["id"],
                            "join": {
                                "parentProperty": link["sourceProperty"],
                                "childProperty": link["targetProperty"],
                                "parentPropertyReadable": readable,
                                "internal": not readable,
                            },
                        }
                    )
                compiled["wave"] = 1 + max(
                    (done[a]["wave"] for a in after if a in done), default=0
                )
            done[fr["id"]] = compiled
        concepts.append(
            {
                "name": concept["name"],
                "note": concept.get("note"),
                "subject": {
                    "entity": sub_id,
                    "field": sub["field"],
                    "selectedBy": sub["selectedBy"],
                },
                "anchors": anchors,
                "fragments": list(done.values()),
                "waves": [
                    [f["id"] for f in done.values() if f["wave"] == w]
                    for w in range(
                        1 + max((f["wave"] for f in done.values()), default=0)
                    )
                ],
            }
        )
    if len(d.errors) > before:
        return None
    for c in concepts:
        if c["note"] is None:
            del c["note"]
    return {
        "domains": {
            n: {
                "modelDomain": x["modelDomain"],
                **({"taskQueue": x["taskQueue"]} if x.get("taskQueue") else {}),
            }
            for n, x in sorted(domains.items())
        },
        "links": sorted(links.values(), key=lambda l: l["name"]),
        "concepts": concepts,
        "limits": {
            "defaultTake": DEFAULT_TAKE,
            "maxFragments": MAX_FRAGMENTS,
            "maxListValues": MAX_LIST_VALUES,
        },
    }


def stitching_model(composition: dict, vocabularies: dict) -> dict:
    used = sorted({d["modelDomain"] for d in composition["domains"].values()})
    payload = {
        "schema": SCHEMA,
        "composition": composition,
        "vocabularies": {n: vocabularies[n] for n in used},
    }
    return {
        **payload,
        "fingerprint": hashlib.sha256(_canonical(payload).encode("utf-8")).hexdigest(),
    }


def check_stitching_model(model: dict) -> list[tuple[str, str]]:
    """Re-validates a stitching model as deployed: fingerprint, then every entity and field it references."""
    payload = {k: v for k, v in model.items() if k != "fingerprint"}
    problems = []
    if hashlib.sha256(_canonical(payload).encode("utf-8")).hexdigest() != model.get(
        "fingerprint"
    ):
        problems.append(
            ("STITCHING_FINGERPRINT", "The model does not match its fingerprint.")
        )
    index = {}
    for vocab in model["vocabularies"].values():
        for e in vocab["entities"]:
            index[f"{vocab['domain']}.{e['name']}@{e['version']}"] = e
    for concept in model["composition"]["concepts"]:
        for fr in concept["fragments"]:
            e = index.get(fr["entity"])
            if e is None:
                problems.append(
                    (
                        "STITCHING_REFERENCE",
                        f"{concept['name']}.{fr['id']}: {fr['entity']} is not in the vocabularies.",
                    )
                )
            else:
                for f in fr["select"]:
                    if f not in e["fields"]:
                        problems.append(
                            (
                                "STITCHING_REFERENCE",
                                f"{concept['name']}.{fr['id']}: {f} is not readable.",
                            )
                        )
    return problems
