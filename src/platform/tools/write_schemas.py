#!/usr/bin/env python3
"""Writes the platform contract schemas (JSON Schema Draft 2020-12) under contracts/schemas.

The schemas are committed files; this script is how they are kept consistent. Run it after editing it, then run the
platform tests. Every object boundary is closed (additionalProperties: false) unless a field is explicitly open.
"""

import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1] / "contracts" / "schemas"
BASE = "https://foundgine.io/schemas/platform/v1/"
DRAFT = "https://json-schema.org/draft/2020-12/schema"
C = "../common/common.v1.schema.json#/$defs/"


def ref(name):
    return {"$ref": C + name}


def arr(items, **kw):
    return {"type": "array", "items": items, **kw}


def obj(props, required=(), **kw):
    return {
        "type": "object",
        "additionalProperties": False,
        "required": list(required),
        "properties": props,
        **kw,
    }


def contract(kind, title, description, spec, defs=None, path=None):
    schema = {
        "$schema": DRAFT,
        "$id": BASE + path,
        "title": title,
        "description": description,
        **obj(
            {
                "apiVersion": ref("apiVersion"),
                "kind": {"const": kind},
                "metadata": ref("metadata"),
                "spec": spec,
            },
            ["apiVersion", "kind", "metadata", "spec"],
        ),
    }
    if defs:
        schema["$defs"] = defs
    return schema


MAPPING_TARGETS = [
    "column",
    "requestField",
    "responseField",
    "messageField",
    "fileColumn",
    "objectProperty",
    "indexField",
    "vectorMetadata",
    "graphProperty",
    "modelProperty",
]
TYPES = [
    "string",
    "boolean",
    "int32",
    "int64",
    "decimal",
    "float32",
    "float64",
    "uuid",
    "date",
    "time",
    "datetime",
    "binary",
    "object",
    "array",
    "vector",
]
CLASSIFICATIONS = ["identifier", "sensitive", "personal", "internal", "public"]
PROVIDER_FAMILIES = [
    "relational-databases",
    "nosql-databases",
    "analytics-warehouses",
    "cloud-platforms",
    "crm",
    "erp",
    "hr-workforce",
    "finance-accounting",
    "ecommerce",
    "messaging-events",
    "workflow-orchestration",
    "file-document",
    "object-storage",
    "search-indexing",
    "identity-secrets",
    "data-integration",
    "business-intelligence",
    "ai-ml-vector",
    "observability",
    "communication",
]
STATUSES = [
    "registered",
    "adapter-implemented",
    "capabilities-declared",
    "configuration-validated",
    "conformance-tested",
    "certified",
    "supported",
]
EXTENSION_FAMILIES = [
    "provider-extension",
    "protocol",
    "data-format",
    "authentication",
    "authorization",
    "transformation",
    "validation",
    "execution",
    "workflow",
    "storage",
    "messaging",
    "search",
    "semantic",
    "compiler",
    "observability",
]
STRATEGIES = ["lexical", "vector", "hybrid", "graph", "structured", "semantic"]

validation = obj(
    {
        "pattern": {"type": "string", "minLength": 1, "maxLength": 512},
        "minLength": {"type": "integer", "minimum": 0},
        "maxLength": {"type": "integer", "minimum": 0},
        "minimum": {"type": "number"},
        "maximum": {"type": "number"},
        "enum": arr(
            {"type": ["string", "number", "integer", "boolean"]},
            minItems=1,
            uniqueItems=True,
        ),
    }
)

