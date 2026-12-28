#!/usr/bin/env python3
"""Reference implementation of the Foundgine YAML contract: include merge, semantic rules, canonical fingerprint.

A model is a pure contract; an integration (kind db, api or workflow) references one model identity (Name@version)
and owns every provider detail. The C# and Java compilers must enforce the same rules, and
src/conformance/configuration/fixture-manifest.json is the shared expectation list.
"""

from __future__ import annotations

import hashlib
import json
import re
from pathlib import Path

import yaml

LIST_SECTIONS = (
    "models",
    "integrations",
    "services",
    "authentication",
    "workflows",
    "mappings",
    "assets",
)
SCALAR_SECRET = re.compile(r"(Bearer\s|eyJ|-----BEGIN)")


class UniqueKeyLoader(yaml.SafeLoader):
    pass


def _construct_mapping(loader, node, deep=False):
    mapping = {}
    for key_node, value_node in node.value:
        key = loader.construct_object(key_node, deep=deep)
        if key in mapping:
            raise ValueError(f"duplicate YAML mapping key: {key!r}")
        mapping[key] = loader.construct_object(value_node, deep=deep)
    return mapping


UniqueKeyLoader.add_constructor(
    yaml.resolver.BaseResolver.DEFAULT_MAPPING_TAG, _construct_mapping
)


def load_with_includes(path: Path) -> dict:
    """Same merge as the runtime: own entries first, then each included file in order."""
    document = yaml.load(path.read_text(encoding="utf-8"), Loader=UniqueKeyLoader)
    for relative in document.pop("include", []):
        fragment = load_with_includes(path.parent / relative)
        unexpected = (
            set(fragment) - set(LIST_SECTIONS) - {"extensions", "authorization"}
        )
        if unexpected:
            raise ValueError(
                f"{relative}: only allowed in the root file: {sorted(unexpected)}"
            )
        for key, value in fragment.items():
            if key in LIST_SECTIONS:
                document.setdefault(key, []).extend(value)
            elif key == "authorization":
                if key in document:
                    raise ValueError(f"{relative}: authorization is already declared")
                document[key] = value
            else:
                document.setdefault(key, {}).update(value)
    return document


def normalize(document: dict) -> dict:
    result = json.loads(json.dumps(document))
    for model in result.get("models", []):
        if model.get("contractVersion") is None and model.get("version"):
            model["contractVersion"] = model["version"]
        for prop in model.get("properties", []):
            prop.setdefault("nullable", False)
    return result


def fingerprint(document: dict) -> str:
    canonical = json.dumps(
        normalize(document), separators=(",", ":"), ensure_ascii=False, sort_keys=True
    )
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def _strings(node):
    if isinstance(node, str):
        yield node
    elif isinstance(node, dict):
        for value in node.values():
            yield from _strings(value)
    elif isinstance(node, list):
        for value in node:
            yield from _strings(value)


def _db_storage_errors(db: dict, iid: str, models) -> list[str]:
    """Storage facts for the EF Core / JPA scaffolding generators (shape is enforced by the JSON schema)."""
    errors: list[str] = []
    path = f"Integration '{iid}' db"
    names: set[str] = set()
    for kind, items in (
        ("index", db.get("indexes", [])),
        ("foreign key", db.get("foreignKeys", [])),
        ("check", db.get("checks", [])),
    ):
        for item in items:
            name = item.get("name")
            if name is not None:
                if name in names:
                    errors.append(
                        f"{path} declares {kind} name '{name}' more than once."
                    )
                names.add(name)
    for foreign_key in db.get("foreignKeys", []):
        if foreign_key.get("references") not in models:
            errors.append(
                f"{path} foreign key references unknown model '{foreign_key.get('references')}'."
            )
    return errors


