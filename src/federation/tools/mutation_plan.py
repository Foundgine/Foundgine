"""Compile integration/mutations.yaml against the sync plan into the language-neutral mutation plan.

Everything the runtimes would otherwise have to trust is checked here: models are owned by a service with a domain, bindings
point to earlier single-valued nodes and to properties of the same type, and phrases ground to exactly one mutation.
"""

from __future__ import annotations

import hashlib
import json
import pathlib
import re

from yaml_contract import load_with_includes  # path added by platform_check

NAME = re.compile(r"^[A-Za-z][A-Za-z0-9_]{0,63}$")
MAX_ITEMS = 100
WORD = re.compile(r"[a-z0-9]+")


class MutationError(Exception):
    pass


def _load(definitions: pathlib.Path, federation: dict) -> dict | None:
    if not federation.get("mutations"):
        return None
    document = load_with_includes(definitions / federation["mutations"])
    if str(document.get("schemaVersion")) != "1":
        raise MutationError("mutations: schemaVersion must be 1")
    if not document.get("mutations"):
        raise MutationError("mutations: declare at least one mutation")
    return document


def writes(definitions: pathlib.Path, federation: dict, service: dict) -> bool:
    """True when some declared mutation writes a model the service owns (it then needs the ledger tables)."""
    document = _load(definitions, federation)
    owned = {t["model"] for t in service["tables"]}
    if not document:
        return False
    written = [
        n.get("model") for m in document["mutations"] for n in m.get("nodes", [])
    ]
    written += (document.get("open") or {}).get("models", [])
    return any(model in owned for model in written)


def normalize(text: str, filler: set[str]) -> str:
    return " ".join(w for w in WORD.findall(text.lower()) if w not in filler)