common = {
    "$schema": DRAFT,
    "$id": BASE + "common/common.v1.schema.json",
    "title": "Foundgine platform contract: shared definitions",
    "description": "Definitions reused by every platform contract kind. Every contract is apiVersion + kind + metadata + "
    "spec; unknown fields are rejected at every closed boundary.",
    "$defs": {
        "apiVersion": {"const": "foundgine.io/v1"},
        "slug": {
            "type": "string",
            "pattern": "^[a-z0-9]([a-z0-9-]{0,62}[a-z0-9])?$",
            "description": "Lower-case registry identifier.",
        },
        "capabilityId": {"type": "string", "pattern": "^[a-z][a-z0-9_]{1,63}$"},
        "interfaceName": {"type": "string", "pattern": "^I[A-Z][A-Za-z0-9]{2,63}$"},
        "semver": {
            "type": "string",
            "pattern": "^(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)(-[0-9A-Za-z.-]+)?$",
        },
        "versionToken": {
            "type": "string",
            "minLength": 1,
            "maxLength": 32,
            "pattern": "^[0-9A-Za-z.+-]+$",
            "description": "Opaque external version (provider or protocol version), matched exactly.",
        },
        "modelRef": {
            "type": "string",
            "pattern": "^[A-Za-z][A-Za-z0-9_.]*@[A-Za-z0-9._-]+$",
            "description": "Model identity Name@version, optionally namespaced: domain.Name@version.",
        },
        "secretRef": {
            "type": "string",
            "pattern": "^(secrets|env|vault|keyvault|aws-sm|gcp-sm)[:/][A-Za-z0-9._/-]{1,200}$",
            "description": "Host-owned secret reference. Credential material is never allowed inline.",
        },
        "lifecycle": {
            "enum": ["experimental", "preview", "stable", "deprecated", "retired"]
        },
        "tier": {"enum": ["official", "certified", "custom"]},
        "metadata": obj(
            {
                "name": {"$ref": "#/$defs/slug"},
                "version": {"$ref": "#/$defs/semver"},
                "displayName": {"type": "string", "maxLength": 120},
                "description": {"type": "string", "maxLength": 2000},
                "labels": {
                    "type": "object",
                    "maxProperties": 32,
                    "propertyNames": {"pattern": "^[a-z0-9./-]{1,63}$"},
                    "additionalProperties": {"type": "string", "maxLength": 120},
                },
            },
            ["name", "version"],
        ),
        "versionedRef": obj(
            {
                "name": {"$ref": "#/$defs/slug"},
                "version": {"$ref": "#/$defs/versionToken"},
            },
            ["name"],
        ),
        "versionSupport": obj(
            {
                "name": {"$ref": "#/$defs/slug"},
                "versions": arr(
                    {"$ref": "#/$defs/versionToken"}, minItems=1, uniqueItems=True
                ),
            },
            ["name", "versions"],
        ),
        "conformance": obj(
            {
                "suites": arr({"$ref": "#/$defs/slug"}, uniqueItems=True),
                "status": {"enum": ["not-run", "passed", "failed"]},
                "evidence": {"type": "string", "maxLength": 2000},
            },
            ["suites", "status"],
        ),
        "validation": validation,
        "mappingTarget": {"enum": MAPPING_TARGETS},
        "typeName": {"enum": TYPES},
        "classification": {"enum": CLASSIFICATIONS},
    },
}

slugs = arr(ref("slug"), uniqueItems=True)
caps = arr(ref("capabilityId"), uniqueItems=True)
ifaces = arr(ref("interfaceName"), uniqueItems=True)

