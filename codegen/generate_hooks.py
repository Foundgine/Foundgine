#!/usr/bin/env python3
"""Generate the intent handler, business hooks, wiring and scenario tests of any sample that declares `hooks`.

The hooks are generated from the sample's rules file. Everything about the application comes from
its codegen.yaml and definitions; nothing here or in templates/hooks/ names one.
"""

from __future__ import annotations

import argparse
import json
import pathlib
import re
import sys

import yaml

from foundgine_codegen import discovery

ROOT = pathlib.Path(__file__).resolve().parents[1]
TEMPLATES = ROOT / "codegen" / "templates" / "hooks"
SOURCE_TEMPLATES = ("IntentHandler", "EntityHooks", "IntentDoor", "BusinessHooks")
TEST_TEMPLATES = ("ScenarioTests",)
SETTINGS = (
    "definition",
    "rules",
    "namespace",
    "modelNamespace",
    "modelClass",
    "catalogClass",
    "hooksClass",
    "output",
    "testsOutput",
)
ROW_FILTER = re.compile(r"actor\.(\w+)\s*==\s*row\.(\w+)")


def tenant(auth: dict) -> tuple[str, str]:
    """(row field, claim name) of the one tenant rule every read permission must share."""
    rules = set()
    for role in auth["roles"].values():
        for entity, rule in (role.get("read") or {}).items():
            match = ROW_FILTER.fullmatch((rule or {}).get("rowFilter", ""))
            if not match:
                raise SystemExit(
                    f"read rule of {entity}: expected rowFilter `actor.X == row.Y`"
                )
            rules.add(match.groups())
    if len(rules) != 1:
        raise SystemExit(
            f"every read rule must be the same tenant rule, found: {sorted(rules)}"
        )
    actor_member, row_member = rules.pop()
    return row_member, auth["actor"]["claims"][actor_member]


CHECKS = ("forbid", "present", "only", "equals", "greaterThan", "where", "parent")
VERBS = {"create": "Create", "update": "Update", "delete": "Delete"}
CODE = re.compile(r"[a-z][a-z0-9_]*")
LITERALS = {"int32": int, "string": str}


class UniqueKeys(yaml.SafeLoader):
    """YAML keeps only the last of two equal keys, which would silently drop a rule."""

    def construct_mapping(self, node, deep=False):
        keys = [key.value for key, _ in node.value]
        repeated = sorted({k for k in keys if keys.count(k) > 1})
        if repeated:
            raise SystemExit(
                f"rules file, line {node.start_mark.line + 1}: repeated keys {repeated}"
            )
        return super().construct_mapping(node, deep)


def business_rules(data: dict, writable: set[str], source: dict) -> str:
    """One C# hook per entity that has rules. Anything unclear stops generation: a rule must never be skipped."""
    models = {m["name"]: m for m in data["models"]}
    fields = {
        name: {p["name"]: p["type"] for p in m["properties"]}
        for name, m in models.items()
    }
    if source.get("schemaVersion") != 1 or set(source) != {"schemaVersion", "rules"}:
        raise SystemExit("rules file: expected exactly `schemaVersion: 1` and `rules`")
    blocks: dict[str, list[tuple[str, str]]] = {}
    asynchronous: set[str] = set()

    for number, rule in enumerate(source["rules"], 1):

        def fail(problem: str):
            raise SystemExit(f"rule {number}: {problem}")

        checks = [key for key in CHECKS if key in rule]
        unknown = set(rule) - {"entity", "when", "code", "message", *CHECKS}
        if unknown or len(checks) != 1:
            fail(
                f"needs exactly one of {', '.join(CHECKS)}; unknown keys: {sorted(unknown)}"
            )
        entity, when, code, message = (
            rule.get(k) for k in ("entity", "when", "code", "message")
        )
        if entity not in writable:
            fail(f"`{entity}` is not an entity some role may change")
        if not when or not isinstance(when, list) or not set(when) <= set(VERBS):
            fail(f"`when` must list some of {', '.join(VERBS)}")
        if (
            not isinstance(code, str)
            or not CODE.fullmatch(code)
            or not isinstance(message, str)
            or not message
        ):
            fail("needs a snake_case `code` and a `message`")

        def known(name: str, of: str = entity) -> str:
            if name not in fields[of]:
                fail(f"`{of}` has no field `{name}`")
            return json.dumps(name)

        def literal(name: str, value, of: str = entity) -> str:
            known(name, of)
            expected = LITERALS.get(fields[of][name])
            if expected is None or type(value) is not expected:
                fail(f"`{of}.{name}` cannot be compared with {value!r}")
            return json.dumps(value)

        check, argument = checks[0], rule[checks[0]]
        if not argument:
            fail(f"`{check}` is empty")
        if check == "forbid":
            condition = " || ".join(
                f"change.Set.ContainsKey({known(f)})" for f in argument
            )
        elif check == "present":
            condition = " || ".join(
                f"!change.Set.ContainsKey({known(f)})" for f in argument
            )
        elif check == "only":
            condition = f"change.Set.Keys.Any(k => k is not ({' or '.join(known(f) for f in argument)}))"
        elif check == "equals":
            condition = " || ".join(
                f"!Equals(change.Set.GetValueOrDefault({known(f)}), {literal(f, v)})"
                for f, v in argument.items()
            )
        elif check == "greaterThan":
            parts = []
            for index, (f, limit) in enumerate(argument.items()):
                if (
                    fields[entity].get(f) not in ("int32", "decimal")
                    or type(limit) is not int
                ):
                    fail("`greaterThan` needs a numeric field and a whole-number limit")
                variable = f"v{number}_{index}"
                parts.append(
                    f"(change.Set.TryGetValue({known(f)}, out var {variable}) && "
                    f"!(Convert.ToDecimal({variable}) > {limit}m))"
                )
            condition = " || ".join(parts)
        elif check == "where":
            if "create" in when:
                fail("`where` does not apply to create")
            parts = [f"change.Where.Count != {len(argument)}"]
            for f, value in argument.items():
                parts.append(
                    f"!change.Where.ContainsKey({known(f)})"
                    if value == "*"
                    else f"!Equals(change.Where.GetValueOrDefault({known(f)}), {literal(f, value)})"
                )
            condition = " || ".join(parts)
        else:  # parent
            if set(argument) != {"via", "has"} or len(argument["has"]) != 1:
                fail("`parent` needs `via` and `has` with one field")
            via = argument["via"]
            target = next(
                (
                    r["target"]
                    for r in models[entity]["semantic"].get("relationships", [])
                    if r["cardinality"] == "one" and r["sourceProperty"] == via
                ),
                None,
            )
            if target is None:
                fail(f"`{entity}.{via}` does not point at another entity")
            ((field, value),) = argument["has"].items()
            expected = literal(field, value, target)
            arguments = ", ".join(
                [
                    json.dumps(entity),
                    json.dumps(via),
                    json.dumps(target),
                    json.dumps(field),
                    expected,
                ]
            )
            condition = f"!await ParentHasAsync(change, {arguments}, ct)"
            asynchronous.add(entity)

        if set(when) != set(VERBS):
            kinds = " or ".join(f"SemanticMutationKind.{VERBS[v]}" for v in when)
            condition = f"change.Kind is {kinds} && ({condition})"
        blocks.setdefault(entity, []).append(
            (condition, f"Refuse({json.dumps(code)}, {json.dumps(message)})")
        )

    methods = []
    for entity, rules in blocks.items():
        is_async = entity in asynchronous
        body = []
        for condition, refusal in rules:
            result = (
                refusal
                if is_async
                else f"Task.FromResult<FoundgineIntentResult?>({refusal})"
            )
            body.append(f"        if ({condition})\n            return {result};\n")
        methods.append(
            f"    protected override {'async ' if is_async else ''}Task<FoundgineIntentResult?> {entity}Async("
            f"Change change, CancellationToken ct)\n    {{\n"
            + "".join(body)
            + f"        return {'null' if is_async else 'Allow()'};\n    }}\n"
        )
    return "\n".join(methods)