def semantic_errors(document: dict) -> list[str]:
    errors: list[str] = []
    if document.get("schemaVersion") != 1:
        errors.append("schemaVersion must be 1.")
    models = {}
    for model in document.get("models", []):
        identity = f"{model.get('name')}@{model.get('version')}"
        if identity in models:
            errors.append(f"Duplicate model identity '{identity}'.")
        models[identity] = model
    services = {s["id"]: s for s in document.get("services", []) if "kind" in s}
    # Hooks and workflow activities may name any declared service (operation or platform), as the C# and Java compilers do.
    service_ids = {s["id"] for s in document.get("services", [])}
    auth = {a["id"] for a in document.get("authentication", [])}
    workflows = {w["id"] for w in document.get("workflows", [])}
    assets = {a["id"] for a in document.get("assets", [])}
    domains, endpoints = {}, {}
    for domain in (
        document.get("extensions", {}).get("foundgine.http", {}).get("domains", [])
    ):
        if "baseUrlRef" not in domain:
            errors.append(f"HTTP domain '{domain.get('id')}' requires baseUrlRef.")
        domains[domain["id"]] = domain
        if domain.get("authenticationRef") and domain["authenticationRef"] not in auth:
            errors.append(
                f"HTTP domain '{domain['id']}' references unknown authentication '{domain['authenticationRef']}'."
            )
        for endpoint in domain.get("endpoints", []):
            endpoints[endpoint["id"]] = domain["id"]
    for item in document.get("authentication", []):
        if SCALAR_SECRET.search(item.get("credentialRef", "")):
            errors.append(
                f"Authentication '{item['id']}' credentialRef must be a host-owned reference, not credential material."
            )
    for mapping in document.get("mappings", []):
        ref = mapping.get("transformRef")
        if ref and services.get(ref, {}).get("kind") != "transformation":
            errors.append(
                f"Mapping '{mapping['id']}' references missing or non-transformation service '{ref}'."
            )
    for workflow in document.get("workflows", []):
        for ref in workflow.get("activityServiceRefs", []):
            if ref not in service_ids:
                errors.append(
                    f"Workflow '{workflow['id']}' references unknown activity service '{ref}'."
                )

    authorization = document.get("authorization")
    if authorization is not None:
        known_names = {model.get("name") for model in document.get("models", [])}
        actor = authorization.get("actor", {})
        if not actor.get("type") or not isinstance(actor.get("claims"), dict):
            errors.append("authorization.actor requires type and a claims mapping.")
        if authorization.get("default", "deny") != "deny":
            errors.append("authorization.default must be 'deny'.")
        for scope in authorization.get("claimScopes", []):
            if scope.get("entity") not in known_names:
                errors.append(
                    f"Authorization claim scope references unknown entity '{scope.get('entity')}'."
                )
        roles = authorization.get("roles", {})
        if not isinstance(roles, dict) or not roles:
            errors.append("authorization.roles must be a non-empty mapping.")
        else:
            for role_name, role in roles.items():
                for entity, rule in role.get("read", {}).items():
                    if entity not in known_names:
                        errors.append(
                            f"Authorization role '{role_name}' references unknown entity '{entity}'."
                        )
                    if rule.get("rowFilter") and not re.fullmatch(
                        r"actor\.[A-Za-z_][\w]*\s*==\s*row\.[A-Za-z_][\w]*",
                        rule["rowFilter"],
                    ):
                        errors.append(
                            f"Authorization role '{role_name}' has unsupported rowFilter '{rule['rowFilter']}'."
                        )
                for section in ("create", "update", "delete"):
                    for entity in role.get(section, []):
                        if entity not in known_names:
                            errors.append(
                                f"Authorization role '{role_name}' {section} references unknown entity '{entity}'."
                            )
    seen_ids: set[str] = set()
    per_model: dict[str, list[dict]] = {identity: [] for identity in models}
    for integration in document.get("integrations", []):
        iid, kind, target = integration["id"], integration["kind"], integration["model"]
        if iid in seen_ids:
            errors.append(f"Duplicate integration id '{iid}'.")
        seen_ids.add(iid)
        if target not in models:
            errors.append(f"Integration '{iid}' references unknown model '{target}'.")
            continue
        per_model[target].append(integration)
        if kind not in integration:
            errors.append(
                f"Integration '{iid}' of kind '{kind}' requires a '{kind}' block."
            )
        stray = [
            other
            for other in ("db", "api", "workflow")
            if other != kind and other in integration
        ]
        if stray:
            errors.append(
                f"Integration '{iid}' of kind '{kind}' must not declare {stray}."
            )
        if kind == "db" and "db" in integration:
            ref = integration["db"]["connectionRef"]
            if assets and ref not in assets:
                errors.append(f"Integration '{iid}' references unknown asset '{ref}'.")
            errors.extend(_db_storage_errors(integration["db"], iid, models))
        if kind == "api" and "api" in integration:
            api = integration["api"]
            if api["domainRef"] not in domains:
                errors.append(
                    f"Integration '{iid}' references unknown HTTP domain '{api['domainRef']}'."
                )
            for ref in api["endpointRefs"]:
                if ref not in endpoints:
                    errors.append(
                        f"Integration '{iid}' references unknown HTTP endpoint '{ref}'."
                    )
                elif endpoints[ref] != api["domainRef"]:
                    errors.append(
                        f"Integration '{iid}' endpoint '{ref}' belongs to HTTP domain '{endpoints[ref]}', not '{api['domainRef']}'."
                    )
            if api.get("authenticationRef") and api["authenticationRef"] not in auth:
                errors.append(
                    f"Integration '{iid}' references unknown authentication '{api['authenticationRef']}'."
                )
        if (
            kind == "workflow"
            and "workflow" in integration
            and integration["workflow"]["workflowRef"] not in workflows
        ):
            errors.append(
                f"Integration '{iid}' references unknown workflow '{integration['workflow']['workflowRef']}'."
            )
        hooks = {h["id"]: h for h in integration.get("hooks", [])}
        for hook in hooks.values():
            htype = hook["type"]
            if htype == "custom" and not hook.get("serviceRef"):
                errors.append(
                    f"Hook '{hook['id']}' of integration '{iid}' is custom and requires serviceRef."
                )
            if htype == "custom" and hook.get("endpointRef"):
                errors.append(
                    f"Hook '{hook['id']}' of integration '{iid}' is custom and must not use endpointRef."
                )
            if hook.get("serviceRef") and hook["serviceRef"] not in service_ids:
                errors.append(
                    f"Hook '{hook['id']}' of integration '{iid}' references unknown service '{hook['serviceRef']}'."
                )
            if hook.get("endpointRef") and hook["endpointRef"] not in endpoints:
                errors.append(
                    f"Hook '{hook['id']}' of integration '{iid}' references unknown endpoint '{hook['endpointRef']}'."
                )
            if hook.get("workflowRef") and hook["workflowRef"] not in workflows:
                errors.append(
                    f"Hook '{hook['id']}' of integration '{iid}' references unknown workflow '{hook['workflowRef']}'."
                )
        operation_ids = {op["id"] for op in models[target].get("operations", [])}
        for op_id, policy in integration.get("operations", {}).items():
            if op_id not in operation_ids:
                errors.append(
                    f"Integration '{iid}' configures operation '{op_id}' which model '{target}' does not declare."
                )
            if policy.get("endpointRef") and policy["endpointRef"] not in endpoints:
                errors.append(
                    f"Integration '{iid}' operation '{op_id}' references unknown endpoint '{policy['endpointRef']}'."
                )
            for ref in policy.get("hookRefs", []):
                if ref not in hooks:
                    errors.append(
                        f"Integration '{iid}' operation '{op_id}' references unknown hook '{ref}'."
                    )

    for identity, bound in per_model.items():
        kinds = [i["kind"] for i in bound]
        if not bound:
            errors.append(f"Model '{identity}' has no integration.")
        if len(kinds) != len(set(kinds)):
            errors.append(
                f"Model '{identity}' has more than one integration of the same kind."
            )
        if sum(k in ("db", "api") for k in kinds) > 1:
            errors.append(
                f"Model '{identity}' must have at most one data-source integration (db or api)."
            )
    if is_platform_document(document):
        errors.extend(platform_errors(document, models))
    for text in _strings(document):
        if SCALAR_SECRET.search(text) and not any("credentialRef" in e for e in errors):
            errors.append("Inline secret material is not allowed.")
            break
    return errors