schemas = {
    "common/common.v1.schema.json": common,
    "ecosystem/integration-kind.v1.schema.json": contract(
        "IntegrationKind",
        "IntegrationKind",
        "Integration classification (spec 3.2). The set is open: a new kind is a "
        "new contract, not a compiler change.",
        obj(
            {
                "requiredInterfaces": arr(
                    ref("interfaceName"), minItems=1, uniqueItems=True
                ),
                "defaultMappingTarget": ref("mappingTarget"),
                "capabilityFamilies": slugs,
            },
            ["requiredInterfaces", "defaultMappingTarget"],
        ),
        path="ecosystem/integration-kind.v1.schema.json",
    ),
    "ecosystem/capability.v1.schema.json": contract(
        "Capability",
        "Capability",
        "Executable capability contract (spec 6), independent of provider identity.",
        obj(
            {
                "id": ref("capabilityId"),
                "family": ref("slug"),
                "interface": ref("interfaceName"),
                "operation": {"type": "string", "pattern": "^[a-z][A-Za-z0-9]{1,63}$"},
                "implies": caps,
                "securitySensitive": {"type": "boolean"},
                "inputSchema": {"type": "object"},
                "outputSchema": {"type": "object"},
                "conformanceSuite": ref("slug"),
            },
            ["id", "family", "interface", "operation"],
        ),
        path="ecosystem/capability.v1.schema.json",
    ),
    "ecosystem/protocol.v1.schema.json": contract(
        "Protocol",
        "Protocol",
        "Communication specification (spec 5.1).",
        obj(
            {
                "category": ref("slug"),
                "integrationKinds": arr(ref("slug"), minItems=1, uniqueItems=True),
                "versions": arr(ref("versionToken"), minItems=1, uniqueItems=True),
                "mappingTargets": arr(ref("mappingTarget"), uniqueItems=True),
                "authentication": slugs,
                "capabilities": caps,
                "requiredInterfaces": ifaces,
            },
            ["category", "integrationKinds", "versions"],
        ),
        path="ecosystem/protocol.v1.schema.json",
    ),
    "ecosystem/provider.v1.schema.json": contract(
        "Provider",
        "Provider",
        "External technology (spec 5.2). A catalogue entry is not an implementation: status "
        "and lifecycle are checked against the Adapter Registry.",
        obj(
            {
                "family": {"enum": PROVIDER_FAMILIES},
                "additionalFamilies": arr(
                    {"enum": PROVIDER_FAMILIES}, uniqueItems=True
                ),
                "integrationKinds": arr(ref("slug"), minItems=1, uniqueItems=True),
                "protocols": slugs,
                "capabilityTargets": caps,
                "parent": ref("slug"),
                "status": {"enum": STATUSES},
                "lifecycle": ref("lifecycle"),
                "tier": ref("tier"),
            },
            ["family", "integrationKinds", "status", "lifecycle"],
        ),
        path="ecosystem/provider.v1.schema.json",
    ),
    "ecosystem/extension.v1.schema.json": contract(
        "Extension",
        "Extension",
        "Pluggable functionality (spec 8), registered independently of providers.",
        obj(
            {
                "family": {"enum": EXTENSION_FAMILIES},
                "appliesTo": slugs,
                "enablesCapabilities": caps,
                "requires": slugs,
                "versions": arr(ref("versionToken"), uniqueItems=True),
                "lifecycle": ref("lifecycle"),
                "tier": ref("tier"),
                "securitySensitive": {"type": "boolean"},
            },
            ["family", "lifecycle"],
        ),
        path="ecosystem/extension.v1.schema.json",
    ),
    "ecosystem/adapter.v1.schema.json": contract(
        "Adapter",
        "Adapter",
        "Executable integration implementation (spec 7). Resolution identity: kind + protocol + "
        "protocolVersion + provider + providerVersion + adapter + adapterVersion + capabilities.",
        obj(
            {
                "integrationKinds": arr(ref("slug"), minItems=1, uniqueItems=True),
                "provider": ref("versionSupport"),
                "protocol": ref("versionSupport"),
                "interfaces": arr(ref("interfaceName"), minItems=1, uniqueItems=True),
                "capabilities": arr(
                    obj(
                        {"id": ref("capabilityId"), "requiresExtensions": slugs}, ["id"]
                    ),
                    minItems=1,
                ),
                "lifecycle": ref("lifecycle"),
                "tier": ref("tier"),
                "conformance": ref("conformance"),
                "implementations": obj(
                    {
                        "java": {"type": "string"},
                        "csharp": {"type": "string"},
                        "python": {"type": "string"},
                        "typescript": {"type": "string"},
                    }
                ),
            },
            [
                "integrationKinds",
                "provider",
                "protocol",
                "interfaces",
                "capabilities",
                "lifecycle",
                "conformance",
            ],
        ),
        path="ecosystem/adapter.v1.schema.json",
    ),
    "models/model.v1.schema.json": contract(
        "Model",
        "Model",
        "Logical business entity. Models remain the source of truth; integration mappings may "
        "tighten but never weaken their constraints. YAML v1 configuration models are imported into this shape.",
        obj(
            {
                "domain": {
                    "type": "string",
                    "pattern": "^[A-Za-z][A-Za-z0-9_.]{0,127}$",
                },
                "name": {"type": "string", "pattern": "^[A-Za-z][A-Za-z0-9_]{0,127}$"},
                "version": {"type": "string", "pattern": "^[A-Za-z0-9._-]{1,32}$"},
                "description": {"type": "string", "maxLength": 2000},
                "properties": arr({"$ref": "#/$defs/property"}, minItems=1),
                "identity": arr(
                    {"type": "string", "pattern": "^[A-Za-z][A-Za-z0-9_]{0,127}$"},
                    uniqueItems=True,
                ),
                "relationships": arr({"$ref": "#/$defs/relationship"}),
                "aliases": arr(
                    {"type": "string", "minLength": 1, "maxLength": 128},
                    uniqueItems=True,
                ),
                "aliasWeights": {"$ref": "#/$defs/aliasWeights"},
            },
            ["domain", "name", "version", "properties"],
        ),
        defs={
            "property": obj(
                {
                    "name": {
                        "type": "string",
                        "pattern": "^[A-Za-z][A-Za-z0-9_]{0,127}$",
                    },
                    "type": ref("typeName"),
                    "required": {"type": "boolean"},
                    "nullable": {"type": "boolean"},
                    "validation": ref("validation"),
                    "classification": ref("classification"),
                    "semantic": {"type": "boolean"},
                    "dimensions": {"type": "integer", "minimum": 1, "maximum": 16000},
                    "description": {"type": "string", "maxLength": 2000},
                    "aliases": arr(
                        {"type": "string", "minLength": 1, "maxLength": 128},
                        uniqueItems=True,
                    ),
                    "aliasWeights": {"$ref": "#/$defs/aliasWeights"},
                },
                ["name", "type"],
            ),
            "relationship": obj(
                {
                    "name": {
                        "type": "string",
                        "pattern": "^[A-Za-z][A-Za-z0-9_]{0,127}$",
                    },
                    "target": ref("modelRef"),
                    "cardinality": {"enum": ["one", "many"]},
                    "sourceProperty": {"type": "string"},
                    "targetProperty": {"type": "string"},
                    "aliases": arr(
                        {"type": "string", "minLength": 1, "maxLength": 128},
                        uniqueItems=True,
                    ),
                    "aliasWeights": {"$ref": "#/$defs/aliasWeights"},
                },
                ["name", "target", "cardinality"],
            ),
            "aliasWeights": {
                "type": "object",
                "propertyNames": {"minLength": 1, "maxLength": 128},
                "additionalProperties": {
                    "type": "integer",
                    "minimum": 0,
                    "maximum": 100,
                },
            },
        },
        path="models/model.v1.schema.json",
    ),
    "integrations/integration.v1.schema.json": contract(
        "Integration",
        "Integration",
        "External system integration bound to one model (spec 3, 5, 13). Owns protocol, "
        "provider, adapter, extensions, capabilities, authentication, connection and property mappings.",
        obj(
            {
                "integrationKind": ref("slug"),
                "model": ref("modelRef"),
                "protocol": ref("versionedRef"),
                "provider": ref("versionedRef"),
                "adapter": ref("versionedRef"),
                "extensions": slugs,
                "capabilities": arr(ref("capabilityId"), minItems=1, uniqueItems=True),
                "authenticationRef": ref("slug"),
                "connection": obj(
                    {
                        "secretRef": ref("secretRef"),
                        "target": {
                            "type": "string",
                            "pattern": "^[A-Za-z0-9_.:/-]{1,200}$",
                        },
                        "tenantScoped": {"type": "boolean"},
                    },
                    ["secretRef"],
                ),
                "validationMode": {"enum": ["strict", "observe", "off"]},
                "propertyMappings": {
                    "oneOf": [
                        {
                            "type": "object",
                            "minProperties": 1,
                            "propertyNames": {
                                "pattern": "^[A-Za-z][A-Za-z0-9_]{0,127}$"
                            },
                            "additionalProperties": {
                                "type": "string",
                                "pattern": "^[A-Za-z0-9_.$/-]{1,200}$",
                            },
                        },
                        arr({"$ref": "#/$defs/propertyMapping"}, minItems=1),
                    ]
                },
            },
            ["integrationKind", "model", "protocol", "provider", "capabilities"],
        ),
        defs={
            "propertyMapping": obj(
                {
                    "sourceProperty": {
                        "type": "string",
                        "pattern": "^[A-Za-z][A-Za-z0-9_]{0,127}$",
                    },
                    "target": obj(
                        {
                            "type": ref("mappingTarget"),
                            "name": {
                                "type": "string",
                                "pattern": "^[A-Za-z0-9_.$/-]{1,200}$",
                            },
                        },
                        ["type", "name"],
                    ),
                    "required": {"type": "boolean"},
                    "nullable": {"type": "boolean"},
                    "default": {"type": ["string", "number", "integer", "boolean"]},
                    "validation": ref("validation"),
                    "transform": obj(
                        {
                            "trim": {"type": "boolean"},
                            "normalize": {"enum": ["NFC", "NFD", "NFKC", "NFKD"]},
                            "case": {"enum": ["upper", "lower"]},
                            "enumMap": {
                                "type": "object",
                                "additionalProperties": {"type": "string"},
                            },
                        }
                    ),
                    "description": {"type": "string", "maxLength": 2000},
                },
                ["sourceProperty", "target"],
            ),
        },
        path="integrations/integration.v1.schema.json",
    ),
    "grounding/grounding.v1.schema.json": contract(
        "Grounding",
        "Grounding",
        "Knowledge retrieval configuration (spec 9-12). Declares sources, strategies, "
        "composition, authorization and output; never provider-specific code.",
        obj(
            {
                "sources": arr({"$ref": "#/$defs/source"}, minItems=1),
                "retrieval": obj(
                    {
                        "strategies": arr(
                            {"enum": STRATEGIES}, minItems=1, uniqueItems=True
                        ),
                        "topK": {"type": "integer", "minimum": 1, "maximum": 1000},
                    },
                    ["strategies"],
                ),
                "composition": obj(
                    {
                        "strategy": {"enum": ["single", "hybrid"]},
                        "ranking": obj(
                            {
                                "algorithm": {
                                    "enum": [
                                        "reciprocal_rank_fusion",
                                        "weighted",
                                        "provider_relevance",
                                    ]
                                },
                                "scoreNormalization": {
                                    "enum": ["none", "min_max", "z_score"]
                                },
                                "parameters": obj(
                                    {
                                        "k": {
                                            "type": "integer",
                                            "minimum": 1,
                                            "maximum": 1000,
                                        },
                                        "weights": {
                                            "type": "object",
                                            "additionalProperties": {
                                                "type": "number",
                                                "minimum": 0,
                                            },
                                        },
                                    }
                                ),
                            },
                            ["algorithm"],
                        ),
                        "deduplication": {"type": "boolean"},
                        "preserveProvenance": {"type": "boolean"},
                    },
                    ["strategy", "ranking"],
                ),
                "authorization": obj(
                    {
                        "enforceSourcePermissions": {"type": "boolean"},
                        "tenantScoped": {"type": "boolean"},
                        "requiredClaims": arr(
                            {"type": "string", "pattern": "^[A-Za-z0-9_.:-]{1,128}$"},
                            uniqueItems=True,
                        ),
                    },
                    ["enforceSourcePermissions", "tenantScoped"],
                ),
                "output": obj(
                    {
                        "includeSources": {"type": "boolean"},
                        "includeRelationships": {"type": "boolean"},
                        "includeRelevance": {"type": "boolean"},
                    }
                ),
            },
            ["sources", "retrieval", "composition", "authorization"],
        ),
        defs={
            "source": obj(
                {
                    "name": ref("slug"),
                    "integration": ref("slug"),
                    "provider": ref("slug"),
                    "extensions": slugs,
                    "capabilities": arr(
                        ref("capabilityId"), minItems=1, uniqueItems=True
                    ),
                },
                ["name", "capabilities"],
                anyOf=[{"required": ["integration"]}, {"required": ["provider"]}],
            )
        },
        path="grounding/grounding.v1.schema.json",
    ),
}