def build(definitions: pathlib.Path, sync_plan: dict) -> dict | None:
    federation = load_with_includes(definitions / "integration" / "enterprise.yaml")
    document = _load(definitions, federation)
    if document is None:
        return None
    filler = {str(w).lower() for w in document.get("fillerWords", [])}
    owners = {
        t["model"]: (s, t)
        for s in sync_plan["services"]
        for t in s["tables"]
        if t["type"] == "atomic"
    }
    mutations, names, phrases = [], set(), {}
    for mutation in document["mutations"]:
        name = str(mutation.get("name", ""))
        if not NAME.match(name) or name.lower() in names:
            raise MutationError(
                f"mutation name '{name}' is missing, invalid or duplicated"
            )
        names.add(name.lower())
        normalized = []
        for phrase in mutation.get("phrases", []):
            key = normalize(str(phrase), filler)
            if not key:
                raise MutationError(f"{name}: phrase '{phrase}' is only filler words")
            if phrases.setdefault(key, name) != name:
                raise MutationError(
                    f"{name}: phrase '{phrase}' also grounds to {phrases[key]}"
                )
            if key not in normalized:
                normalized.append(key)
        nodes, earlier, claims = [], {}, set()
        for node in mutation.get("nodes", []):
            where = f"{name}.{node.get('name')}"
            if not NAME.match(str(node.get("name", ""))) or node["name"] in earlier:
                raise MutationError(
                    f"{where}: node name is missing, invalid or duplicated"
                )
            if node.get("model") not in owners:
                raise MutationError(
                    f"{where}: '{node.get('model')}' is not an atomic model of a service"
                )
            service, table = owners[node["model"]]
            if not service.get("domain") or not service.get("events"):
                raise MutationError(
                    f"{where}: owner '{service['id']}' needs a domain and an events topic"
                )
            columns = {c["property"]: c for c in table["columns"]}
            bind = {}
            for prop, source in (node.get("bind") or {}).items():
                source_node, _, source_property = str(source).partition(".")
                if prop not in columns:
                    raise MutationError(f"{where}: unknown bound property '{prop}'")
                if source_node not in earlier:
                    raise MutationError(
                        f"{where}: '{source}' must name an earlier node"
                    )
                if earlier[source_node]["many"]:
                    raise MutationError(
                        f"{where}: cannot bind from the repeated node '{source_node}'"
                    )
                origin = next(
                    (
                        c
                        for c in earlier[source_node]["columns"]
                        if c["property"] == source_property
                    ),
                    None,
                )
                if origin is None or origin["type"] != columns[prop]["type"]:
                    raise MutationError(
                        f"{where}: '{source}' does not exist or is not a {columns[prop]['type']}"
                    )
                if columns[prop]["required"] and not origin["required"]:
                    raise MutationError(
                        f"{where}: required '{prop}' is bound from the optional '{source}'"
                    )
                if earlier[source_node]["optional"]:
                    raise MutationError(
                        f"{where}: cannot bind from the optional node '{source_node}'"
                    )
                bind[prop] = {"node": source_node, "property": source_property}
            entry = {
                "name": node["name"],
                "model": node["model"],
                "modelName": table["name"],
                "service": service["id"],
                "domain": service["domain"],
                "many": node.get("many") in (True, "true"),
                "optional": node.get("optional") in (True, "true"),
                "maxItems": MAX_ITEMS,
                "key": table["key"],
                "bind": bind,
                "columns": [
                    {
                        "property": c["property"],
                        "type": c["type"],
                        "required": c["required"],
                    }
                    for c in table["columns"]
                ],
            }
            earlier[node["name"]] = entry
            nodes.append(entry)
            claims.add(service["domain"] + ".write")
        if not nodes:
            raise MutationError(f"{name}: declare at least one node")
        mutations.append(
            {
                "name": name,
                "version": mutation.get("version", "v1"),
                "description": mutation.get("description", ""),
                "phrases": normalized,
                "claims": sorted(claims),
                "nodes": nodes,
            }
        )
    opened, entities = [], set()
    for model in (document.get("open") or {}).get("models", []):
        if model not in owners:
            raise MutationError(f"open: '{model}' is not an atomic model of a service")
        service, table = owners[model]
        if not service.get("domain") or not service.get("events"):
            raise MutationError(
                f"open: owner '{service['id']}' needs a domain and an events topic"
            )
        if table["name"] in entities:
            raise MutationError(f"open: entity '{table['name']}' is declared twice")
        entities.add(table["name"])
        opened.append(
            {
                "model": model,
                "modelName": table["name"],
                "service": service["id"],
                "domain": service["domain"],
                "claim": service["domain"] + ".write",
                "key": table["key"],
                "columns": [
                    {k: c[k] for k in ("property", "type", "required")}
                    for c in table["columns"]
                ],
            }
        )
    if "openintent" in names:
        raise MutationError("mutation name 'OpenIntent' is reserved")
    plan = {
        "schemaVersion": 1,
        "federation": sync_plan["federation"],
        "syncPlanFingerprint": sync_plan["fingerprint"],
        "fillerWords": sorted(filler),
        "mutations": mutations,
        "open": {"maxOperations": MAX_ITEMS, "entities": opened},
    }
    canonical = json.dumps(
        plan, sort_keys=True, separators=(",", ":"), ensure_ascii=False
    ).encode("utf-8")
    plan["fingerprint"] = hashlib.sha256(canonical).hexdigest()
    return plan


def ledger_sql(service: dict, tenant_column_sql: str) -> str:
    s, ledger = service["schema"], service["mutationLedger"]
    return (
        f"-- <auto-generated /> by src/federation/tools/mutation_plan.py. Do not edit.\n"
        f"-- Service {service['id']}: saga steps, written in the same transaction as the row and its outbox event.\n"
        f"CREATE TABLE {s}.{ledger['steps']} (\n"
        f"    {tenant_column_sql},\n"
        "    mutation_id varchar(128) NOT NULL,\n"
        "    step_id varchar(128) NOT NULL,\n"
        "    status varchar(16) NOT NULL CHECK (status IN ('applying', 'applied', 'compensated')),\n"
        "    model varchar(128) NULL,\n"
        "    request_hash char(64) NULL,\n"
        "    row_key jsonb NULL,\n"
        "    row_version bigint NULL,\n"
        "    event_id varchar(64) NULL,\n"
        "    updated_at timestamptz NOT NULL DEFAULT now(),\n"
        f"    CONSTRAINT pk_{ledger['steps']} PRIMARY KEY (tenant_id, mutation_id, step_id)\n"
        ");\n\n"
        "-- Last version of deleted rows, so a re-created key continues above it (projections drop versions they have seen).\n"
        f"CREATE TABLE {s}.{ledger['versions']} (\n"
        f"    {tenant_column_sql},\n"
        "    model varchar(128) NOT NULL,\n"
        "    aggregate_id varchar(256) NOT NULL,\n"
        "    row_version bigint NOT NULL,\n"
        f"    CONSTRAINT pk_{ledger['versions']} PRIMARY KEY (tenant_id, model, aggregate_id)\n"
        ");\n"
    )
