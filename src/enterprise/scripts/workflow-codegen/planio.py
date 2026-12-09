"""Load a workflow-plan root file and its `include:` list (same convention as Foundgine.SupplyChain.Advanced.Yaml).

Rules: include paths are relative to the including file, may not leave the root folder, each file is included once, and
include order is part of the fingerprint. List sections (`workflows:`) are concatenated in include order.
"""
from __future__ import annotations

import hashlib
import pathlib

import yaml


class PlanLoadError(Exception):
    pass


def load_root(root_file: pathlib.Path):
    """Returns (merged document, ordered list of files read, sha256 fingerprint of their bytes)."""
    root_file = root_file.resolve()
    base = root_file.parent
    files: list[pathlib.Path] = []
    seen: set[pathlib.Path] = set()

    def read(path: pathlib.Path):
        if path in seen:
            raise PlanLoadError(f"{path.relative_to(base)}: included more than once")
        seen.add(path)
        files.append(path)
        try:
            doc = yaml.safe_load(path.read_text(encoding="utf-8"))
        except (OSError, yaml.YAMLError) as exc:
            raise PlanLoadError(f"{path.relative_to(base)}: {exc}") from exc
        if not isinstance(doc, dict):
            raise PlanLoadError(f"{path.relative_to(base)}: expected a YAML mapping")
        return doc

    root = read(root_file)
    merged = {k: v for k, v in root.items() if k != "include"}
    workflows = list(merged.pop("workflows", []) or [])
    for rel in root.get("include", []) or []:
        target = (base / rel).resolve()
        if base not in target.parents:
            raise PlanLoadError(f"{rel}: include path leaves the definition folder")
        doc = read(target)
        if "include" in doc:
            raise PlanLoadError(f"{rel}: nested include is not supported")
        extra = set(doc) - {"schemaVersion", "workflows"}
        if extra:
            raise PlanLoadError(f"{rel}: unknown top-level keys {sorted(extra)}")
        workflows.extend(doc.get("workflows", []) or [])
    merged["workflows"] = workflows
    digest = hashlib.sha256()
    for f in files:
        digest.update(f.read_bytes().replace(b"\r\n", b"\n"))
    return merged, files, digest.hexdigest()