FIELD = {"type": "string", "pattern": "^[A-Za-z][A-Za-z0-9_]{0,127}$"}
MODEL_DOMAIN = {"type": "string", "pattern": "^[A-Za-z][A-Za-z0-9_.]{0,127}$"}
CLAIM = {"type": "string", "pattern": "^[A-Za-z0-9_.:-]{1,128}$"}


def entity_ref(extra=None, required=("domain", "entity")):
    return obj(
        {
            "domain": ref("slug"),
            "entity": FIELD,
            "version": ref("versionToken"),
            **(extra or {}),
        },
        required,
    )


schemas["workflows/workflow.v1.schema.json"] = contract(
    "Workflow",
    "Workflow",
    "Workflow mapping (compiler pass workflow-mapping-generation). Binds each step to a model, "
    "an integration and a capability, and traverses model relationships. Steps run in dependency waves.",
    obj(
        {
            "description": {"type": "string", "maxLength": 2000},
            "requiredClaims": arr(CLAIM, uniqueItems=True),
            "input": obj(
                {"name": ref("slug"), "version": ref("semver")}, ["name", "version"]
            ),
            "steps": arr({"$ref": "#/$defs/step"}, minItems=1, maxItems=64),
            "intent": obj(
                {
                    "examples": arr(
                        {"type": "string", "minLength": 3, "maxLength": 500},
                        minItems=1,
                        maxItems=32,
                        uniqueItems=True,
                    ),
                    "terms": arr(
                        {"type": "string", "minLength": 1, "maxLength": 128},
                        uniqueItems=True,
                    ),
                    "aliasWeights": {
                        "$ref": "../models/model.v1.schema.json#/$defs/aliasWeights"
                    },
                },
                ["examples"],
            ),
        },
        ["steps"],
    ),
    defs={
        "step": obj(
            {
                "id": ref("slug"),
                "operation": {"enum": ["read", "search"]},
                "model": ref("modelRef"),
                "integration": ref("slug"),
                "capability": ref("capabilityId"),
                "via": obj(
                    {"from": ref("slug"), "relationship": FIELD},
                    ["from", "relationship"],
                ),
                "where": {
                    "type": "object",
                    "propertyNames": FIELD,
                    "additionalProperties": obj({"input": FIELD}, ["input"]),
                },
                "after": arr(ref("slug"), uniqueItems=True),
                "select": arr(FIELD, minItems=1, uniqueItems=True),
                "requiredClaims": arr(CLAIM, uniqueItems=True),
            },
            ["id", "operation", "model", "capability"],
        )
    },
    path="workflows/workflow.v1.schema.json",
)