# ---------------------------------------------------------------------------------------------------------------------
# Declarative model platform (part of the v1 contract). Every error is "[code] $.yaml.path: message"; the code is the stable
# identity the shared fixtures assert (src/conformance/configuration/platform/fixture-manifest.json).
# ---------------------------------------------------------------------------------------------------------------------
CACHE_KEY_PLACEHOLDERS = {"service", "model", "id"}


def _e(code: str, path: str, message: str) -> str:
    return f"[{code}] {path}: {message}"


def error_codes(errors: list[str]) -> set[str]:
    return {m.group(1) for e in errors if (m := re.match(r"\[([a-z0-9-]+)\] ", e))}


def is_platform_document(document: dict) -> bool:
    """The platform rules apply once a document declares a platform service (a service without 'kind') or any model ownership."""
    return any("kind" not in s for s in document.get("services", [])) or any(
        "ownership" in m for m in document.get("models", [])
    )


def _composition_cycle(edges: dict[str, set[str]]) -> list[str] | None:
    state: dict[str, int] = {}
    stack: list[str] = []

    def visit(node: str) -> list[str] | None:
        state[node] = 1
        stack.append(node)
        for target in sorted(edges.get(node, ())):
            if state.get(target) == 1:
                return stack[stack.index(target) :] + [target]
            if state.get(target) is None:
                found = visit(target)
                if found:
                    return found
        stack.pop()
        state[node] = 2
        return None

    for start in sorted(edges):
        if state.get(start) is None:
            found = visit(start)
            if found:
                return found
    return None


