"""Canonical model IR v1: the language-neutral, resolved form of a YAML schemaVersion 1 document.

Input is the *normalized* document (include-merged, validated, defaults applied by the contract compiler), so the three
implementations only share the lowering rules below. The C# (FoundgineCanonicalIr.cs) and Java (FoundgineCanonicalIr.java)
ports must produce byte-identical canonical JSON; src/conformance/configuration/ir/ holds the golden files.

Rules: every resolved value is explicit (null when absent); collections keyed by identity are sorted ordinally; property and
column order is declaration order. See docs/architecture/canonical-ir-v1.md.
"""

from __future__ import annotations

import hashlib
import json
import re

FORMAT = "foundgine.canonical-ir"
VERSION = 1


class CanonicalIrError(ValueError):
    pass


def canonical_json(value) -> str:
    return json.dumps(value, separators=(",", ":"), ensure_ascii=False, sort_keys=True)


def ir_fingerprint(ir: dict) -> str:
    return hashlib.sha256(canonical_json(ir).encode("utf-8")).hexdigest()


def snake_case(name: str) -> str:
    name = re.sub(r"([A-Z]+)([A-Z][a-z])", r"\1_\2", name)
    return re.sub(r"([a-z0-9])([A-Z])", r"\1_\2", name).lower()


def _by(key):
    return lambda items: sorted(items, key=lambda item: item[key])


def _storage(model: dict, db: dict) -> dict:
    declared = [p["name"] for p in model.get("properties", [])]
    identifiers = [
        p["name"]
        for p in model.get("properties", [])
        if p.get("classification") == "identifier"
    ]
    key = (
        list(db.get("key") or []) or identifiers or (["Id"] if "Id" in declared else [])
    )
    columns = []
    for name in declared:
        facets = db.get("columns", {}).get(name, {})
        mapped = db.get("propertyMappings", {}).get(name)
        if isinstance(mapped, dict):
            mapped = mapped.get("column")
        columns.append(
            {
                "property": name,
                "column": facets.get("name") or mapped or snake_case(name),
                "required": facets.get("required", name in key),
                "maxLength": facets.get("maxLength"),
                "precision": facets.get("precision"),
                "scale": facets.get("scale"),
                "valueGeneration": facets.get("valueGeneration"),
            }
        )
    return {
        "connectionRef": db["connectionRef"],
        "schema": db.get("schema") or "public",
        "table": db["table"],
        "key": key,
        "columns": columns,
        "indexes": _by("name")(
            [
                {
                    "name": i["name"],
                    "properties": i["properties"],
                    "unique": i.get("unique", False),
                }
                for i in db.get("indexes", [])
            ]
        ),
        "foreignKeys": _by("name")(
            [
                {
                    "name": f["name"],
                    "properties": f["properties"],
                    "references": f["references"],
                    "onDelete": f.get("onDelete", "restrict"),
                }
                for f in db.get("foreignKeys", [])
            ]
        ),
    }


def build_ir(document: dict, source_fingerprint: str) -> dict:
    if document.get("schemaVersion") != 1:
        raise CanonicalIrError("canonical IR v1 requires schemaVersion 1.")
    models = document.get("models", [])
    versions: dict[str, list[str]] = {}
    for model in models:
        versions.setdefault(model["name"], []).append(model["version"])

    def resolve(target: str, source_version: str) -> str:
        if "@" in target:
            name, _, version = target.partition("@")
            if version in versions.get(name, []):
                return target
        elif source_version in versions.get(target, []):
            return f"{target}@{source_version}"
        elif len(versions.get(target, [])) == 1:
            return f"{target}@{versions[target][0]}"
        raise CanonicalIrError(
            f"relationship target '{target}' cannot be resolved to one model version."
        )

    integrations = document.get("integrations", [])
    db_of = {i["model"]: i["db"] for i in integrations if i["kind"] == "db"}
    out_models = []
    for model in models:
        identity = f"{model['name']}@{model['version']}"
        semantic = model.get("semantic") or {}
        storage = _storage(model, db_of[identity]) if identity in db_of else None
        identifiers = [
            p["name"]
            for p in model.get("properties", [])
            if p.get("classification") == "identifier"
        ]
        key = (
            storage["key"]
            if storage
            else identifiers
            or (
                ["Id"]
                if any(p["name"] == "Id" for p in model.get("properties", []))
                else []
            )
        )
        out_models.append(
            {
                "id": identity,
                "name": model["name"],
                "version": model["version"],
                "type": model.get("type") or "atomic",
                "service": (model.get("ownership") or {}).get("service"),
                "description": model.get("description"),
                "key": key,
                "aliases": sorted(set(semantic.get("aliases", []))),
                "aliasWeights": semantic.get("aliasWeights"),
                "properties": [
                    {
                        "name": p["name"],
                        "type": p["type"],
                        "nullable": p.get("nullable", False),
                        "semantic": p.get("semantic") is not False,
                        "classification": p.get("classification"),
                        "references": p.get("references"),
                        "aliases": sorted(set(p.get("aliases", []))),
                        "aliasWeights": p.get("aliasWeights"),
                    }
                    for p in model.get("properties", [])
                ],
                "relationships": _by("name")(
                    [
                        {
                            "name": r["name"],
                            "target": resolve(r["target"], model["version"]),
                            "cardinality": "many"
                            if str(r.get("cardinality")).lower() == "many"
                            else "one",
                            "sourceProperty": r.get("sourceProperty"),
                            "targetProperty": r.get("targetProperty"),
                            "aliases": sorted(set(r.get("aliases", []))),
                        }
                        for r in semantic.get("relationships", [])
                    ]
                ),
                "operations": _by("id")(
                    [
                        {"id": o["id"], "type": o.get("type")}
                        for o in model.get("operations", [])
                    ]
                ),
                "storage": storage,
            }
        )

    services = _by("id")(
        [
            {
                "id": s["id"],
                "asset": s["persistence"]["asset"],
                "dbContext": s["persistence"]["dbContext"],
                "inbox": (s["persistence"].get("inbox") or {}).get("table"),
                "owns": sorted(s.get("owns", [])),
                "eventsTopic": (s.get("events") or {}).get("topic"),
                "subscriptions": sorted(
                    (
                        {"model": x["model"], "from": x["from"]}
                        for x in s.get("subscriptions", [])
                    ),
                    key=lambda x: (x["model"], x["from"]),
                ),
                "composition": s.get("composition"),
            }
            for s in document.get("services", [])
            if "kind" not in s
        ]
    )

    return {
        "format": FORMAT,
        "version": VERSION,
        "sourceFingerprint": source_fingerprint,
        "domain": {
            key: document["domain"].get(key)
            for key in ("name", "namespace", "version", "description")
        },
        "assets": _by("id")(
            [
                {
                    "id": a["id"],
                    "kind": a.get("kind"),
                    "connectionStringRef": a.get("connectionStringRef"),
                }
                for a in document.get("assets", [])
            ]
        ),
        "models": _by("id")(out_models),
        "services": services,
        "workflows": _by("id")(list(document.get("workflows", []))),
        "workflowBindings": _by("model")(
            [
                {
                    "model": i["model"],
                    "workflow": i["workflow"]["workflowRef"],
                    "taskQueue": i["workflow"].get("taskQueue"),
                }
                for i in integrations
                if i["kind"] == "workflow"
            ]
        ),
        "authorization": document.get("authorization"),
        "federation": (document.get("extensions") or {}).get("foundgine.federation"),
    }