schemas["services/evidence.v1.schema.json"] = contract(
    "Evidence",
    "Evidence",
    "Versioned typed input/output contract used at Service and workflow boundaries.",
    obj(
        {
            "description": {"type": "string", "maxLength": 2000},
            "fields": arr({"$ref": "#/$defs/field"}, minItems=1, maxItems=256),
        },
        ["fields"],
    ),
    defs={
        "field": obj(
            {
                "name": FIELD,
                "type": ref("typeName"),
                "required": {"type": "boolean"},
                "nullable": {"type": "boolean"},
                "validation": ref("validation"),
                "description": {"type": "string", "maxLength": 1000},
            },
            ["name", "type"],
        )
    },
    path="services/evidence.v1.schema.json",
)

schemas["services/service.v1.schema.json"] = contract(
    "Service",
    "Service",
    "Reusable business capability implemented by host logic or a compiled Workflow. A Service is not a protocol endpoint or a second workflow engine.",
    obj(
        {
            "description": {"type": "string", "minLength": 1, "maxLength": 2000},
            "integration": ref("slug"),
            "domain": MODEL_DOMAIN,
            "intent": obj(
                {
                    "examples": arr(
                        {"type": "string", "minLength": 3, "maxLength": 500},
                        minItems=1,
                        maxItems=32,
                        uniqueItems=True,
                    ),
                    "terms": arr(
                        {"type": "string", "minLength": 1, "maxLength": 128},
                        uniqueItems=True,
                    ),
                    "aliasWeights": {
                        "$ref": "../models/model.v1.schema.json#/$defs/aliasWeights"
                    },
                },
                ["examples"],
            ),
            "input": obj(
                {"name": ref("slug"), "version": ref("semver")}, ["name", "version"]
            ),
            "output": obj(
                {"name": ref("slug"), "version": ref("semver")}, ["name", "version"]
            ),
            "capabilities": caps,
            "implementation": {
                "oneOf": [
                    obj(
                        {
                            "type": {"const": "host"},
                            "handler": {
                                "type": "string",
                                "pattern": "^[A-Za-z_][A-Za-z0-9_.+`]{0,255}$",
                            },
                        },
                        ["type", "handler"],
                    ),
                    obj(
                        {"type": {"const": "workflow"}, "workflow": ref("slug")},
                        ["type", "workflow"],
                    ),
                ]
            },
            "requiredClaims": arr(CLAIM, uniqueItems=True),
        },
        ["description", "intent", "capabilities", "implementation"],
    ),
    path="services/service.v1.schema.json",
)