def platform_errors(document: dict, models: dict) -> list[str]:
    errors: list[str] = []
    model_list = document.get("models", [])
    asset_ids = {a["id"] for a in document.get("assets", [])}
    services = [
        (i, s) for i, s in enumerate(document.get("services", [])) if "kind" not in s
    ]
    platform = {s["id"]: (i, s) for i, s in services}
    operation_ids = {s["id"] for s in document.get("services", []) if "kind" in s}

    seen: set[str] = set()
    for i, service in services:
        if service["id"] in seen or service["id"] in operation_ids:
            errors.append(
                _e(
                    "duplicate-service-id",
                    f"$.services[{i}].id",
                    f"service id '{service['id']}' is declared more than once.",
                )
            )
        seen.add(service["id"])

    def identity(model: dict) -> str:
        return f"{model.get('name')}@{model.get('version')}"

    # Models: type, ownership, references.
    owner_of: dict[str, str] = {}
    for i, model in enumerate(model_list):
        ident = identity(model)
        if "type" not in model:
            errors.append(
                _e(
                    "model-missing-type",
                    f"$.models[{i}]",
                    f"model '{ident}' must declare type: atomic | composite.",
                )
            )
        ownership = model.get("ownership")
        if ownership is None:
            errors.append(
                _e(
                    "model-missing-ownership",
                    f"$.models[{i}]",
                    f"model '{ident}' must declare ownership.service.",
                )
            )
        else:
            owner_of[ident] = ownership["service"]
            if ownership["service"] not in platform:
                errors.append(
                    _e(
                        "ownership-unknown-service",
                        f"$.models[{i}].ownership.service",
                        f"model '{ident}' is owned by unknown service '{ownership['service']}'.",
                    )
                )
        for j, prop in enumerate(model.get("properties", [])):
            if prop.get("references") and prop["references"] not in models:
                errors.append(
                    _e(
                        "reference-unknown-model",
                        f"$.models[{i}].properties[{j}].references",
                        f"references unknown model '{prop['references']}'.",
                    )
                )

    # Services: persistence, owns, topics, subscriptions, composition, cache.
    asset_users: dict[str, str] = {}
    db_contexts: dict[str, str] = {}
    for i, service in services:
        sid, base = service["id"], f"$.services[{i}]"
        asset = service["persistence"]["asset"]
        if asset not in asset_ids:
            errors.append(
                _e(
                    "unknown-persistence-asset",
                    f"{base}.persistence.asset",
                    f"service '{sid}' references unknown asset '{asset}'.",
                )
            )
        elif asset in asset_users:
            errors.append(
                _e(
                    "shared-persistence-asset",
                    f"{base}.persistence.asset",
                    f"asset '{asset}' is already the persistence of service '{asset_users[asset]}'; services never share a database.",
                )
            )
        else:
            asset_users[asset] = sid
        context = service["persistence"]["dbContext"]
        if context in db_contexts:
            errors.append(
                _e(
                    "duplicate-dbcontext",
                    f"{base}.persistence.dbContext",
                    f"DbContext '{context}' is already used by service '{db_contexts[context]}'.",
                )
            )
        db_contexts.setdefault(context, sid)

        owns = service.get("owns", [])
        for j, ident in enumerate(owns):
            if ident not in models:
                errors.append(
                    _e(
                        "owns-unknown-model",
                        f"{base}.owns[{j}]",
                        f"service '{sid}' owns unknown model '{ident}'.",
                    )
                )
            elif owner_of.get(ident) != sid:
                errors.append(
                    _e(
                        "owns-conflicts-with-ownership",
                        f"{base}.owns[{j}]",
                        f"service '{sid}' lists '{ident}' but the model declares owner '{owner_of.get(ident)}'.",
                    )
                )
        for ident, owner in owner_of.items():
            if owner == sid and ident not in owns:
                errors.append(
                    _e(
                        "owns-missing-model",
                        f"{base}.owns",
                        f"model '{ident}' declares owner '{sid}' but the service does not list it in owns.",
                    )
                )

        if (
            "events" in service
            and service["events"]["topic"] != f"foundgine.api.{sid}.events"
        ):
            errors.append(
                _e(
                    "invalid-topic-name",
                    f"{base}.events.topic",
                    f"must be 'foundgine.api.{sid}.events'.",
                )
            )
        if (
            "runtimeTopic" in service
            and service["runtimeTopic"] != f"foundgine.api.{sid}.runtime"
        ):
            errors.append(
                _e(
                    "invalid-topic-name",
                    f"{base}.runtimeTopic",
                    f"must be 'foundgine.api.{sid}.runtime'.",
                )
            )

        subscribed: set[str] = set()
        for j, sub in enumerate(service.get("subscriptions", [])):
            path = f"{base}.subscriptions[{j}]"
            if sub["model"] in subscribed:
                errors.append(
                    _e(
                        "duplicate-subscription",
                        f"{path}.model",
                        f"model '{sub['model']}' is subscribed more than once.",
                    )
                )
            subscribed.add(sub["model"])
            if sub["model"] not in models:
                errors.append(
                    _e(
                        "subscription-unknown-model",
                        f"{path}.model",
                        f"unknown model '{sub['model']}'.",
                    )
                )
            if sub["from"] not in platform:
                errors.append(
                    _e(
                        "subscription-unknown-service",
                        f"{path}.from",
                        f"unknown service '{sub['from']}'.",
                    )
                )
            elif sub["from"] == sid:
                errors.append(
                    _e(
                        "subscription-from-self",
                        f"{path}.from",
                        "a service cannot subscribe to its own events.",
                    )
                )
            elif sub["model"] in models and owner_of.get(sub["model"]) != sub["from"]:
                errors.append(
                    _e(
                        "subscription-source-not-owner",
                        f"{path}.from",
                        f"service '{sub['from']}' does not own '{sub['model']}' (owner: '{owner_of.get(sub['model'])}').",
                    )
                )

        composition = service.get("composition")
        if composition is not None:
            path = f"{base}.composition"
            target = models.get(composition["model"])
            if target is None or owner_of.get(composition["model"]) != sid:
                errors.append(
                    _e(
                        "composition-model-not-owned",
                        f"{path}.model",
                        f"service '{sid}' composes '{composition['model']}' but does not own it.",
                    )
                )
            elif target.get("type") != "composite":
                errors.append(
                    _e(
                        "composition-model-not-composite",
                        f"{path}.model",
                        f"'{composition['model']}' must be type: composite.",
                    )
                )
            if not service.get("subscriptions"):
                errors.append(
                    _e(
                        "composition-without-sources",
                        path,
                        "a composition needs at least one subscription to a model another service owns.",
                    )
                )
            if (
                composition.get("reconciliation", {}).get("enabled")
                and "interval" not in composition["reconciliation"]
            ):
                errors.append(
                    _e(
                        "reconciliation-missing-interval",
                        f"{path}.reconciliation",
                        "an enabled reconciliation requires interval.",
                    )
                )

            # Inbox-gated composition: the first insert of a composite waits for every required part; an existing
            # composite row is updated immediately (no waiting), so completeness only ever gates insertions.
            parts = composition.get("parts")
            if parts:
                declared: dict[str, dict] = {}
                subscribed_models = {
                    sub["model"] for sub in service.get("subscriptions", [])
                }
                for k, part in enumerate(parts):
                    ppath = f"{path}.parts[{k}]"
                    part_model = part["model"]
                    if part_model in declared:
                        errors.append(
                            _e(
                                "duplicate-composition-part",
                                f"{ppath}.model",
                                f"part '{part_model}' is declared more than once.",
                            )
                        )
                    declared.setdefault(part_model, part)
                    if part_model not in models:
                        errors.append(
                            _e(
                                "composition-part-unknown-model",
                                f"{ppath}.model",
                                f"unknown model '{part_model}'.",
                            )
                        )
                        continue
                    if part_model not in subscribed_models:
                        errors.append(
                            _e(
                                "composition-part-not-subscribed",
                                f"{ppath}.model",
                                f"part '{part_model}' is not among the service's subscriptions.",
                            )
                        )
                    join = part.get("joinProperty")
                    if join is not None and join not in {
                        p["name"] for p in models[part_model].get("properties", [])
                    }:
                        errors.append(
                            _e(
                                "composition-part-unknown-property",
                                f"{ppath}.joinProperty",
                                f"'{join}' is not a property of model '{part_model}'.",
                            )
                        )
                for k, part in enumerate(parts):
                    via = part.get("via")
                    if via is None:
                        continue
                    ppath = f"{path}.parts[{k}].via"
                    if (
                        via["part"] == part["model"]
                        or via["part"] not in declared
                        or via["part"] not in models
                    ):
                        errors.append(
                            _e(
                                "composition-via-unknown-part",
                                f"{ppath}.part",
                                f"via part '{via['part']}' must be another declared part.",
                            )
                        )
                        continue
                    through = next(
                        (
                            p
                            for p in models[via["part"]].get("properties", [])
                            if p["name"] == via["property"]
                        ),
                        None,
                    )
                    if through is None:
                        errors.append(
                            _e(
                                "composition-part-unknown-property",
                                f"{ppath}.property",
                                f"'{via['property']}' is not a property of model '{via['part']}'.",
                            )
                        )
                    elif through.get("references") != part["model"]:
                        errors.append(
                            _e(
                                "composition-via-not-reference",
                                f"{ppath}.property",
                                f"'{via['property']}' on '{via['part']}' does not reference '{part['model']}'.",
                            )
                        )
                if not any(part.get("required", True) for part in parts):
                    errors.append(
                        _e(
                            "composition-no-required-part",
                            f"{path}.parts",
                            "at least one part must be required, otherwise nothing gates the first insert.",
                        )
                    )
                if "inbox" not in service.get("persistence", {}):
                    errors.append(
                        _e(
                            "composition-parts-missing-inbox",
                            f"{base}.persistence",
                            "a composition with parts needs persistence.inbox so received events are recorded before the composite is written.",
                        )
                    )

        cache = service.get("cache")
        if cache is not None:
            placeholders = set(re.findall(r"\{([^{}]*)\}", cache["key"]))
            for unknown in sorted(placeholders - CACHE_KEY_PLACEHOLDERS):
                errors.append(
                    _e(
                        "cache-key-unknown-placeholder",
                        f"{base}.cache.key",
                        f"unknown placeholder '{{{unknown}}}'; allowed: {sorted(CACHE_KEY_PLACEHOLDERS)}.",
                    )
                )
            if "id" not in placeholders:
                errors.append(
                    _e(
                        "cache-key-missing-id",
                        f"{base}.cache.key",
                        "the key must contain {id}.",
                    )
                )

    # Every composite model is composed by exactly its owning service.
    for i, model in enumerate(model_list):
        ident = identity(model)
        if model.get("type") == "composite":
            owner = platform.get(owner_of.get(ident, ""))
            if (
                owner is not None
                and owner[1].get("composition", {}).get("model") != ident
            ):
                errors.append(
                    _e(
                        "composite-model-without-composition",
                        f"$.models[{i}]",
                        f"composite model '{ident}' needs a composition block on service '{owner[1]['id']}'.",
                    )
                )

    # Composition dependencies between services must be acyclic.
    edges: dict[str, set[str]] = {}
    for _, service in services:
        if "composition" in service:
            for sub in service.get("subscriptions", []):
                owner = owner_of.get(sub["model"])
                if owner and owner != service["id"]:
                    edges.setdefault(service["id"], set()).add(owner)
    cycle = _composition_cycle(edges)
    if cycle:
        errors.append(
            _e(
                "composite-cycle",
                "$.services",
                "composition dependency cycle: " + " -> ".join(cycle) + ".",
            )
        )

    # Db integrations: the owning service's asset and storage facts against model properties.
    for i, integration in enumerate(document.get("integrations", [])):
        if integration.get("kind") != "db" or integration.get("model") not in models:
            continue
        ident, db, base = (
            integration["model"],
            integration["db"],
            f"$.integrations[{i}].db",
        )
        owner = platform.get(owner_of.get(ident, ""))
        if (
            owner is not None
            and db["connectionRef"] != owner[1]["persistence"]["asset"]
        ):
            errors.append(
                _e(
                    "integration-asset-differs-from-owner",
                    f"{base}.connectionRef",
                    f"model '{ident}' is owned by '{owner[1]['id']}' whose persistence asset is '{owner[1]['persistence']['asset']}', not '{db['connectionRef']}'.",
                )
            )
        properties = {p["name"] for p in models[ident].get("properties", [])}

        def check(path: str, names: list[str]) -> None:
            for k, name in enumerate(names):
                if name not in properties:
                    errors.append(
                        _e(
                            "storage-unknown-property",
                            f"{path}[{k}]",
                            f"'{name}' is not a property of model '{ident}'.",
                        )
                    )

        check(f"{base}.key", db.get("key", []))
        for column in db.get("columns", {}):
            if column not in properties:
                errors.append(
                    _e(
                        "storage-unknown-property",
                        f"{base}.columns.{column}",
                        f"'{column}' is not a property of model '{ident}'.",
                    )
                )
        for k, index in enumerate(db.get("indexes", [])):
            check(f"{base}.indexes[{k}].properties", index["properties"])
        for k, fk in enumerate(db.get("foreignKeys", [])):
            check(f"{base}.foreignKeys[{k}].properties", fk["properties"])
        physical: dict[str, str] = {}
        for column, facets in db.get("columns", {}).items():
            name = facets.get("name")
            if name is not None:
                if name in physical:
                    errors.append(
                        _e(
                            "duplicate-column-name",
                            f"{base}.columns.{column}.name",
                            f"column name '{name}' is already used by '{physical[name]}'.",
                        )
                    )
                physical.setdefault(name, column)
    return errors
