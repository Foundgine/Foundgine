"""JSON Schema Draft 2020-12 validation.

Uses the `jsonschema` package when it is installed (tools/yaml-pipeline/requirements.txt pins it). Otherwise falls back
to a small built-in validator that implements exactly the keywords the platform schemas use, so the compiler and its
tests run in offline build containers. A test checks the platform schemas use no keyword outside SUPPORTED_KEYWORDS.
"""

from __future__ import annotations

import re
from urllib.parse import urljoin, urldefrag

SUPPORTED_KEYWORDS = {
    "$schema",
    "$id",
    "$ref",
    "$defs",
    "title",
    "description",
    "type",
    "properties",
    "additionalProperties",
    "required",
    "enum",
    "const",
    "pattern",
    "minLength",
    "maxLength",
    "minimum",
    "maximum",
    "items",
    "minItems",
    "maxItems",
    "uniqueItems",
    "oneOf",
    "anyOf",
    "allOf",
    "propertyNames",
    "minProperties",
    "maxProperties",
}

try:  # pragma: no cover - depends on the environment
    from jsonschema import Draft202012Validator
    from referencing import Registry, Resource

    HAVE_JSONSCHEMA = True
except ImportError:  # pragma: no cover
    HAVE_JSONSCHEMA = False


def keywords_used(schema, found=None) -> set[str]:
    found = set() if found is None else found
    if isinstance(schema, dict):
        for key, value in schema.items():
            found.add(key)
            if key in ("properties", "$defs"):
                for sub in value.values():
                    keywords_used(sub, found)
            elif key in ("enum", "const", "required"):
                continue
            else:
                keywords_used(value, found)
    elif isinstance(schema, list):
        for item in schema:
            keywords_used(item, found)
    return found


_TYPES = {
    "object": lambda v: isinstance(v, dict),
    "array": lambda v: isinstance(v, list),
    "string": lambda v: isinstance(v, str),
    "boolean": lambda v: isinstance(v, bool),
    "integer": lambda v: isinstance(v, int) and not isinstance(v, bool),
    "number": lambda v: isinstance(v, (int, float)) and not isinstance(v, bool),
    "null": lambda v: v is None,
}


def _equal_json(a, b) -> bool:
    if isinstance(a, bool) or isinstance(b, bool):
        return type(a) is type(b) and a == b
    return a == b