schemas["semantic/composition.v1.schema.json"] = contract(
    "Composition",
    "Composition",
    "Semantic composition (compiler passes semantic-composition-compilation and "
    "stitching-model-generation). References only: entities, fields and relationships are validated against the "
    "generated vocabularies and relationship graph; nothing is defined here.",
    obj(
        {
            "domains": arr(
                obj(
                    {
                        "name": ref("slug"),
                        "modelDomain": MODEL_DOMAIN,
                        "taskQueue": ref("slug"),
                    },
                    ["name", "modelDomain"],
                ),
                minItems=1,
            ),
            "links": arr(
                obj(
                    {"name": ref("slug"), "from": entity_ref(), "relationship": FIELD},
                    ["name", "from", "relationship"],
                )
            ),
            "concepts": arr({"$ref": "#/$defs/concept"}, minItems=1),
        },
        ["domains", "links", "concepts"],
    ),
    defs={
        "concept": obj(
            {
                "name": ref("slug"),
                "note": {"type": "string", "maxLength": 2000},
                "subject": entity_ref(
                    {"field": FIELD, "selectedBy": FIELD},
                    ("domain", "entity", "field", "selectedBy"),
                ),
                "anchors": arr(
                    entity_ref({"orFields": arr(FIELD, uniqueItems=True)}), minItems=1
                ),
                "fragments": arr(
                    obj(
                        {
                            "id": ref("slug"),
                            "domain": ref("slug"),
                            "entity": FIELD,
                            "version": ref("versionToken"),
                            "select": arr(FIELD, minItems=1, uniqueItems=True),
                            "after": arr(ref("slug"), uniqueItems=True),
                            "link": ref("slug"),
                            "bind": {"enum": ["single", "first", "map"]},
                            "take": {"type": "integer", "minimum": 1, "maximum": 1000},
                            "filters": {
                                "type": "object",
                                "additionalProperties": {
                                    "type": ["string", "number", "integer", "boolean"]
                                },
                            },
                        },
                        ["id", "domain", "entity", "select"],
                    ),
                    minItems=1,
                ),
            },
            ["name", "subject", "anchors", "fragments"],
        )
    },
    path="semantic/composition.v1.schema.json",
)

