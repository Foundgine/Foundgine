"""`targets:` of a contract sample's codegen.yaml: the C# classes an application really uses, built from its models.

Entities/ holds flat immutable records. A target shapes the same models for one consumer (navigations, a `Row`
suffix, renames, owned value objects) so no project has to hand-write them again. Written to
codegen/output/<n>/targets/<id>/ and linked by the consuming .csproj.

    targets:
    - id: rows                     folder under targets/
      namespace: Shop.Data
      models: [Customer, Order]    optional, default every model
      suffix: Row                  optional
      accessors: set               set (default) | init
      collections: list            list (default) | readonly
      references: nullable         nullable (default) | required (non-null, initialised with null!)
      partial: false               true when the application adds members in its own partial class
      rename: {Product: {Title: Name}}          scalar or navigation -> property name in this target
      exclude: {OrderLine: [order]}             scalars or navigations to leave out
      owned: {Customer: {Address: {Street: AddressStreet, City: AddressCity}}}
                                                scalars grouped into a generated `record Address(Street, City)`
      from: full-models.yaml     root file, relative to the definitions folder, to read the models from (default: the
                                 sample's own roots). Lets a target use a fuller model set than the contract it ships with
      style: class               class (default) | record: scalars become positional parameters, the rest init members
      types: {"*": {SupplierId: SupplierId}, Shipment: {Status: ShipmentStatus}}
                                 C# type of a member, verbatim; "*" applies to every model. Keys are YAML names.
                                 An overridden member gets no automatic initialiser (see `defaults`)
      defaults: {ProductComponent: {Revision: '"1"'}}   initialiser or parameter default, verbatim C#
      members: {Transaction: {AccountKey: "Guid?"}}     members the models do not have, appended last
      java_namespace: com.example.domain       optional Java package; emits Java records from the same model set
      java_class: DomainModels                 optional Java holder name (default DomainModels)

The types named by `types` and `members` (ids, enums) stay hand-written in the consuming project.
Java target records contain YAML scalar properties; host-owned identifiers, enums and workflow types remain handwritten.
"""

from __future__ import annotations

import re

from . import contracts_gen as gen

KEYS = {
    "id",
    "namespace",
    "models",
    "suffix",
    "accessors",
    "collections",
    "references",
    "partial",
    "rename",
    "exclude",
    "owned",
    "style",
    "types",
    "defaults",
    "members",
    "from",
    "java_namespace",
    "java_class",
}
CHOICES = {
    "accessors": ("set", "init"),
    "collections": ("list", "readonly"),
    "references": ("nullable", "required"),
    "style": ("class", "record"),
}
VALUE_DEFAULTS = {
    "string": ' = "";',
    "binary": " = [];",
    "object": " = null!;",
    "array": " = [];",
    "vector": " = [];",
}


def _fail(where: str, message: str):
    raise gen.GenerationError(f"targets {where}: {message}")


def render(targets, contracts, load_root=None) -> dict[str, str]:
    own = {c.spec["name"]: c.spec for c in contracts if c.kind == "Model"}
    loaded: dict[str, dict] = {}
    out: dict[str, str] = {}
    seen: set[str] = set()
    for t in targets:
        if not isinstance(t, dict):
            _fail("?", "every target is a mapping")
        tid = str(t.get("id") or "")
        if not re.fullmatch(r"[a-z0-9][a-z0-9-]*", tid) or tid in seen:
            _fail(
                tid or "?",
                "`id` is required, unique, lowercase letters, digits and hyphens",
            )
        seen.add(tid)
        if set(t) - KEYS:
            _fail(tid, f"unknown key(s) {sorted(set(t) - KEYS)}")
        if not re.fullmatch(
            r"[A-Za-z_]\w*(\.[A-Za-z_]\w*)*", str(t.get("namespace") or "")
        ):
            _fail(tid, "`namespace` is required")
        for key, allowed in CHOICES.items():
            if t.get(key, allowed[0]) not in allowed:
                _fail(tid, f"`{key}` must be one of {allowed}")
        if t.get("from"):
            if load_root is None:
                _fail(tid, "`from` needs the definitions folder of a contract sample")
            if t["from"] not in loaded:
                loaded[t["from"]] = load_root(str(t["from"]))
            models = loaded[t["from"]]
        else:
            models = own
        chosen = t.get("models") or sorted(models)
        for name in [
            *chosen,
            *(t.get("rename") or {}),
            *(t.get("exclude") or {}),
            *(t.get("owned") or {}),
            *(t.get("defaults") or {}),
            *(t.get("members") or {}),
            *(k for k in t.get("types") or {} if k != "*"),
        ]:
            if name not in models:
                _fail(tid, f"unknown model `{name}`")
        owned_types: dict[str, str] = {}
        for name in chosen:
            type_name, text = _class(t, tid, name, models, chosen, owned_types)
            out[f"targets/{tid}/{type_name}.g.cs"] = _file(t["namespace"], text)
        if t.get("java_namespace"):
            java_class = str(t.get("java_class") or "DomainModels")
            if not re.fullmatch(r"[A-Za-z_]\w*", java_class):
                _fail(tid, "`java_class` must be a Java identifier")
            out[f"java/{t['java_namespace'].replace('.', '/')}/{java_class}.java"] = (
                _java_models(t, chosen, models, java_class)
            )
        for owned, declaration in owned_types.items():
            out[f"targets/{tid}/{owned}.g.cs"] = _file(t["namespace"], [declaration])
    return out


