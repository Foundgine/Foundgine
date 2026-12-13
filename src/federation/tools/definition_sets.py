"""Definition sets: every folder under codegen/definitions/ that holds a federation.yaml is generated on its own.

    codegen/definitions/<Name>/      input (federation.yaml, domains/, integration/, scenarios.yaml)
    codegen/output/<Name>/           everything generated from it

<Name> must equal `domain.name` in federation.yaml, so the two trees always line up. Sets are generated side by side, so
two sets may not claim the same domain or owner-API port (domain port + 10), event topic or connection-string secret.
"""
from __future__ import annotations

import pathlib
import re

import yaml

ROOT = pathlib.Path(__file__).resolve().parents[3]
DEFINITIONS_DIR = ROOT / "codegen" / "definitions"
OUTPUT_DIR = ROOT / "codegen" / "output"
ROOT_FILE = "federation.yaml"
DEFAULT_SET = "Customer360"  # what a tool run on its own (without --definitions) works on
NAME = re.compile(r"[A-Za-z][A-Za-z0-9_-]*")
OWNER_PORT_OFFSET = 10  # the owner write API of a domain listens on its query endpoint port + 10 (4801 -> 4811)


class DefinitionSetError(Exception):
    pass


def _load(path: pathlib.Path) -> dict:
    with path.open(encoding="utf-8") as f:
        return yaml.safe_load(f) or {}


def name_of(definitions: pathlib.Path) -> str:
    root = definitions / ROOT_FILE
    if not root.is_file():
        raise DefinitionSetError(f"{definitions} has no {ROOT_FILE}")
    name = (_load(root).get("domain") or {}).get("name")
    if not name or not NAME.fullmatch(str(name)):
        raise DefinitionSetError(f"{root} needs a valid domain.name (letters, digits, _ or -)")
    return str(name)


def _claims(definitions: pathlib.Path) -> list[tuple[str, str]]:
    """(kind, value) of everything a running set occupies."""
    enterprise = _load(definitions / "integration" / "enterprise.yaml")
    claims = []
    for d in enterprise.get("domains", []):
        if d.get("endpoint"):  # the domain's query endpoint and the owner write API next to it
            port = int(str(d["endpoint"]).rsplit(":", 1)[-1])
            claims += [("port", str(port)), ("port", str(port + OWNER_PORT_OFFSET))]
    services = _load(definitions / enterprise["services"]) if enterprise.get("services") else {}
    claims += [("connection string secret", a["connectionStringRef"]) for a in services.get("assets", []) if a.get("connectionStringRef")]
    claims += [("event topic", s["events"]["topic"]) for s in services.get("services", []) if (s.get("events") or {}).get("topic")]
    return claims


def discover(base: pathlib.Path = DEFINITIONS_DIR) -> list[pathlib.Path]:
    sets = sorted(p for p in base.iterdir() if p.is_dir() and (p / ROOT_FILE).is_file()) if base.is_dir() else []
    if not sets:
        raise DefinitionSetError(f"no definition set found: expected {base}/<Name>/{ROOT_FILE}")
    owners: dict[tuple[str, str], str] = {}
    for definitions in sets:
        name = name_of(definitions)
        if name != definitions.name:
            raise DefinitionSetError(f"{definitions.name}: domain.name is '{name}'; rename the folder or the domain so they match")
        for claim in _claims(definitions):
            other = owners.setdefault(claim, name)
            if other != name:
                raise DefinitionSetError(f"{other} and {name} both use {claim[0]} '{claim[1]}'")
    return sets
