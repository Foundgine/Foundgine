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

LIST_SECTIONS = ("models", "integrations", "services", "authentication", "workflows", "mappings", "assets")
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


UniqueKeyLoader.add_constructor(yaml.resolver.BaseResolver.DEFAULT_MAPPING_TAG, _construct_mapping)


def load_with_includes(path: Path) -> dict:
    """Same merge as the runtime: own entries first, then each included file in order."""
    document = yaml.load(path.read_text(encoding="utf-8"), Loader=UniqueKeyLoader)
    for relative in document.pop("include", []):
        fragment = load_with_includes(path.parent / relative)
        unexpected = set(fragment) - set(LIST_SECTIONS) - {"extensions"}
        if unexpected:
            raise ValueError(f"{relative}: only allowed in the root file: {sorted(unexpected)}")
        for key, value in fragment.items():
            if key in LIST_SECTIONS:
                document.setdefault(key, []).extend(value)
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
    canonical = json.dumps(normalize(document), separators=(",", ":"), ensure_ascii=False, sort_keys=True)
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
    services = {s["id"]: s for s in document.get("services", [])}
    auth = {a["id"] for a in document.get("authentication", [])}
    workflows = {w["id"] for w in document.get("workflows", [])}
    assets = {a["id"] for a in document.get("assets", [])}
    domains, endpoints = {}, {}
    for domain in document.get("extensions", {}).get("foundgine.http", {}).get("domains", []):
        if "baseUrlRef" not in domain:
            errors.append(f"HTTP domain '{domain.get('id')}' requires baseUrlRef.")
        domains[domain["id"]] = domain
        if domain.get("authenticationRef") and domain["authenticationRef"] not in auth:
            errors.append(f"HTTP domain '{domain['id']}' references unknown authentication '{domain['authenticationRef']}'.")
        for endpoint in domain.get("endpoints", []):
            endpoints[endpoint["id"]] = domain["id"]
    for item in document.get("authentication", []):
        if SCALAR_SECRET.search(item.get("credentialRef", "")):
            errors.append(f"Authentication '{item['id']}' credentialRef must be a host-owned reference, not credential material.")
    for mapping in document.get("mappings", []):
        ref = mapping.get("transformRef")
        if ref and services.get(ref, {}).get("kind") != "transformation":
            errors.append(f"Mapping '{mapping['id']}' references missing or non-transformation service '{ref}'.")
    for workflow in document.get("workflows", []):
        for ref in workflow.get("activityServiceRefs", []):
            if ref not in services:
                errors.append(f"Workflow '{workflow['id']}' references unknown activity service '{ref}'.")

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
            errors.append(f"Integration '{iid}' of kind '{kind}' requires a '{kind}' block.")
        stray = [other for other in ("db", "api", "workflow") if other != kind and other in integration]
        if stray:
            errors.append(f"Integration '{iid}' of kind '{kind}' must not declare {stray}.")
        if kind == "db" and "db" in integration:
            ref = integration["db"]["connectionRef"]
            if assets and ref not in assets:
                errors.append(f"Integration '{iid}' references unknown asset '{ref}'.")
        if kind == "api" and "api" in integration:
            api = integration["api"]
            if api["domainRef"] not in domains:
                errors.append(f"Integration '{iid}' references unknown HTTP domain '{api['domainRef']}'.")
            for ref in api["endpointRefs"]:
                if ref not in endpoints:
                    errors.append(f"Integration '{iid}' references unknown HTTP endpoint '{ref}'.")
                elif endpoints[ref] != api["domainRef"]:
                    errors.append(f"Integration '{iid}' endpoint '{ref}' belongs to HTTP domain '{endpoints[ref]}', not '{api['domainRef']}'.")
            if api.get("authenticationRef") and api["authenticationRef"] not in auth:
                errors.append(f"Integration '{iid}' references unknown authentication '{api['authenticationRef']}'.")
        if kind == "workflow" and "workflow" in integration and integration["workflow"]["workflowRef"] not in workflows:
            errors.append(f"Integration '{iid}' references unknown workflow '{integration['workflow']['workflowRef']}'.")
        hooks = {h["id"]: h for h in integration.get("hooks", [])}
        for hook in hooks.values():
            htype = hook["type"]
            if htype == "custom" and not hook.get("serviceRef"):
                errors.append(f"Hook '{hook['id']}' of integration '{iid}' is custom and requires serviceRef.")
            if htype == "custom" and hook.get("endpointRef"):
                errors.append(f"Hook '{hook['id']}' of integration '{iid}' is custom and must not use endpointRef.")
            if hook.get("serviceRef") and hook["serviceRef"] not in services:
                errors.append(f"Hook '{hook['id']}' of integration '{iid}' references unknown service '{hook['serviceRef']}'.")
            if hook.get("endpointRef") and hook["endpointRef"] not in endpoints:
                errors.append(f"Hook '{hook['id']}' of integration '{iid}' references unknown endpoint '{hook['endpointRef']}'.")
            if hook.get("workflowRef") and hook["workflowRef"] not in workflows:
                errors.append(f"Hook '{hook['id']}' of integration '{iid}' references unknown workflow '{hook['workflowRef']}'.")
        operation_ids = {op["id"] for op in models[target].get("operations", [])}
        for op_id, policy in integration.get("operations", {}).items():
            if op_id not in operation_ids:
                errors.append(f"Integration '{iid}' configures operation '{op_id}' which model '{target}' does not declare.")
            if policy.get("endpointRef") and policy["endpointRef"] not in endpoints:
                errors.append(f"Integration '{iid}' operation '{op_id}' references unknown endpoint '{policy['endpointRef']}'.")
            for ref in policy.get("hookRefs", []):
                if ref not in hooks:
                    errors.append(f"Integration '{iid}' operation '{op_id}' references unknown hook '{ref}'.")

    for identity, bound in per_model.items():
        kinds = [i["kind"] for i in bound]
        if not bound:
            errors.append(f"Model '{identity}' has no integration.")
        if len(kinds) != len(set(kinds)):
            errors.append(f"Model '{identity}' has more than one integration of the same kind.")
        if sum(k in ("db", "api") for k in kinds) > 1:
            errors.append(f"Model '{identity}' must have at most one data-source integration (db or api).")
    for text in _strings(document):
        if SCALAR_SECRET.search(text) and not any("credentialRef" in e for e in errors):
            errors.append("Inline secret material is not allowed.")
            break
    return errors
