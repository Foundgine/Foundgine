"""Shared property mapping: normalization and compile-time checks (spec 13.2-13.3) and the runtime pipeline (spec 13.4).

Shorthand (`Sku: sku`) and expanded mappings normalize to one canonical form. Model constraints are mandatory and can
only be tightened by an integration; integration-added validation is the only part the observe/off modes relax.
"""

from __future__ import annotations

import re
import unicodedata
from datetime import date, datetime, time

from .diagnostics import Diagnostics

MAX_PATTERN_LENGTH = 256
MAX_REGEX_INPUT = 4096
_NESTED_QUANTIFIER = re.compile(
    r"\((?:[^()\\]|\\.)*[+*](?:[^()\\]|\\.)*\)\s*(?:[+*]|\{\d*,\d*\})"
)
_STRING_TYPES = {"string"}
_UUID = re.compile(
    r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
)
RULE_KEYS = ("pattern", "minLength", "maxLength", "minimum", "maximum", "enum")


def _rules(source: dict | None) -> dict:
    source = source or {}
    return {k: source[k] for k in RULE_KEYS if k in source}


def check_pattern(pattern: str, where: str, d: Diagnostics) -> bool:
    if len(pattern) > MAX_PATTERN_LENGTH:
        d.error(
            "MAPPING_PATTERN_UNSAFE",
            where,
            f"Pattern longer than {MAX_PATTERN_LENGTH} characters.",
        )
        return False
    if _NESTED_QUANTIFIER.search(pattern):
        d.error(
            "MAPPING_PATTERN_UNSAFE",
            where,
            f"Nested quantifier in {pattern!r} risks catastrophic backtracking.",
        )
        return False
    try:
        re.compile(pattern)
    except re.error as error:
        d.error("MAPPING_PATTERN_INVALID", where, f"{pattern!r}: {error}.")
        return False
    return True


def _weakening(model_prop: dict, mapping: dict) -> list[str]:
    problems = []
    model = _rules(model_prop.get("validation"))
    tight = _rules(mapping.get("validation"))
    for key, ok in (
        ("minLength", lambda m, i: i >= m),
        ("minimum", lambda m, i: i >= m),
        ("maxLength", lambda m, i: i <= m),
        ("maximum", lambda m, i: i <= m),
    ):
        if key in model and key in tight and not ok(model[key], tight[key]):
            problems.append(
                f"{key} {tight[key]} is looser than the model's {model[key]}"
            )
    if (
        "enum" in model
        and "enum" in tight
        and not set(map(repr, tight["enum"])) <= set(map(repr, model["enum"]))
    ):
        problems.append("enum adds values the model does not allow")
    if model_prop.get("required", True) and mapping.get("required") is False:
        problems.append("required: false weakens the model's required property")
    if not model_prop.get("nullable", False) and mapping.get("nullable") is True:
        problems.append("nullable: true weakens the model's non-nullable property")
    return problems


def normalize_mappings(
    integration: dict,
    model: dict,
    default_target: str,
    allowed_targets: set[str] | None,
    where: str,
    d: Diagnostics,
) -> list[dict]:
    """Canonical mapping list sorted by source property. Emits diagnostics for every violation."""
    raw = integration.get("propertyMappings")
    if raw is None:
        return []
    entries = (
        [
            {"sourceProperty": k, "target": {"type": default_target, "name": v}}
            for k, v in raw.items()
        ]
        if isinstance(raw, dict)
        else raw
    )
    properties = {p["name"]: p for p in model["spec"]["properties"]}
    seen_sources: set[str] = set()
    seen_targets: dict[tuple, str] = {}
    result = []
    for entry in entries:
        source = entry["sourceProperty"]
        here = f"{where}/propertyMappings/{source}"
        if source in seen_sources:
            d.error(
                "MAPPING_SOURCE_DUPLICATE",
                here,
                f"{source!r} is mapped more than once.",
            )
            continue
        seen_sources.add(source)
        prop = properties.get(source)
        if prop is None:
            d.error(
                "MAPPING_SOURCE_UNKNOWN", here, f"Model has no property {source!r}."
            )
            continue
        target = entry["target"]
        if allowed_targets is not None and target["type"] not in allowed_targets:
            d.error(
                "MAPPING_TARGET_TYPE",
                here,
                f"Target type {target['type']!r} is not allowed by the protocol {sorted(allowed_targets)}.",
            )
        key = (target["type"], target["name"])
        if key in seen_targets:
            d.error(
                "MAPPING_TARGET_DUPLICATE",
                here,
                f"Target {target['name']!r} is also mapped from {seen_targets[key]!r}.",
            )
        seen_targets[key] = source
        for problem in _weakening(prop, entry):
            d.error("MAPPING_WEAKENS_MODEL", here, problem + ".")
        for rules in (_rules(prop.get("validation")), _rules(entry.get("validation"))):
            if "pattern" in rules:
                check_pattern(rules["pattern"], here, d)
        transform = entry.get("transform") or {}
        if transform and prop["type"] not in _STRING_TYPES:
            d.error(
                "MAPPING_TRANSFORM_TYPE",
                here,
                f"String transforms do not apply to type {prop['type']!r}.",
            )
        if "default" in entry and not _type_ok(prop["type"], entry["default"]):
            d.error(
                "MAPPING_DEFAULT_TYPE",
                here,
                f"Default {entry['default']!r} is not a {prop['type']}.",
            )
        canonical = {
            "sourceProperty": source,
            "type": prop["type"],
            "target": {"type": target["type"], "name": target["name"]},
            "required": bool(
                prop.get("required", True) or entry.get("required", False)
            ),
            "nullable": bool(
                prop.get("nullable", False) and entry.get("nullable", True)
            ),
            "modelValidation": _rules(prop.get("validation")),
            "integrationValidation": _rules(entry.get("validation")),
            "transform": dict(sorted(transform.items())),
        }
        if "default" in entry:
            canonical["default"] = entry["default"]
        if prop.get("classification"):
            canonical["classification"] = prop["classification"]
        result.append(canonical)
    if isinstance(raw, (dict, list)):
        for name, prop in sorted(properties.items()):
            if (
                prop.get("required", True)
                and not prop.get("nullable", False)
                and name not in seen_sources
            ):
                d.error(
                    "MAPPING_REQUIRED_UNMAPPED",
                    f"{where}/propertyMappings",
                    f"Required model property {name!r} has no mapping.",
                )
    return sorted(result, key=lambda m: m["sourceProperty"])