def _java_models(t, chosen, models, class_name: str) -> str:
    lines = [
        gen.HEADER,
        f"package {t['java_namespace']};",
        "",
        "import java.math.BigDecimal;",
        "import java.time.LocalDate;",
        "import java.time.LocalTime;",
        "import java.time.OffsetDateTime;",
        "import java.util.UUID;",
        "",
        "/** Generated from the shared Supply Chain YAML contract. Do not edit. */",
        f"public final class {class_name} {{",
        f"    private {class_name}() {{}}",
        "",
    ]
    for name in chosen:
        spec = models[name]
        fields = []
        for field in spec.get("properties") or ():
            java_type = gen.SCALARS[field["type"]][1]
            member = gen.java_member(field["name"])
            fields.append(f"{java_type} {member}")
        lines.append(f"    public record {name}({', '.join(fields)}) {{}}")
    lines += ["}", ""]
    return "\n".join(lines)


def _file(namespace: str, body: list[str]) -> str:
    return "\n".join(
        [
            gen.HEADER,
            "#nullable enable",
            "using System;",
            "using System.Collections.Generic;",
            "",
            f"namespace {namespace};",
            "",
            *body,
            "",
        ]
    )


def _class(t, tid, name, models, chosen, owned_types):
    spec, suffix = models[name], str(t.get("suffix") or "")
    rename = (t.get("rename") or {}).get(name) or {}
    exclude = set((t.get("exclude") or {}).get(name) or ())
    owned = (t.get("owned") or {}).get(name) or {}
    scalars = {f["name"]: f for f in spec["properties"]}
    relations = {r["name"]: r for r in spec.get("relationships") or ()}
    grouped = {
        source: owner for owner, members in owned.items() for source in members.values()
    }
    types = {
        **((t.get("types") or {}).get("*") or {}),
        **((t.get("types") or {}).get(name) or {}),
    }
    own_types = (t.get("types") or {}).get(name) or {}
    defaults = (t.get("defaults") or {}).get(name) or {}
    record = t.get("style", "class") == "record"
    for member in [*rename, *exclude, *grouped, *own_types, *defaults]:
        if member not in scalars and member not in relations:
            _fail(tid, f"`{name}` has no property or relationship `{member}`")
    accessor = "{ get; %s; }" % t.get("accessors", "set")
    lines, parameters, emitted, used = [], [], set(), []

    def add(key: str, type_text: str, member: str, default: str, scalar: bool = False):
        used.append(member)
        if key in types:
            type_text, default = str(types[key]), ""
        if key in defaults:
            default = f" = {defaults[key]}" + ("" if record and scalar else ";")
        if record and scalar:
            parameters.append(f"    {type_text} {member}{default}")
        else:
            lines.append(f"    public {type_text} {member} {accessor}{default}")

    for key, field in scalars.items():
        if key in exclude:
            continue
        owner = grouped.get(key)
        if owner is None:
            optional = gen.is_optional(field)
            default = (
                "" if optional or record else VALUE_DEFAULTS.get(field["type"], "")
            )
            add(
                key,
                gen.SCALARS[field["type"]][0] + ("?" if optional else ""),
                gen.cs_member(name + suffix, rename.get(key, key)),
                default,
                scalar=True,
            )
        elif owner not in emitted:
            emitted.add(owner)
            members = owned[owner]
            parts = ", ".join(
                f"{gen.SCALARS[scalars[s]['type']][0]} {m}" for m, s in members.items()
            )
            declaration = f"public sealed record {owner}({parts});"
            if owned_types.setdefault(owner, declaration) != declaration:
                _fail(tid, f"owned type `{owner}` has two different shapes")
            values = ", ".join(
                '""' if scalars[s]["type"] == "string" else "default!"
                for s in members.values()
            )
            add(owner, owner, owner, f" = new({values});")
    for key, relation in relations.items():
        if key in exclude:
            continue
        target = relation["target"].split("@")[0]
        if target not in chosen:
            _fail(
                tid,
                f"`{name}.{key}` points at `{target}`, which this target does not generate; exclude it",
            )
        member = rename.get(key, gen.pascal(key))
        if relation["cardinality"] == "many":
            if t.get("collections", "list") == "list":
                add(key, f"List<{target}{suffix}>", member, " = [];")
            else:
                add(
                    key,
                    f"IReadOnlyList<{target}{suffix}>",
                    member,
                    f" = new List<{target}{suffix}>();",
                )
        elif t.get("references", "nullable") == "nullable":
            add(key, f"{target}{suffix}?", member, "")
        else:
            add(key, f"{target}{suffix}", member, " = null!;")
    for member, type_text in ((t.get("members") or {}).get(name) or {}).items():
        add(None, str(type_text), member, "")
    if len(set(used)) != len(used):
        _fail(tid, f"`{name}` ends up with two members of the same name")
    modifier = "partial class" if t.get("partial") else "sealed class"
    if not record:
        return name + suffix, [f"public {modifier} {name}{suffix}", "{", *lines, "}"]
    head = (
        f"public {modifier.replace('class', 'record')} {name}{suffix}(\n"
        + ",\n".join(parameters)
        + ")"
    )
    return name + suffix, [head, "{", *lines, "}"] if lines else [head + ";"]