class _LiteValidator:
    def __init__(self, schema: dict, store: dict[str, dict]):
        self.schema, self.store = schema, store

    def _resolve(self, base: str, ref: str):
        url, fragment = urldefrag(urljoin(base, ref))
        node = self.store[url]
        for part in [p for p in fragment.split("/") if p]:
            node = node[part.replace("~1", "/").replace("~0", "~")]
        return url, node

    def errors(self, instance):
        out: list[tuple[str, str]] = []
        self._check(self.schema, self.schema["$id"], instance, "", out)
        return out

    def _check(self, schema, base, value, path, out):
        if schema is True or schema == {}:
            return
        if schema is False:
            out.append((path, "not allowed"))
            return
        if "$ref" in schema:
            new_base, target = self._resolve(base, schema["$ref"])
            self._check(target, new_base, value, path, out)
        if "type" in schema:
            types = (
                schema["type"] if isinstance(schema["type"], list) else [schema["type"]]
            )
            if not any(_TYPES[t](value) for t in types):
                out.append((path, f"{value!r} is not of type {types}"))
                return
        if "const" in schema and not _equal_json(value, schema["const"]):
            out.append((path, f"{value!r} was expected to be {schema['const']!r}"))
        if "enum" in schema and not any(_equal_json(value, e) for e in schema["enum"]):
            out.append((path, f"{value!r} is not one of {schema['enum']}"))
        if isinstance(value, str):
            if "minLength" in schema and len(value) < schema["minLength"]:
                out.append((path, f"{value!r} is too short"))
            if "maxLength" in schema and len(value) > schema["maxLength"]:
                out.append((path, f"{value!r} is too long"))
            if "pattern" in schema and not re.search(schema["pattern"], value):
                out.append((path, f"{value!r} does not match {schema['pattern']!r}"))
        if _TYPES["number"](value):
            if "minimum" in schema and value < schema["minimum"]:
                out.append(
                    (path, f"{value!r} is less than the minimum of {schema['minimum']}")
                )
            if "maximum" in schema and value > schema["maximum"]:
                out.append(
                    (
                        path,
                        f"{value!r} is greater than the maximum of {schema['maximum']}",
                    )
                )
        if isinstance(value, list):
            if "minItems" in schema and len(value) < schema["minItems"]:
                out.append(
                    (
                        path,
                        "should be non-empty"
                        if schema["minItems"] == 1
                        else "too few items",
                    )
                )
            if "maxItems" in schema and len(value) > schema["maxItems"]:
                out.append((path, "too many items"))
            if schema.get("uniqueItems"):
                seen = []
                for item in value:
                    if any(_equal_json(item, s) for s in seen):
                        out.append((path, "has non-unique elements"))
                        break
                    seen.append(item)
            if "items" in schema:
                for index, item in enumerate(value):
                    self._check(schema["items"], base, item, f"{path}/{index}", out)
        if isinstance(value, dict):
            for key in schema.get("required", []):
                if key not in value:
                    out.append((path, f"{key!r} is a required property"))
            if "minProperties" in schema and len(value) < schema["minProperties"]:
                out.append((path, "too few properties"))
            if "maxProperties" in schema and len(value) > schema["maxProperties"]:
                out.append((path, "too many properties"))
            props = schema.get("properties", {})
            for key, item in value.items():
                if "propertyNames" in schema:
                    self._check(
                        schema["propertyNames"], base, key, f"{path}/{key}", out
                    )
                if key in props:
                    self._check(props[key], base, item, f"{path}/{key}", out)
                elif "additionalProperties" in schema:
                    extra = schema["additionalProperties"]
                    if extra is False:
                        out.append(
                            (
                                path,
                                f"Additional properties are not allowed ({key!r} was unexpected)",
                            )
                        )
                    else:
                        self._check(extra, base, item, f"{path}/{key}", out)
        for sub in schema.get("allOf", []):
            self._check(sub, base, value, path, out)
        if "anyOf" in schema:
            if not any(not self._sub(s, base, value, path) for s in schema["anyOf"]):
                out.append((path, "is not valid under any of the given schemas"))
        if "oneOf" in schema:
            results = [self._sub(s, base, value, path) for s in schema["oneOf"]]
            matches = sum(1 for r in results if not r)
            if matches != 1:
                if matches == 0:
                    # report the closest branch so messages stay useful
                    out.extend(min(results, key=len))
                else:
                    out.append(
                        (path, "is valid under more than one of the given schemas")
                    )

    def _sub(self, schema, base, value, path):
        errors: list[tuple[str, str]] = []
        self._check(schema, base, value, path, errors)
        return errors


class SchemaValidators:
    """Validators for every schema in a store, keyed by $id."""

    def __init__(self, schemas: dict[str, dict]):
        self.schemas = schemas
        if HAVE_JSONSCHEMA:
            registry = Registry().with_resources(
                (sid, Resource.from_contents(schema)) for sid, schema in schemas.items()
            )
            self._validators = {
                sid: Draft202012Validator(schema, registry=registry)
                for sid, schema in schemas.items()
            }
        else:
            self._validators = {
                sid: _LiteValidator(schema, schemas) for sid, schema in schemas.items()
            }

    def errors(self, schema_id: str, instance) -> list[tuple[str, str]]:
        validator = self._validators[schema_id]
        if HAVE_JSONSCHEMA:
            found = []
            for error in validator.iter_errors(instance):
                found.append(
                    (
                        "/" + "/".join(str(p) for p in error.absolute_path)
                        if error.absolute_path
                        else "",
                        error.message,
                    )
                )
            return sorted(found)
        return sorted(set(validator.errors(instance)))
