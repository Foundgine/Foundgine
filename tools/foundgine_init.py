#!/usr/bin/env python3
"""Reference implementation of scaffolder menu option 1 (create workspace: YAML scaffolding).

Behaviour is the contract for the .NET tool (`foundgine init`) and the Maven plugin (`foundgine:init`):
prompts for path and language (or takes --path/--lang/--name), renders templates/workspace/ with token
substitution into a temporary folder, validates it, and moves it into place only on success.
"""

import argparse, pathlib, re, shutil, sys, tempfile, zipfile

_HERE = pathlib.Path(__file__).resolve().parent
# templates/ sits beside this file inside the foundgine-codegen package, one level up in the repository
TEMPLATES = (
    _HERE / "templates"
    if (_HERE / "templates").is_dir()
    else _HERE.parent / "templates"
) / "workspace"
LANGS = {
    "1": "csharp",
    "2": "java",
    "3": "both",
    "csharp": "csharp",
    "java": "java",
    "both": "both",
}
FOUNDGINE_VERSION = "3.5.0"


def pascal(text):
    parts = re.findall(r"[A-Za-z0-9]+", text)
    out = "".join(p[:1].upper() + p[1:] for p in parts)
    return out if out and out[0].isalpha() else ""


def kebab(pascal_name):
    return re.sub(r"(?<!^)(?=[A-Z])", "-", pascal_name).lower()


def tokens(name, langs):
    chosen = ["csharp", "java"] if langs == "both" else [langs]
    return {
        "Name": name,
        "name": kebab(name),
        "Namespace": name,
        "FoundgineVersion": FOUNDGINE_VERSION,
        "LanguagesYaml": "\n".join(f"- {l}" for l in chosen),
    }


def render(dest, toks):
    for src in sorted(TEMPLATES.rglob("*")):
        if not src.is_file():
            continue
        target = dest / src.relative_to(TEMPLATES)
        target.parent.mkdir(parents=True, exist_ok=True)
        text = src.read_text(encoding="utf-8")
        for k, v in toks.items():
            text = text.replace("{{" + k + "}}", v)
        left = re.findall(r"\{\{\w+\}\}", text)
        if left:
            raise SystemExit(
                f"error: unresolved token {left[0]} in {src.relative_to(TEMPLATES)}"
            )
        target.write_text(text, encoding="utf-8", newline="\n")


def read_spec(source):
    """{relative path: bytes} of the app generator YAML: a folder or the downloaded .zip. Only foundgine.yaml and
    definitions/**.yaml are taken, and nothing may point outside the workspace."""
    source = pathlib.Path(source)
    if source.is_dir():
        entries = {
            f.relative_to(source).as_posix(): f.read_bytes()
            for f in source.rglob("*")
            if f.is_file()
        }
    elif zipfile.is_zipfile(source):
        with zipfile.ZipFile(source) as z:
            entries = {i.filename: z.read(i) for i in z.infolist() if not i.is_dir()}
    else:
        raise SystemExit(f"error: {source} is not a folder or a .zip")
    wanted = {}
    for rel, data in entries.items():
        if (
            "\\" in rel
            or ":" in rel
            or any(part in ("", ".", "..") for part in rel.split("/"))
        ):
            raise SystemExit(f"error: unsafe path in {source}: {rel}")
        if rel == "foundgine.yaml" or (
            rel.startswith("definitions/") and rel.endswith((".yaml", ".yml"))
        ):
            wanted[rel] = data
    if "definitions/foundgine.root.yaml" not in wanted:
        raise SystemExit(f"error: {source} has no definitions/foundgine.root.yaml")
    return wanted


def features_block(text):
    """The `features:` block of a foundgine.yaml as text: its header line and every following indented or blank line, or None.
    Text, not YAML, so the .NET tool (no YAML writer) can do exactly the same."""
    lines = text.replace("\r\n", "\n").split("\n")
    if "features:" not in lines:
        return None
    start = lines.index("features:")
    end = start + 1
    while end < len(lines) and (lines[end] == "" or lines[end][0] in " \t"):
        end += 1
    return "\n".join(lines[start:end]).rstrip("\n") + "\n"


