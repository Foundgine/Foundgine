"""YAML v1 bridge: expose configurations written for the C#/Java runtimes as platform Model (and Integration) contracts.

Mirrors the runtime include merge (own entries first, then each included file in order; only list sections may appear
in an included file). Models carry their semantic section (relationships, aliases, per-property `semantic: false`).
With `bind=True` the `db` integrations of the configuration are imported too, resolved through its `assets`.

Inferences, all deliberate and listed here so they are not mistaken for declared facts:
- a relationship target without a version resolves to the only version of that model, or to the highest version
  with an IMPORT_TARGET_VERSION_DEFAULTED warning when several exist;
- `identity` is the set of properties classified `identifier`;
- a db integration without `db.propertyMappings` maps each property to its snake_case column name;
- asset kind `postgres` binds the PostgreSQL provider 16 over postgresql-wire 3.0 (the version used by the existing
  customer bridge).
"""

from __future__ import annotations

import re
from pathlib import Path

import yaml

from .contracts import Contract, SchemaRegistry, Yaml12Loader, validate_document
from .diagnostics import Diagnostics

LIST_SECTIONS = (
    "models",
    "integrations",
    "services",
    "authentication",
    "workflows",
    "mappings",
    "assets",
)
INCLUDE_SECTIONS = frozenset((*LIST_SECTIONS, "extensions", "authorization"))
ASSET_BINDINGS = {
    "postgres": {
        "integrationKind": "database",
        "provider": {"name": "postgresql", "version": "16"},
        "protocol": {"name": "postgresql-wire", "version": "3.0"},
        "capabilities": ["query"],
    }
}


class IncludeError(ValueError):
    pass


def load_v1(path: Path, stack: tuple = ()) -> dict:
    path = Path(path).resolve()
    if path in stack:
        raise IncludeError(
            f"include cycle: {' -> '.join(p.name for p in (*stack, path))}"
        )
    document = yaml.load(path.read_text(encoding="utf-8"), Loader=Yaml12Loader)
    if not isinstance(document, dict):
        raise IncludeError(f"{path.name}: a configuration must be a mapping")
    for relative in document.pop("include", None) or []:
        fragment = load_v1(path.parent / relative, (*stack, path))
        unexpected = sorted(set(fragment) - INCLUDE_SECTIONS)
        if unexpected:
            raise IncludeError(
                f"{relative}: only allowed in the root file: {unexpected}"
            )
        for key, value in fragment.items():
            if key in LIST_SECTIONS:
                document.setdefault(key, []).extend(value)
            else:
                document.setdefault(key, {}).update(value)
    return document


def _version_key(version: str):
    return [int(t) if t.isdigit() else t for t in re.split(r"(\d+)", version) if t]


def _resolve_target(
    target: str, domain: str, versions: dict, where: str, d: Diagnostics
) -> str:
    if "@" in target:
        return target
    found = sorted(versions.get(target, []), key=_version_key)
    if not found:
        return f"{target}@unknown"  # reported by the relationship pass as RELATIONSHIP_TARGET_UNKNOWN
    if len(found) > 1:
        d.warning(
            "IMPORT_TARGET_VERSION_DEFAULTED",
            where,
            f"Relationship target {target!r} has versions {found}; defaulting to {found[-1]!r}. "
            f"Write the target as {target}@<version> to pin it.",
        )
    return f"{target}@{found[-1]}"


def _snake(name: str) -> str:
    return re.sub(r"(?<=[a-z0-9])(?=[A-Z])", "_", name).lower()


def _model_contract(
    model: dict,
    namespace: str,
    versions: dict,
    source: str,
    schemas: SchemaRegistry,
    d: Diagnostics,
) -> Contract | None:
    properties = []
    for prop in model["properties"]:
        imported = {
            "name": prop["name"],
            "type": prop["type"],
            "required": not prop.get("nullable", False),
        }
        for key in ("nullable", "classification", "description", "semantic"):
            if key in prop:
                imported[key] = prop[key]
        properties.append(imported)
    version = model["version"]
    spec = {
        "domain": namespace,
        "name": model["name"],
        "version": version,
        "properties": properties,
    }
    description = model.get("description") or (model.get("semantic") or {}).get(
        "description"
    )
    if description:
        spec["description"] = description
    identity = [
        p["name"] for p in properties if p.get("classification") == "identifier"
    ]
    if identity:
        spec["identity"] = identity
    semantic = model.get("semantic") or {}
    for key in ("aliases", "aliasWeights"):
        if semantic.get(key):
            spec[key] = semantic[key]
    relationships = []
    for rel in semantic.get("relationships") or []:
        where = f"{namespace}.{model['name']}@{version}.{rel.get('name')}"
        item = {
            k: rel[k]
            for k in (
                "name",
                "cardinality",
                "sourceProperty",
                "targetProperty",
                "aliases",
                "aliasWeights",
            )
            if k in rel
        }
        item["target"] = _resolve_target(
            str(rel.get("target", "")), namespace, versions, where, d
        )
        relationships.append(item)
    if relationships:
        spec["relationships"] = relationships
    document = {
        "apiVersion": "foundgine.io/v1",
        "kind": "Model",
        "metadata": {
            "name": f"{namespace}-{model['name']}-{version}".lower().replace(".", "-"),
            "version": "1.0.0",
        },
        "spec": spec,
    }
    return validate_document(document, source, schemas, d)


