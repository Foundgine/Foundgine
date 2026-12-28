"""Registries (spec 5-8) and registry validation (spec 4.1 step 7).

Kinds, protocols, providers, adapters, capabilities and extensions are independent registries that only reference each
other by identifier. Every cross-reference is checked here, before any integration or grounding contract is compiled.
"""

from __future__ import annotations

from dataclasses import dataclass, field

from .contracts import Contract
from .diagnostics import Diagnostics

STATUS_ORDER = [
    "registered",
    "adapter-implemented",
    "capabilities-declared",
    "configuration-validated",
    "conformance-tested",
    "certified",
    "supported",
]


@dataclass
class Registries:
    kinds: dict[str, Contract] = field(default_factory=dict)
    capabilities: dict[str, Contract] = field(default_factory=dict)  # keyed by spec.id
    protocols: dict[str, Contract] = field(default_factory=dict)
    providers: dict[str, Contract] = field(default_factory=dict)
    extensions: dict[str, Contract] = field(default_factory=dict)
    adapters: dict[str, Contract] = field(default_factory=dict)
    models: dict[str, Contract] = field(
        default_factory=dict
    )  # Name@version and domain.Name@version
    integrations: dict[str, Contract] = field(default_factory=dict)
    groundings: dict[str, Contract] = field(default_factory=dict)
    workflows: dict[str, Contract] = field(default_factory=dict)
    services: dict[str, Contract] = field(default_factory=dict)
    evidence: dict[str, Contract] = field(default_factory=dict)
    compositions: dict[str, Contract] = field(default_factory=dict)
    ambiguous_models: dict[str, list[str]] = field(
        default_factory=dict
    )  # unqualified Name@version -> domains

    def adapters_for(self, provider: str) -> list[Contract]:
        return [
            a
            for _, a in sorted(self.adapters.items())
            if a.spec["provider"]["name"] == provider
        ]

    def capability_closure(self, ids) -> set[str]:
        """A composite capability (hybrid_search) also satisfies the capabilities it implies."""
        result, stack = set(), list(ids)
        while stack:
            cid = stack.pop()
            if cid in result:
                continue
            result.add(cid)
            capability = self.capabilities.get(cid)
            if capability:
                stack.extend(capability.spec.get("implies", []))
        return result

    def all_contracts(self) -> list[Contract]:
        seen, result = set(), []
        for table in (
            self.kinds,
            self.capabilities,
            self.protocols,
            self.providers,
            self.extensions,
            self.adapters,
            self.models,
            self.integrations,
            self.groundings,
            self.workflows,
            self.services,
            self.evidence,
            self.compositions,
        ):
            for contract in table.values():
                if id(contract) not in seen:
                    seen.add(id(contract))
                    result.append(contract)
        return sorted(result, key=lambda c: c.key)


def build(contracts: list[Contract], d: Diagnostics) -> Registries:
    r = Registries()
    slots = {
        "IntegrationKind": r.kinds,
        "Protocol": r.protocols,
        "Provider": r.providers,
        "Extension": r.extensions,
        "Adapter": r.adapters,
        "Integration": r.integrations,
        "Grounding": r.groundings,
        "Workflow": r.workflows,
        "Service": r.services,
        "Evidence": r.evidence,
        "Composition": r.compositions,
    }
    for contract in contracts:
        if contract.kind == "Evidence":
            key = f"{contract.name}@{contract.version}"
            if key in r.evidence:
                d.error(
                    "REGISTRY_DUPLICATE",
                    contract.key,
                    f"Duplicate Evidence contract {key!r}.",
                )
                continue
            field_names = [
                field["name"].casefold() for field in contract.spec["fields"]
            ]
            if len(field_names) != len(set(field_names)):
                d.error(
                    "EVIDENCE_FIELD_DUPLICATE",
                    contract.key,
                    "Evidence field names must be unique, ignoring case.",
                )
                continue
            r.evidence[key] = contract
            continue
        if contract.kind == "Model":
            spec = contract.spec
            plain, qualified = (
                f"{spec['name']}@{spec['version']}",
                f"{spec['domain']}.{spec['name']}@{spec['version']}",
            )
            if qualified in r.models and r.models[qualified] is not contract:
                d.error(
                    "REGISTRY_DUPLICATE",
                    contract.key,
                    f"Duplicate model identity {qualified!r}.",
                )
            r.models[qualified] = contract
            # The unqualified identity is a convenience: it stays usable only while exactly one domain declares it.
            if plain in r.ambiguous_models:
                r.ambiguous_models[plain] = sorted(
                    {*r.ambiguous_models[plain], spec["domain"]}
                )
            elif plain in r.models and r.models[plain] is not contract:
                other = r.models.pop(plain).spec["domain"]
                if other == spec["domain"]:
                    d.error(
                        "REGISTRY_DUPLICATE",
                        contract.key,
                        f"Duplicate model identity {plain!r}.",
                    )
                else:
                    r.ambiguous_models[plain] = sorted({other, spec["domain"]})
            else:
                r.models[plain] = contract
            continue
        if contract.kind == "Capability":
            table, key = r.capabilities, contract.spec["id"]
            if contract.name != key.replace("_", "-"):
                d.error(
                    "REGISTRY_CAPABILITY_NAME",
                    contract.key,
                    f"metadata.name must be {key.replace('_', '-')!r} for capability id {key!r}.",
                )
        else:
            table, key = slots[contract.kind], contract.name
        if key in table:
            d.error(
                "REGISTRY_DUPLICATE",
                contract.key,
                f"Duplicate {contract.kind} {key!r} "
                f"({table[key].source} and {contract.source}).",
            )
            continue
        table[key] = contract
    _validate(r, d)
    return r