def with_features(settings, block):
    """`settings` (a rendered foundgine.yaml) with its features block replaced by `block`."""
    old = features_block(settings)
    if old is None:
        return settings.rstrip("\n") + "\n" + block
    return settings.replace(old, block, 1)


def apply_spec(stage, spec):
    """Replaces the sample definitions of a rendered workspace with the ones of the app generator."""
    shutil.rmtree(stage / "definitions")
    for rel, data in spec.items():
        if rel.startswith("definitions/"):
            (stage / rel).parent.mkdir(parents=True, exist_ok=True)
            (stage / rel).write_bytes(data)
    block = (
        features_block(spec["foundgine.yaml"].decode("utf-8"))
        if "foundgine.yaml" in spec
        else None
    )
    if block:  # the form's opt-in interfaces and systems; name, namespace, version and languages stay the tool's
        target = stage / "foundgine.yaml"
        target.write_text(
            with_features(target.read_text(encoding="utf-8"), block),
            encoding="utf-8",
            newline="\n",
        )


def ask(prompt, default=None):
    answer = input(f"{prompt} [{default}]: " if default else f"{prompt}: ").strip()
    return answer or default


def main(argv=None):
    p = argparse.ArgumentParser(prog="foundgine init")
    p.add_argument("--path")
    p.add_argument("--lang")
    p.add_argument("--name")
    p.add_argument("--yes", action="store_true")
    p.add_argument("--dry-run", action="store_true")
    p.add_argument(
        "--generate", action="store_true", help="run option 2 afterwards without asking"
    )
    p.add_argument(
        "--from",
        dest="source",
        help="YAML from the app generator: a folder or its .zip",
    )
    a = p.parse_args(argv)
    spec = read_spec(a.source) if a.source else None
    if spec and "foundgine.yaml" in spec:
        import yaml

        declared = yaml.safe_load(spec["foundgine.yaml"]) or {}
        langs = sorted(declared.get("languages") or [])
        a.lang = a.lang or (
            "both"
            if langs == ["csharp", "java"]
            else langs[0]
            if len(langs) == 1
            else None
        )
        a.name = a.name or (declared.get("workspace") or {}).get("name")
    if a.yes and not a.lang:
        p.error("--lang csharp|java|both is required with --yes")
    path = pathlib.Path(
        a.path or (".") if a.yes else a.path or ask("Path", ".")
    ).resolve()
    lang = a.lang or (
        None if a.yes else LANGS.get(ask("Language: [1] C#  [2] Java  [3] Both", "1"))
    )
    if lang not in LANGS.values():
        p.error("language must be csharp, java or both")
    lang = LANGS[lang]
    name = pascal(a.name or path.name)
    if not name:
        p.error(f"cannot derive a workspace name from '{path.name}'; pass --name")
    if path.exists() and any(path.iterdir()):
        raise SystemExit(f"error: {path} is not empty; nothing was written")
    toks = tokens(name, lang)
    with tempfile.TemporaryDirectory() as tmp:
        stage = pathlib.Path(tmp) / "ws"
        render(stage, toks)
        if spec:
            apply_spec(stage, spec)
        files = sorted(
            str(f.relative_to(stage)) for f in stage.rglob("*") if f.is_file()
        )
        if a.dry_run:
            print(f"dry run: would create {len(files)} files in {path}")
            [print("  " + f) for f in files]
            return 0
        path.mkdir(parents=True, exist_ok=True)
        for item in stage.iterdir():
            shutil.move(str(item), str(path / item.name))
    print(f"Created workspace '{name}' ({lang}) in {path}: {len(files)} files.")
    if a.generate or (
        not a.yes
        and ask("Generate projects from the YAML now? (y/n)", "y")
        .lower()
        .startswith("y")
    ):
        try:
            from . import foundgine_generate
        except ImportError:  # run as a script from tools/
            import foundgine_generate
        return foundgine_generate.main(["--path", str(path), "--yes"])
    print("Next: run option 2 to generate projects from the YAML.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
