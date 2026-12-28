"""Integration classification, protocol/provider binding, adapter and extension compatibility and capability validation
(compiler passes 4-10). Produces one provider binding per Integration contract. Shared with grounding source binding.
"""

from __future__ import annotations

import re

from .contracts import Contract
from .diagnostics import Diagnostics
from .mapping import normalize_mappings
from .registry import Registries

CREDENTIAL_MATERIAL = re.compile(
    r"(Bearer\s|eyJ[A-Za-z0-9_-]{8,}|-----BEGIN|password=|pwd=|AKIA[0-9A-Z]{16}|sk-[A-Za-z0-9]{20,}|://[^/\s:@]+:[^/\s@]+@)"
)


def strings(node):
    if isinstance(node, str):
        yield node
    elif isinstance(node, dict):
        for key, value in node.items():
            yield str(key)
            yield from strings(value)
    elif isinstance(node, list):
        for value in node:
            yield from strings(value)


def check_inline_credentials(node, where: str, d: Diagnostics) -> bool:
    for text in strings(node):
        if CREDENTIAL_MATERIAL.search(text):
            d.error(
                "CREDENTIAL_INLINE",
                where,
                "Credential material is not allowed inline; use a secretRef.",
            )
            return False
    return True


def check_lifecycle(contract: Contract, d: Diagnostics, where: str, what: str) -> bool:
    lifecycle = contract.spec.get("lifecycle")
    if lifecycle == "retired":
        d.error("LIFECYCLE_RETIRED", where, f"{what} {contract.name!r} is retired.")
        return False
    if lifecycle == "deprecated":
        d.warning(
            "LIFECYCLE_DEPRECATED", where, f"{what} {contract.name!r} is deprecated."
        )
    return True


def adapter_capabilities(
    adapter: Contract, extensions: set[str], r: Registries
) -> set[str]:
    """Capabilities an adapter provides given the extensions installed on the bound provider."""
    usable = [
        c["id"]
        for c in adapter.spec["capabilities"]
        if set(c.get("requiresExtensions", [])) <= extensions
    ]
    return r.capability_closure(usable)


def resolve_extensions(
    names: list[str], provider: str, r: Registries, d: Diagnostics, where: str
) -> set[str] | None:
    ok = True
    for name in names:
        extension = r.extensions.get(name)
        if extension is None:
            d.error("EXTENSION_UNKNOWN", where, f"Unknown extension {name!r}.")
            ok = False
            continue
        applies = extension.spec.get("appliesTo")
        if applies and provider not in applies:
            d.error(
                "EXTENSION_INCOMPATIBLE",
                where,
                f"Extension {name!r} applies to {applies}, not {provider!r}.",
            )
            ok = False
        for dependency in extension.spec.get("requires", []):
            if dependency not in names:
                d.error(
                    "EXTENSION_DEPENDENCY_MISSING",
                    where,
                    f"Extension {name!r} requires {dependency!r}.",
                )
                ok = False
        ok = check_lifecycle(extension, d, where, "Extension") and ok
    return set(names) if ok else None


def select_adapter(
    candidates: list[Contract],
    wanted: set[str],
    extensions: set[str],
    r: Registries,
    d: Diagnostics,
    where: str,
    provider: str,
    named: str | None = None,
) -> Contract | None:
    if named:
        candidates = [a for a in candidates if a.name == named]
        if not candidates:
            d.error(
                "ADAPTER_NOT_FOUND",
                where,
                f"Adapter {named!r} does not match provider {provider!r} with this "
                f"kind, protocol and versions.",
            )
            return None
    able = [a for a in candidates if wanted <= adapter_capabilities(a, extensions, r)]
    if not able:
        if candidates:
            best = max(
                candidates,
                key=lambda a: (
                    len(wanted & adapter_capabilities(a, extensions, r)),
                    a.name,
                ),
            )
            missing = sorted(wanted - adapter_capabilities(best, extensions, r))
            needs = sorted(
                {
                    e
                    for a in candidates
                    for c in a.spec["capabilities"]
                    if c["id"] in missing
                    for e in c.get("requiresExtensions", [])
                }
                - extensions
            )
            hint = f" Enable extensions {needs} on the source." if needs else ""
            d.error(
                "CAPABILITY_UNSUPPORTED",
                where,
                f"No registered adapter for {provider!r} implements {missing}; closest is {best.name!r}.{hint}",
            )
        else:
            targets = (
                r.providers[provider].spec.get("capabilityTargets", [])
                if provider in r.providers
                else []
            )
            planned = sorted(wanted & set(targets))
            note = (
                f" {planned} are catalogue targets only, not implemented."
                if planned
                else ""
            )
            d.error(
                "ADAPTER_NOT_FOUND",
                where,
                f"No registered adapter matches provider {provider!r} for this "
                f"binding.{note}",
            )
        return None
    if len(able) > 1:
        d.error(
            "ADAPTER_AMBIGUOUS",
            where,
            f"Adapters {[a.name for a in able]} all qualify; name one with 'adapter'.",
        )
        return None
    adapter = able[0]
    if not check_lifecycle(adapter, d, where, "Adapter"):
        return None
    if adapter.spec["conformance"]["status"] != "passed":
        d.warning(
            "ADAPTER_NOT_CERTIFIED",
            where,
            f"Adapter {adapter.name!r} is {adapter.spec['lifecycle']} and has not passed conformance.",
        )
    return adapter


