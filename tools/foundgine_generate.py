#!/usr/bin/env python3
"""Reference implementation of scaffolder menu option 2 (generate projects from the YAML).

Reads the language choice from foundgine.yaml (never asks again) and creates or updates the .NET projects.
Java projects arrive in checkpoint 4; choosing java or both reports that and generates only what exists.

File kinds
  generated  under a Generated/ folder: rewritten when the template or YAML changes, hash-locked in foundgine.lock.
             A generated file the user edited is reported and left alone unless --force.
  once       everything else (csproj, Program.cs, policy, ApiTests.cs): written only when missing, never touched again.
"""

import argparse, hashlib, json, pathlib, re, shutil, sys, tempfile
import yaml

try:
    from .foundgine_init import pascal  # noqa: F401  (shared naming rules)
except ImportError:  # run as a script from tools/
    from foundgine_init import pascal  # noqa: F401

_HERE = pathlib.Path(__file__).resolve().parent
PROJECTS = (
    _HERE / "templates"
    if (_HERE / "templates").is_dir()
    else _HERE.parent / "templates"
) / "projects"
LOCK = "foundgine.lock"
SUPPORTED = {"csharp": "dotnet"}


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def read_workspace(root: pathlib.Path):
    f = root / "foundgine.yaml"
    if not f.is_file():
        raise SystemExit(f"error: {f} not found; run option 1 (init) first")
    cfg = yaml.safe_load(f.read_text(encoding="utf-8"))
    langs = cfg.get("languages") or []
    if not langs or any(l not in ("csharp", "java") for l in langs):
        raise SystemExit("error: foundgine.yaml needs languages: [csharp and/or java]")
    return cfg, langs


def counts(root: pathlib.Path):
    defs = root / "definitions"
    top = yaml.safe_load((defs / "foundgine.root.yaml").read_text(encoding="utf-8"))
    models = integrations = relationships = 0
    for inc in top["include"]:
        part = yaml.safe_load((defs / inc).read_text(encoding="utf-8"))
        for m in part.get("models", []):
            models += 1
            relationships += len((m.get("semantic") or {}).get("relationships", []))
        integrations += sum(
            1 for i in part.get("integrations", []) if i.get("kind") == "db"
        )
    return {
        "EntityCount": str(models),
        "RelationshipCount": str(relationships),
        "DbSourceCount": str(integrations),
    }


def render_all(root, cfg, langs):
    """Returns {relative path: (bytes, kind)} for every file the chosen languages need."""
    ws = cfg["workspace"]
    toks = {
        "Name": ws["name"],
        "Namespace": ws["namespace"],
        "FoundgineVersion": ws["foundgineVersion"],
        **counts(root),
    }
    out = {}
    for lang in langs:
        folder = SUPPORTED.get(lang)
        if folder is None:
            continue
        for src in sorted((PROJECTS / folder).rglob("*")):
            if not src.is_file():
                continue
            rel = src.relative_to(PROJECTS)
            text = src.read_text(encoding="utf-8")
            for k, v in toks.items():
                text = text.replace("{{" + k + "}}", v)
            left = re.findall(r"\{\{\w+\}\}", text)
            if left:
                raise SystemExit(f"error: unresolved token {left[0]} in {rel}")
            target = pathlib.PurePosixPath(
                str(rel)
                .replace("\\", "/")
                .replace("__Name__", ws["name"])
                .removesuffix(".tmpl")
            )
            kind = "generated" if "Generated" in target.parts else "once"
            out[str(target)] = (text.replace("\r\n", "\n").encode("utf-8"), kind)
    return out


def main(argv=None):
    p = argparse.ArgumentParser(prog="foundgine generate")
    p.add_argument("--path")
    p.add_argument("--yes", action="store_true")
    p.add_argument("--force", action="store_true")
    p.add_argument("--dry-run", action="store_true")
    a = p.parse_args(argv)
    root = pathlib.Path(
        a.path or (".") if a.yes else a.path or (input("Path [.]: ").strip() or ".")
    ).resolve()
    cfg, langs = read_workspace(root)
    for l in langs:
        if l not in SUPPORTED:
            print(
                f"note: {l} project generation is not implemented yet (checkpoint 4); skipped."
            )
    rendered = render_all(root, cfg, langs)
    lock_path = root / LOCK
    lock = json.loads(lock_path.read_text()) if lock_path.is_file() else {"files": {}}
    plan, edited = [], []
    for rel, (data, kind) in sorted(rendered.items()):
        dest = root / rel
        if not dest.exists():
            plan.append(("create", rel, data, kind))
            continue
        if kind == "once":
            plan.append(("keep", rel, data, kind))
            continue
        current = sha(dest.read_bytes())
        if current == sha(data):
            plan.append(("unchanged", rel, data, kind))
        elif lock["files"].get(rel) == current or a.force:
            plan.append(("update", rel, data, kind))
        else:
            edited.append(rel)
            plan.append(("edited", rel, data, kind))
    verbs = {
        v: sum(1 for x in plan if x[0] == v)
        for v in ("create", "update", "unchanged", "keep", "edited")
    }
    if a.dry_run:
        for verb, rel, *_ in plan:
            if verb in ("create", "update", "edited"):
                print(f"  {verb:8} {rel}")
        print(f"dry run: {verbs}")
        return 1 if edited else 0
    # Stage first so a failure leaves nothing half-written, then move into place.
    with tempfile.TemporaryDirectory() as tmp:
        stage = pathlib.Path(tmp)
        for verb, rel, data, kind in plan:
            if verb in ("create", "update"):
                (stage / rel).parent.mkdir(parents=True, exist_ok=True)
                (stage / rel).write_bytes(data)
        for verb, rel, data, kind in plan:
            if verb in ("create", "update"):
                (root / rel).parent.mkdir(parents=True, exist_ok=True)
                shutil.move(str(stage / rel), str(root / rel))
    for verb, rel, data, kind in plan:
        if kind == "generated" and verb in ("create", "update", "unchanged"):
            lock["files"][rel] = sha(data)
    lock_path.write_text(
        json.dumps({"files": dict(sorted(lock["files"].items()))}, indent=2) + "\n",
        encoding="utf-8",
        newline="\n",
    )
    print(
        f"Generated: {verbs['create']} created, {verbs['update']} updated, {verbs['unchanged']} unchanged, {verbs['keep']} kept (yours)."
    )
    for rel in edited:
        print(
            f"EDITED   {rel}: you changed this generated file; left alone (use --force to overwrite)."
        )
    return 1 if edited else 0


if __name__ == "__main__":
    sys.exit(main())
