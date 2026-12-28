"""Contract loading and structural validation (spec 4.1 steps 1-6).

YAML is parsed with a safe loader that rejects duplicate keys and treats only true/false as booleans (YAML 1.2: yes/no/
on/off stay strings). Each document is resolved to its kind, its schema identifier and version, then validated with
JSON Schema Draft 2020-12. Only validated contracts reach the compiler.
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass
from pathlib import Path

import yaml

from .diagnostics import Diagnostics
from .schema_validation import SchemaValidators

# The installed foundgine-codegen package carries the schemas and registries beside this module (_data/); a repository
# checkout reads them from src/platform.
_DATA = Path(__file__).resolve().parent / "_data"
PACKAGED = _DATA.is_dir()
PLATFORM_ROOT = _DATA if PACKAGED else Path(__file__).resolve().parents[2]
SCHEMA_ROOT = PLATFORM_ROOT / "contracts" / "schemas"
SCHEMA_BASE = "https://foundgine.io/schemas/platform/v1/"
API_VERSION = "foundgine.io/v1"

SCHEMA_BY_KIND = {
    "IntegrationKind": "ecosystem/integration-kind.v1.schema.json",
    "Capability": "ecosystem/capability.v1.schema.json",
    "Protocol": "ecosystem/protocol.v1.schema.json",
    "Provider": "ecosystem/provider.v1.schema.json",
    "Extension": "ecosystem/extension.v1.schema.json",
    "Adapter": "ecosystem/adapter.v1.schema.json",
    "Model": "models/model.v1.schema.json",
    "Integration": "integrations/integration.v1.schema.json",
    "Grounding": "grounding/grounding.v1.schema.json",
    "Workflow": "workflows/workflow.v1.schema.json",
    "Service": "services/service.v1.schema.json",
    "Evidence": "services/evidence.v1.schema.json",
    "Composition": "semantic/composition.v1.schema.json",
}


class Yaml12Loader(yaml.SafeLoader):
    """Safe loader with YAML 1.2 booleans (true/false only) and duplicate-key rejection."""


Yaml12Loader.yaml_implicit_resolvers = {
    key: [(tag, regexp) for tag, regexp in resolvers if tag != "tag:yaml.org,2002:bool"]
    for key, resolvers in yaml.SafeLoader.yaml_implicit_resolvers.items()
}
Yaml12Loader.add_implicit_resolver(
    "tag:yaml.org,2002:bool",
    re.compile(r"^(?:true|True|TRUE|false|False|FALSE)$"),
    list("tTfF"),
)


def _construct_mapping(loader, node, deep=False):
    loader.flatten_mapping(node)
    mapping = {}
    for key_node, value_node in node.value:
        key = loader.construct_object(key_node, deep=deep)
        if key in mapping:
            raise yaml.constructor.ConstructorError(
                None, None, f"duplicate key {key!r}", key_node.start_mark
            )
        mapping[key] = loader.construct_object(value_node, deep=deep)
    return mapping


Yaml12Loader.add_constructor(
    yaml.resolver.BaseResolver.DEFAULT_MAPPING_TAG, _construct_mapping
)
# Dates stay strings: contracts are JSON-compatible and fingerprints must not depend on YAML timestamp parsing.
Yaml12Loader.yaml_implicit_resolvers = {
    key: [
        (tag, regexp)
        for tag, regexp in resolvers
        if tag != "tag:yaml.org,2002:timestamp"
    ]
    for key, resolvers in Yaml12Loader.yaml_implicit_resolvers.items()
}


@dataclass(frozen=True)
class Contract:
    kind: str
    name: str
    version: str
    body: dict
    source: str
    schema_id: str

    @property
    def key(self) -> str:
        return f"{self.kind}/{self.name}"

    @property
    def spec(self) -> dict:
        return self.body["spec"]


class SchemaRegistry:
    """Schema Registry: every platform schema by $id, plus kind -> schema id resolution."""

    def __init__(self, root: Path = SCHEMA_ROOT):
        schemas = {}
        for path in sorted(root.rglob("*.schema.json")):
            schema = json.loads(path.read_text(encoding="utf-8"))
            schemas[schema["$id"]] = schema
        self.schemas = schemas
        self.validators = SchemaValidators(schemas)

    def schema_id(self, kind: str) -> str | None:
        relative = SCHEMA_BY_KIND.get(kind)
        return SCHEMA_BASE + relative if relative else None

    def errors(self, kind: str, document) -> list[tuple[str, str]]:
        return self.validators.errors(self.schema_id(kind), document)


def discover(inputs) -> list[Path]:
    """Discover platform contracts without claiming ordinary YAML configuration files.

    Platform contracts have a top-level ``kind`` discriminator. Runtime YAML v1
    configurations do not and are imported separately by ``v1_import``. Once a
    file is identified as a contract, ``validate_document`` strictly validates
    its apiVersion, including missing and unsupported values. Explicit file
    inputs remain strict and are always passed to validation.
    Malformed YAML is retained so the normal loader can report YAML_INVALID.
    """
    files: list[Path] = []
    for item in inputs:
        item = Path(item)
        if item.is_dir():
            for path in sorted(item.rglob("*")):
                if (
                    path.suffix not in (".yaml", ".yml")
                    or "generated" in path.relative_to(item).parts
                ):
                    continue
                try:
                    documents = parse_documents(path.read_text(encoding="utf-8"))
                except (yaml.YAMLError, OSError):
                    files.append(path)
                    continue
                if any(
                    isinstance(document, dict) and "kind" in document
                    for document in documents
                ):
                    files.append(path)
        elif item.exists():
            files.append(item)
    return files


def parse_documents(text: str) -> list:
    return [d for d in yaml.load_all(text, Loader=Yaml12Loader) if d is not None]


def validate_document(
    document, source: str, schemas: SchemaRegistry, d: Diagnostics
) -> Contract | None:
    if not isinstance(document, dict):
        d.error("CONTRACT_NOT_OBJECT", source, "A contract document must be a mapping.")
        return None
    kind = document.get("kind")
    name = (
        (document.get("metadata") or {}).get("name", "?")
        if isinstance(document.get("metadata"), dict)
        else "?"
    )
    where = f"{kind}/{name}"
    if document.get("apiVersion") != API_VERSION:
        d.error(
            "CONTRACT_API_VERSION",
            where,
            f"apiVersion must be {API_VERSION!r} (found {document.get('apiVersion')!r}).",
        )
        return None
    schema_id = schemas.schema_id(kind) if isinstance(kind, str) else None
    if schema_id is None or schema_id not in schemas.schemas:
        d.error(
            "CONTRACT_KIND_UNKNOWN", f"{source}", f"Unknown contract kind {kind!r}."
        )
        return None
    errors = schemas.errors(kind, document)
    for path, message in errors:
        d.error("SCHEMA_VIOLATION", f"{where}{path}", message)
    if errors:
        return None
    metadata = document["metadata"]
    return Contract(
        kind, metadata["name"], metadata["version"], document, source, schema_id
    )


def load_contracts(inputs, schemas: SchemaRegistry, d: Diagnostics) -> list[Contract]:
    contracts = []
    for path in discover(inputs):
        try:
            documents = parse_documents(path.read_text(encoding="utf-8"))
        except yaml.YAMLError as error:
            d.error("YAML_INVALID", str(path.name), str(error).replace("\n", " "))
            continue
        for document in documents:
            contract = validate_document(document, str(path), schemas, d)
            if contract:
                contracts.append(contract)
    return contracts