def _require(
    d: Diagnostics, where: str, code: str, names, table: dict, what: str
) -> None:
    for name in names:
        if name not in table:
            d.error(code, where, f"Unknown {what} {name!r}.")


def _passed(adapter: Contract) -> bool:
    return adapter.spec["conformance"]["status"] == "passed"


def _validate(r: Registries, d: Diagnostics) -> None:
    interfaces_by_capability = {
        cid: c.spec["interface"] for cid, c in r.capabilities.items()
    }
    for capability in r.capabilities.values():
        _require(
            d,
            capability.key,
            "REGISTRY_REFERENCE_UNKNOWN",
            capability.spec.get("implies", []),
            r.capabilities,
            "capability",
        )
    for protocol in r.protocols.values():
        _require(
            d,
            protocol.key,
            "REGISTRY_REFERENCE_UNKNOWN",
            protocol.spec["integrationKinds"],
            r.kinds,
            "integration kind",
        )
        _require(
            d,
            protocol.key,
            "REGISTRY_REFERENCE_UNKNOWN",
            protocol.spec.get("capabilities", []),
            r.capabilities,
            "capability",
        )
        for auth in protocol.spec.get("authentication", []):
            extension = r.extensions.get(auth)
            if extension is None or extension.spec["family"] != "authentication":
                d.error(
                    "REGISTRY_REFERENCE_UNKNOWN",
                    protocol.key,
                    f"Unknown authentication extension {auth!r}.",
                )
    for extension in r.extensions.values():
        _require(
            d,
            extension.key,
            "REGISTRY_REFERENCE_UNKNOWN",
            extension.spec.get("appliesTo", []),
            r.providers,
            "provider",
        )
        _require(
            d,
            extension.key,
            "REGISTRY_REFERENCE_UNKNOWN",
            extension.spec.get("enablesCapabilities", []),
            r.capabilities,
            "capability",
        )
        _require(
            d,
            extension.key,
            "REGISTRY_REFERENCE_UNKNOWN",
            extension.spec.get("requires", []),
            r.extensions,
            "extension",
        )
    for adapter in r.adapters.values():
        spec, where = adapter.spec, adapter.key
        _require(
            d,
            where,
            "REGISTRY_REFERENCE_UNKNOWN",
            spec["integrationKinds"],
            r.kinds,
            "integration kind",
        )
        _require(
            d,
            where,
            "REGISTRY_REFERENCE_UNKNOWN",
            [spec["provider"]["name"]],
            r.providers,
            "provider",
        )
        _require(
            d,
            where,
            "REGISTRY_REFERENCE_UNKNOWN",
            [spec["protocol"]["name"]],
            r.protocols,
            "protocol",
        )
        interfaces = set(spec["interfaces"])
        for kind_name in spec["integrationKinds"]:
            kind = r.kinds.get(kind_name)
            if kind and not set(kind.spec["requiredInterfaces"]) <= interfaces:
                missing = sorted(set(kind.spec["requiredInterfaces"]) - interfaces)
                d.error(
                    "ADAPTER_INTERFACE_MISSING",
                    where,
                    f"Kind {kind_name!r} requires {missing}.",
                )
        protocol = r.protocols.get(spec["protocol"]["name"])
        if protocol:
            bad = sorted(
                set(spec["protocol"]["versions"]) - set(protocol.spec["versions"])
            )
            if bad:
                d.error(
                    "ADAPTER_PROTOCOL_VERSION",
                    where,
                    f"Protocol {protocol.name!r} has no versions {bad}.",
                )
            for kind_name in spec["integrationKinds"]:
                if kind_name not in protocol.spec["integrationKinds"]:
                    d.error(
                        "ADAPTER_PROTOCOL_KIND",
                        where,
                        f"Protocol {protocol.name!r} does not serve kind "
                        f"{kind_name!r}.",
                    )
        provider = r.providers.get(spec["provider"]["name"])
        if (
            provider
            and protocol
            and provider.spec.get("protocols")
            and protocol.name not in provider.spec["protocols"]
        ):
            d.error(
                "ADAPTER_PROTOCOL_PROVIDER",
                where,
                f"Provider {provider.name!r} does not speak {protocol.name!r}.",
            )
        for capability in spec["capabilities"]:
            cid = capability["id"]
            if cid not in r.capabilities:
                d.error(
                    "REGISTRY_REFERENCE_UNKNOWN", where, f"Unknown capability {cid!r}."
                )
                continue
            if interfaces_by_capability[cid] not in interfaces:
                d.error(
                    "ADAPTER_CAPABILITY_INTERFACE",
                    where,
                    f"Capability {cid!r} needs interface {interfaces_by_capability[cid]!r}.",
                )
            for ext_name in capability.get("requiresExtensions", []):
                extension = r.extensions.get(ext_name)
                if extension is None:
                    d.error(
                        "REGISTRY_REFERENCE_UNKNOWN",
                        where,
                        f"Unknown extension {ext_name!r}.",
                    )
                elif spec["provider"]["name"] not in extension.spec.get(
                    "appliesTo", [spec["provider"]["name"]]
                ):
                    d.error(
                        "EXTENSION_INCOMPATIBLE",
                        where,
                        f"Extension {ext_name!r} does not apply to {spec['provider']['name']!r}.",
                    )
        if spec["lifecycle"] == "stable" and not _passed(adapter):
            d.error(
                "LIFECYCLE_STABLE_UNTESTED",
                where,
                "A stable adapter needs conformance.status: passed.",
            )
        if spec.get("tier") == "certified" and not _passed(adapter):
            d.error(
                "TIER_CERTIFIED_UNTESTED",
                where,
                "A certified adapter needs conformance.status: passed.",
            )
    for provider in r.providers.values():
        spec, where = provider.spec, provider.key
        _require(
            d,
            where,
            "REGISTRY_REFERENCE_UNKNOWN",
            spec["integrationKinds"],
            r.kinds,
            "integration kind",
        )
        _require(
            d,
            where,
            "REGISTRY_REFERENCE_UNKNOWN",
            spec.get("protocols", []),
            r.protocols,
            "protocol",
        )
        _require(
            d,
            where,
            "REGISTRY_REFERENCE_UNKNOWN",
            spec.get("capabilityTargets", []),
            r.capabilities,
            "capability",
        )
        if spec.get("parent"):
            _require(
                d,
                where,
                "REGISTRY_REFERENCE_UNKNOWN",
                [spec["parent"]],
                r.providers,
                "parent provider",
            )
        adapters = r.adapters_for(provider.name)
        level = STATUS_ORDER.index(spec["status"])
        if level >= STATUS_ORDER.index("adapter-implemented") and not adapters:
            d.error(
                "REGISTRY_STATUS_UNPROVEN",
                where,
                f"Status {spec['status']!r} requires a registered adapter; "
                f"none exists.",
            )
        if level >= STATUS_ORDER.index("conformance-tested") and not any(
            _passed(a) for a in adapters
        ):
            d.error(
                "REGISTRY_STATUS_UNPROVEN",
                where,
                f"Status {spec['status']!r} requires an adapter whose "
                f"conformance passed.",
            )
        if spec["lifecycle"] == "stable" and not any(_passed(a) for a in adapters):
            d.error(
                "LIFECYCLE_STABLE_UNTESTED",
                where,
                "A stable provider needs an adapter whose conformance passed.",
            )
