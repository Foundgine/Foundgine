"""Federation definition sets: the samples that hold a federation.yaml, generated on their own.

Finding and validating samples is foundgine_codegen/discovery.py (the layout is the same for every sample):

    codegen/input/<n>/definitions/federation.yaml           the input
    codegen/output/<n>/                                     everything generated from it

A "definition set" here is the `definitions/` folder of such a sample: that is what every tool takes as `--definitions`.
<n> must equal `domain.name` in federation.yaml, so the two trees always line up. Sets are generated side by side, so
two sets may not claim the same domain or owner-API port (domain port + 10), event topic or connection-string secret.
"""

from __future__ import annotations

import os
import pathlib
import sys

import yaml

ROOT = pathlib.Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "codegen"))
from foundgine_codegen import discovery  # noqa: E402

INPUT_DIR = discovery.INPUT_DIR
OUTPUT_DIR = discovery.OUTPUT_DIR
ROOT_FILE = discovery.FEDERATION_ROOT
DEFAULT_SET = (
    "Customer360"  # what a tool run on its own (without --definitions) works on
)
OWNER_PORT_OFFSET = 10  # the owner write API of a domain listens on its query endpoint port + 10 (4801 -> 4811)
DefinitionSetError = discovery.DiscoveryError


def _load(path: pathlib.Path) -> dict:
    with path.open(encoding="utf-8") as f:
        return yaml.safe_load(f) or {}


def name_of(definitions: pathlib.Path) -> str:
    """domain.name of the set whose definitions/ folder is `definitions`."""
    root = definitions / ROOT_FILE
    if not root.is_file():
        raise DefinitionSetError(f"{definitions} has no {ROOT_FILE}")
    name = (_load(root).get("domain") or {}).get("name")
    if not name or not discovery.NAME.fullmatch(str(name)):
        raise DefinitionSetError(
            f"{root} needs a valid domain.name (letters, digits, _ or -)"
        )
    return str(name)


def _claims(definitions: pathlib.Path) -> list[tuple[str, str]]:
    """(kind, value) of everything a running set occupies."""
    enterprise = _load(definitions / "integration" / "enterprise.yaml")
    claims = []
    for d in enterprise.get("domains", []):
        if d.get(
            "endpoint"
        ):  # the domain's query endpoint and the owner write API next to it
            port = int(str(d["endpoint"]).rsplit(":", 1)[-1])
            claims += [("port", str(port)), ("port", str(port + OWNER_PORT_OFFSET))]
    services = (
        _load(definitions / enterprise["services"])
        if enterprise.get("services")
        else {}
    )
    claims += [
        ("connection string secret", a["connectionStringRef"])
        for a in services.get("assets", [])
        if a.get("connectionStringRef")
    ]
    claims += [
        ("event topic", s["events"]["topic"])
        for s in services.get("services", [])
        if (s.get("events") or {}).get("topic")
    ]
    return claims


def locate(name: str) -> pathlib.Path:
    """The definitions/ folder of the federation set `name`: codegen/input/<n>."""
    sample = discovery.locate(name)
    if sample.kind != discovery.FEDERATION:
        raise DefinitionSetError(
            f"'{name}' is a {sample.kind} sample, not a federation set (it has no {ROOT_FILE})"
        )
    return sample.definitions


def default_definitions() -> pathlib.Path:
    """What a tool run on its own (without --definitions) works on: $FOUNDGINE_DEFINITION_SET, else Customer360,
    else the first federation set there is. The tools evaluate this as an argument default, so it must not depend on any
    particular sample being present."""
    name = os.environ.get("FOUNDGINE_DEFINITION_SET")
    if name:
        return locate(name)
    if (INPUT_DIR / DEFAULT_SET / discovery.DEFINITIONS).is_dir():
        return locate(DEFAULT_SET)
    return discover()[0]


def discover(
    base: pathlib.Path | None = None, required: bool = True
) -> list[pathlib.Path]:
    """The definitions/ folder of every federation set. Without `base`: codegen/input."""
    samples = discovery.discover(base, kind=discovery.FEDERATION, required=False)
    if not samples:
        if not required:
            return []
        raise DefinitionSetError(
            f"no definition set found: expected {(base or INPUT_DIR)}/<n>/{discovery.DEFINITIONS}/{ROOT_FILE}"
        )
    owners: dict[tuple[str, str], str] = {}
    for sample in samples:
        for claim in _claims(sample.definitions):
            other = owners.setdefault(claim, sample.name)
            if other != sample.name:
                raise DefinitionSetError(
                    f"{other} and {sample.name} both use {claim[0]} '{claim[1]}'"
                )
    return [s.definitions for s in samples]