# ---------------- runtime pipeline (spec 13.4) ----------------


def _iso(value: str, parser) -> bool:
    try:
        parser(value)
        return True
    except ValueError:
        return False


def _type_ok(kind: str, value) -> bool:
    if kind == "string":
        return isinstance(value, str)
    if kind == "uuid":
        return isinstance(value, str) and bool(_UUID.match(value))
    if kind in ("int32", "int64"):
        bound = 2**31 if kind == "int32" else 2**63
        return (
            isinstance(value, int)
            and not isinstance(value, bool)
            and -bound <= value < bound
        )
    if kind in ("decimal", "float32", "float64"):
        return isinstance(value, (int, float)) and not isinstance(value, bool)
    if kind == "boolean":
        return isinstance(value, bool)
    if kind == "date":
        return isinstance(value, date) or (
            isinstance(value, str) and _iso(value, date.fromisoformat)
        )
    if kind == "time":
        return isinstance(value, str) and _iso(value, time.fromisoformat)
    if kind == "datetime":
        return isinstance(value, datetime) or (
            isinstance(value, str) and _iso(value, datetime.fromisoformat)
        )
    if kind == "vector":
        return isinstance(value, list) and all(
            isinstance(x, (int, float)) and not isinstance(x, bool) for x in value
        )
    if kind == "binary":
        return isinstance(value, (bytes, str))
    if kind == "object":
        return isinstance(value, dict)
    if kind == "array":
        return isinstance(value, list)
    return False


def _transform(value, transform: dict):
    if not isinstance(value, str):
        return value
    if transform.get("trim"):
        value = value.strip()
    if transform.get("normalize"):
        value = unicodedata.normalize(transform["normalize"], value)
    if transform.get("case") == "upper":
        value = value.upper()
    elif transform.get("case") == "lower":
        value = value.lower()
    if transform.get("enumMap"):
        value = transform["enumMap"].get(value, value)
    return value


def _rule_errors(value, rules: dict) -> list[str]:
    errors = []
    if isinstance(value, str):
        if "pattern" in rules:
            if len(value) > MAX_REGEX_INPUT or not re.fullmatch(
                rules["pattern"], value
            ):
                errors.append("PROPERTY_PATTERN_MISMATCH")
        if "minLength" in rules and len(value) < rules["minLength"]:
            errors.append("PROPERTY_MIN_LENGTH")
        if "maxLength" in rules and len(value) > rules["maxLength"]:
            errors.append("PROPERTY_MAX_LENGTH")
    if isinstance(value, (int, float)) and not isinstance(value, bool):
        if "minimum" in rules and value < rules["minimum"]:
            errors.append("PROPERTY_MINIMUM")
        if "maximum" in rules and value > rules["maximum"]:
            errors.append("PROPERTY_MAXIMUM")
    if "enum" in rules and value not in rules["enum"]:
        errors.append("PROPERTY_ENUM_INVALID")
    return errors


def map_record(
    mappings: list[dict], record: dict, mode: str = "strict"
) -> tuple[dict, list[dict]]:
    """Maps one logical record to physical targets. Returns (output, violations).

    Each violation is {code, property, mandatory}. Mandatory violations (model constraints, required/null, type,
    transform failures) are reported in every mode; integration-only validation is skipped in `off` and reported but
    not blocking in `observe`. A caller must reject the operation when any violation is blocking (see `blocking`).
    """
    if mode not in ("strict", "observe", "off"):
        raise ValueError(f"unknown validation mode {mode!r}")
    output, violations = {}, []

    def violate(code, prop, mandatory):
        violations.append({"code": code, "property": prop, "mandatory": mandatory})

    for mapping in mappings:
        prop = mapping["sourceProperty"]
        present = prop in record
        value = record.get(prop)
        if not present and "default" in mapping:
            value, present = mapping["default"], True
        if not present:
            if mapping["required"]:
                violate("PROPERTY_REQUIRED", prop, True)
            continue
        if value is None:
            if not mapping["nullable"]:
                violate("PROPERTY_NULL_NOT_ALLOWED", prop, True)
                continue
            output[mapping["target"]["name"]] = None
            continue
        if not _type_ok(mapping["type"], value):
            violate("PROPERTY_TYPE_MISMATCH", prop, True)
            continue
        try:
            value = _transform(value, mapping["transform"])
        except (ValueError, TypeError):
            violate("PROPERTY_TRANSFORM_FAILED", prop, True)
            continue
        for code in _rule_errors(value, mapping["modelValidation"]):
            violate(code, prop, True)
        if mode != "off":
            for code in _rule_errors(value, mapping["integrationValidation"]):
                violate(code, prop, False)
        output[mapping["target"]["name"]] = value
    for prop in sorted(set(record) - {m["sourceProperty"] for m in mappings}):
        violate("PROPERTY_MAPPING_MISSING", prop, False)
    return output, violations


def blocking(violations: list[dict], mode: str) -> list[dict]:
    """Violations that must stop the provider operation in this mode."""
    return [v for v in violations if v["mandatory"] or mode == "strict"]