def outputs(sample: discovery.Sample) -> dict[pathlib.Path, str]:
    settings = sample.hooks or {}
    missing = [key for key in SETTINGS if not settings.get(key)]
    if missing:
        raise SystemExit(f"{sample.name}: `hooks` needs {', '.join(missing)}")
    data = yaml.safe_load(
        (sample.definitions / settings["definition"]).read_text(encoding="utf-8")
    )
    auth = data["authorization"]
    written = {
        entity
        for role in auth["roles"].values()
        for verb in ("create", "update", "delete")
        for entity in role.get(verb, [])
    }
    entities = [m["name"] for m in data["models"] if m["name"] in written]  # YAML order
    field, claim = tenant(auth)
    rules = yaml.load(
        (sample.definitions / settings["rules"]).read_text(encoding="utf-8"),
        Loader=UniqueKeys,
    )
    values = {
        "RULES": business_rules(data, written, rules),
        "NAMESPACE": settings["namespace"],
        "MODEL_NAMESPACE": settings["modelNamespace"],
        "MODEL_CLASS": settings["modelClass"],
        "CATALOG_CLASS": settings["catalogClass"],
        "HOOKS_CLASS": settings["hooksClass"],
        "TENANT": field,
        "TENANT_CLAIM": claim,
        "CASES": "\n".join(
            f'                "{e}" => {e}Async(change, cancellationToken),'
            for e in entities
        ),
        "HOOKS": "".join(
            f"    protected virtual Task<FoundgineIntentResult?> {e}Async(Change change, "
            f"CancellationToken ct) => Allow();\n\n"
            for e in entities
        ),
    }
    result = {}
    for key, names in (("output", SOURCE_TEMPLATES), ("testsOutput", TEST_TEMPLATES)):
        for name in names:
            text = (TEMPLATES / f"{name}.cs.tmpl").read_text(encoding="utf-8")
            for placeholder, value in values.items():
                text = text.replace(f"@@{placeholder}@@", value)
            result[ROOT / settings[key] / f"{name}.g.cs"] = text
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--sample", required=True, help="folder name under codegen/input"
    )
    parser.add_argument(
        "--check",
        action="store_true",
        help="fail if the committed files are out of date",
    )
    args = parser.parse_args()
    try:
        sample = discovery.locate(args.sample)
    except discovery.DiscoveryError as error:
        raise SystemExit(str(error)) from error
    stale = []
    for path, text in outputs(sample).items():
        if not args.check:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8", newline="\n")
        elif not path.is_file() or path.read_text(encoding="utf-8") != text:
            stale.append(path.relative_to(ROOT).as_posix())
    if stale:
        print(
            "Out of date, run python codegen/generate.py:\n  " + "\n  ".join(stale),
            file=sys.stderr,
        )
    return 1 if stale else 0


if __name__ == "__main__":
    sys.exit(main())