def _version(
    ref: dict, versions: list[str], what: str, d: Diagnostics, where: str
) -> str | None:
    version = ref.get("version")
    if version is None:
        if len(versions) == 1:
            return versions[0]
        d.error(
            f"{what}_VERSION_REQUIRED",
            where,
            f"{ref['name']!r} supports {versions}; name a version.",
        )
        return None
    if version not in versions:
        d.error(
            f"{what}_VERSION_UNSUPPORTED",
            where,
            f"{ref['name']!r} version {version!r} is not one of {versions}.",
        )
        return None
    return version


def candidate_adapters(
    r: Registries,
    kind: str,
    protocol: str,
    protocol_version: str,
    provider: str,
    provider_version: str | None,
) -> list[Contract]:
    result = []
    for adapter in r.adapters_for(provider):
        spec = adapter.spec
        if kind not in spec["integrationKinds"] or spec["protocol"]["name"] != protocol:
            continue
        if protocol_version not in spec["protocol"]["versions"]:
            continue
        if (
            provider_version is not None
            and provider_version not in spec["provider"]["versions"]
        ):
            continue
        result.append(adapter)
    return result


def resolve_integration(
    integration: Contract, r: Registries, d: Diagnostics
) -> dict | None:
    spec, where = integration.spec, integration.key
    errors_before = len(d.errors)
    check_inline_credentials(spec, where, d)
    kind = r.kinds.get(spec["integrationKind"])
    if kind is None:
        d.error(
            "KIND_UNKNOWN",
            where,
            f"Unknown integration kind {spec['integrationKind']!r}.",
        )
    model = r.models.get(spec["model"])
    if model is None:
        domains = r.ambiguous_models.get(spec["model"])
        d.error(
            "MODEL_UNKNOWN",
            where,
            f"Model {spec['model']!r} is not registered."
            if not domains
            else f"Model {spec['model']!r} is declared by several domains {domains}; qualify it as <domain>.{spec['model']}.",
        )
    protocol = r.protocols.get(spec["protocol"]["name"])
    if protocol is None:
        d.error(
            "PROTOCOL_UNKNOWN", where, f"Unknown protocol {spec['protocol']['name']!r}."
        )
    provider = r.providers.get(spec["provider"]["name"])
    if provider is None:
        d.error(
            "PROVIDER_UNKNOWN",
            where,
            f"Provider {spec['provider']['name']!r} is not in the Provider Registry.",
        )
    for cid in spec["capabilities"]:
        if cid not in r.capabilities:
            d.error("CAPABILITY_UNKNOWN", where, f"Unknown capability {cid!r}.")
    if len(d.errors) > errors_before:
        return None

    if spec["integrationKind"] not in protocol.spec["integrationKinds"]:
        d.error(
            "PROTOCOL_KIND_MISMATCH",
            where,
            f"Protocol {protocol.name!r} does not serve kind {kind.name!r}.",
        )
    if spec["integrationKind"] not in provider.spec["integrationKinds"]:
        d.error(
            "PROVIDER_KIND_MISMATCH",
            where,
            f"Provider {provider.name!r} is not registered for kind {kind.name!r}.",
        )
    if (
        provider.spec.get("protocols")
        and protocol.name not in provider.spec["protocols"]
    ):
        d.error(
            "PROVIDER_PROTOCOL_MISMATCH",
            where,
            f"Provider {provider.name!r} does not speak {protocol.name!r}.",
        )
    protocol_version = _version(
        spec["protocol"], protocol.spec["versions"], "PROTOCOL", d, where
    )
    check_lifecycle(provider, d, where, "Provider")
    unoffered = sorted(
        set(spec["capabilities"])
        - r.capability_closure(protocol.spec.get("capabilities", []))
    )
    if protocol.spec.get("capabilities") and unoffered:
        d.error(
            "PROTOCOL_CAPABILITY_MISMATCH",
            where,
            f"Protocol {protocol.name!r} does not offer {unoffered}.",
        )
    auth = spec.get("authenticationRef")
    if auth:
        extension = r.extensions.get(auth)
        if extension is None or extension.spec["family"] != "authentication":
            d.error(
                "AUTHENTICATION_UNKNOWN",
                where,
                f"{auth!r} is not a registered authentication extension.",
            )
        elif (
            protocol.spec.get("authentication")
            and auth not in protocol.spec["authentication"]
        ):
            d.error(
                "AUTHENTICATION_UNSUPPORTED",
                where,
                f"Protocol {protocol.name!r} supports {protocol.spec['authentication']}, not {auth!r}.",
            )
    if spec.get("connection") and not auth:
        d.warning(
            "AUTHENTICATION_UNDECLARED",
            where,
            "A connection without authenticationRef relies on the host.",
        )
    extensions = resolve_extensions(
        spec.get("extensions", []), provider.name, r, d, where
    )
    if len(d.errors) > errors_before or protocol_version is None or extensions is None:
        return None

    provider_version = spec["provider"].get("version")
    candidates = candidate_adapters(
        r, kind.name, protocol.name, protocol_version, provider.name, provider_version
    )
    if (
        not candidates
        and provider_version is not None
        and candidate_adapters(
            r, kind.name, protocol.name, protocol_version, provider.name, None
        )
    ):
        d.error(
            "PROVIDER_VERSION_UNSUPPORTED",
            where,
            f"No adapter supports {provider.name!r} version {provider_version!r}.",
        )
        return None
    named = (spec.get("adapter") or {}).get("name")
    adapter = select_adapter(
        candidates,
        set(spec["capabilities"]),
        extensions,
        r,
        d,
        where,
        provider.name,
        named,
    )
    if adapter is None:
        return None
    if (
        named
        and spec["adapter"].get("version")
        and spec["adapter"]["version"] != adapter.version
    ):
        d.error(
            "ADAPTER_VERSION_UNSUPPORTED",
            where,
            f"Adapter {adapter.name!r} is version {adapter.version!r}.",
        )
        return None

    targets = protocol.spec.get("mappingTargets", [])
    allowed = set(targets) or None
    default = kind.spec["defaultMappingTarget"]
    if allowed and default not in allowed:
        default = targets[
            0
        ]  # e.g. a grounding integration over postgresql-wire maps shorthand to columns
    mappings = normalize_mappings(spec, model.body, default, allowed, f"{where}", d)
    if len(d.errors) > errors_before:
        return None
    capability_interfaces = sorted(
        {r.capabilities[c].spec["interface"] for c in spec["capabilities"]}
    )
    binding = {
        "integration": integration.name,
        "integrationVersion": integration.version,
        "model": f"{model.spec['domain']}.{model.spec['name']}@{model.spec['version']}",
        "resolution": {
            "kind": kind.name,
            "protocol": protocol.name,
            "protocolVersion": protocol_version,
            "provider": provider.name,
            "providerVersion": provider_version,
            "adapter": adapter.name,
            "adapterVersion": adapter.version,
            "capabilities": sorted(spec["capabilities"]),
            "extensions": sorted(extensions),
        },
        "interfaces": sorted(
            set(kind.spec["requiredInterfaces"]) | set(capability_interfaces)
        ),
        "validationMode": spec.get("validationMode", "strict"),
        "mandatoryChecks": ["authorization", "model-constraints", "tenant-isolation"],
        "mappings": mappings,
    }
    if auth:
        binding["authenticationRef"] = auth
    if spec.get("connection"):
        connection = dict(spec["connection"])
        connection.setdefault("tenantScoped", True)
        binding["connection"] = connection
    return binding