def _integration_contract(
    entry: dict,
    namespace: str,
    assets: dict,
    models: set,
    source: str,
    schemas: SchemaRegistry,
    d: Diagnostics,
) -> Contract | None:
    where = f"{source}#{entry.get('id')}"
    if entry.get("kind") != "db":
        d.warning(
            "IMPORT_INTEGRATION_SKIPPED",
            where,
            f"Integration kind {entry.get('kind')!r} is not imported "
            f"(only db integrations are bridged).",
        )
        return None
    db = entry.get("db") or {}
    asset = assets.get(db.get("connectionRef"))
    if asset is None:
        d.error(
            "IMPORT_ASSET_UNKNOWN",
            where,
            f"db.connectionRef {db.get('connectionRef')!r} names no declared asset.",
        )
        return None
    binding = ASSET_BINDINGS.get(asset.get("kind"))
    if binding is None:
        d.error(
            "IMPORT_ASSET_KIND_UNSUPPORTED",
            where,
            f"Asset kind {asset.get('kind')!r} has no platform binding.",
        )
        return None
    name, _, version = str(entry.get("model", "")).partition("@")
    if (name, version) not in models:
        d.error(
            "IMPORT_MODEL_UNKNOWN",
            where,
            f"Integration model {entry.get('model')!r} is not declared.",
        )
        return None
    mappings = db.get("propertyMappings")
    spec = {
        "integrationKind": binding["integrationKind"],
        "model": f"{namespace}.{name}@{version}",
        "protocol": dict(binding["protocol"]),
        "provider": dict(binding["provider"]),
        "capabilities": list(binding["capabilities"]),
        "connection": {
            "secretRef": asset.get("connectionStringRef", ""),
            "target": ".".join(x for x in (db.get("schema"), db.get("table")) if x),
        },
    }
    spec["propertyMappings"] = mappings or "__derive__"
    document = {
        "apiVersion": "foundgine.io/v1",
        "kind": "Integration",
        "metadata": {"name": entry["id"], "version": "1.0.0"},
        "spec": spec,
    }
    return document


def import_v1(
    paths, bound_paths, schemas: SchemaRegistry, d: Diagnostics, display_path
) -> list[Contract]:
    """Models from every path; models plus db integrations from the bound paths."""
    contracts = []
    for path, bind in [(p, False) for p in paths] + [(p, True) for p in bound_paths]:
        source = display_path(path)
        try:
            config = load_v1(Path(path))
        except yaml.YAMLError as error:
            d.error("YAML_INVALID", source, str(error).replace("\n", " "))
            continue
        except (OSError, IncludeError) as error:
            d.error("V1_FILE_INVALID", source, str(error).replace("\n", " "))
            continue
        domain = config.get("domain", {})
        namespace = domain.get("namespace", domain.get("name", "Imported"))
        models = config.get("models") or []
        versions: dict[str, list[str]] = {}
        for model in models:
            versions.setdefault(model["name"], []).append(model["version"])
        imported = {}
        for model in models:
            contract = _model_contract(model, namespace, versions, source, schemas, d)
            if contract:
                contracts.append(contract)
                imported[(model["name"], model["version"])] = model
        if not bind:
            continue
        assets = {a.get("id"): a for a in config.get("assets") or []}
        for entry in config.get("integrations") or []:
            document = _integration_contract(
                entry, namespace, assets, set(imported), source, schemas, d
            )
            if document is None:
                continue
            if document["spec"]["propertyMappings"] == "__derive__":
                name, _, version = entry["model"].partition("@")
                document["spec"]["propertyMappings"] = {
                    p["name"]: _snake(p["name"])
                    for p in imported[(name, version)]["properties"]
                }
            contract = validate_document(document, source, schemas, d)
            if contract:
                contracts.append(contract)
    return contracts