# Generated wire contracts used by domain API metadata discovery and activity result envelopes.
ALIAS_ENTRY = obj(
    {
        "value": {"type": "string", "minLength": 1},
        "weight": {"type": "number", "minimum": 0, "maximum": 1},
        "weightPercent": {"type": "integer", "minimum": 0, "maximum": 100},
    },
    ["value", "weight", "weightPercent"],
)
schemas["services/intent-domain-metadata.v1.schema.json"] = {
    "$schema": DRAFT,
    "$id": BASE + "services/intent-domain-metadata.v1.schema.json",
    "title": "Intent Domain Metadata",
    "description": "Generated semantic capability catalogue published by a domain API for workflow-level lexical grounding. Descriptive metadata is not an execution grant.",
    **obj(
        {
            "schema": {"const": "foundgine.intent-domain-metadata.v1"},
            "domain": {"type": "string", "minLength": 1},
            "metadataVersion": {"type": "string", "minLength": 1},
            "fingerprint": {"type": "string", "pattern": "^[a-f0-9]{64}$"},
            "models": arr(
                obj(
                    {
                        "name": {"type": "string"},
                        "version": {"type": "string"},
                        "description": {"type": "string"},
                        "aliases": arr(ALIAS_ENTRY),
                        "fields": arr({"type": "object"}),
                        "relationships": arr({"type": "object"}),
                        "integrations": arr({"type": "string"}),
                    },
                    [
                        "name",
                        "version",
                        "aliases",
                        "fields",
                        "relationships",
                        "integrations",
                    ],
                )
            ),
            "mutations": arr({"type": "object"}),
            "evidence": arr(
                obj(
                    {
                        "name": {"type": "string"},
                        "version": {"type": "string"},
                        "fields": arr({"type": "object"}),
                    },
                    ["name", "version", "fields"],
                )
            ),
            "services": arr(
                obj(
                    {
                        "name": {"type": "string"},
                        "version": {"type": "string"},
                        "description": {"type": "string"},
                        "aliases": arr(ALIAS_ENTRY),
                        "intentExamples": arr({"type": "string"}),
                        "capabilities": arr({"type": "string"}),
                        "input": {"type": ["object", "null"]},
                        "output": {"type": ["object", "null"]},
                        "implementation": {"type": "object"},
                        "requiredClaims": arr({"type": "string"}),
                    },
                    [
                        "name",
                        "version",
                        "description",
                        "aliases",
                        "intentExamples",
                        "capabilities",
                        "implementation",
                    ],
                )
            ),
            "subworkflows": arr({"type": "object"}),
        },
        [
            "schema",
            "domain",
            "metadataVersion",
            "fingerprint",
            "models",
            "mutations",
            "services",
            "evidence",
            "subworkflows",
        ],
    ),
}
schemas["services/activity-metadata-envelope.v1.schema.json"] = {
    "$schema": DRAFT,
    "$id": BASE + "services/activity-metadata-envelope.v1.schema.json",
    "title": "Activity Metadata Envelope",
    "description": "Standard domain activity result envelope linking the result and Evidence to the immutable domain metadata snapshot used.",
    **obj(
        {
            "schema": {"const": "foundgine.activity-metadata-envelope.v1"},
            "integration": {"type": "string", "minLength": 1},
            "domain": {"type": "string", "minLength": 1},
            "domainMetadata": obj(
                {
                    "fingerprint": {"type": "string", "pattern": "^[a-f0-9]{64}$"},
                    "metadataVersion": {"type": "string"},
                    "endpoint": {"const": "/.well-known/foundgine/domain-metadata"},
                },
                ["fingerprint", "metadataVersion", "endpoint"],
            ),
            "contracts": obj(
                {
                    "models": arr(
                        obj(
                            {"name": {"type": "string"}, "version": {"type": "string"}},
                            ["name", "version"],
                        )
                    ),
                    "services": arr(
                        obj(
                            {"name": {"type": "string"}, "version": {"type": "string"}},
                            ["name", "version"],
                        )
                    ),
                    "subworkflows": arr(
                        obj(
                            {"name": {"type": "string"}, "version": {"type": "string"}},
                            ["name", "version"],
                        )
                    ),
                },
                ["models", "services", "subworkflows"],
            ),
            "evidence": obj(
                {"name": {"type": "string"}, "version": {"type": "string"}},
                ["name", "version"],
            ),
            "result": {},
        },
        ["schema", "integration", "domain", "domainMetadata", "contracts", "result"],
    ),
}

for relative, schema in schemas.items():
    path = ROOT / relative
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(
        json.dumps(schema, indent=2, ensure_ascii=False) + "\n", encoding="utf-8"
    )
print(f"{len(schemas)} schemas")
