#!/usr/bin/env python3
"""Reference implementation of scaffolder menu option 1 (create workspace: YAML scaffolding).

Behaviour is the contract for the .NET tool (`foundgine init`) and the Maven plugin (`foundgine:init`):
prompts for path and language (or takes --path/--lang/--name), renders templates/workspace/ with token
substitution into a temporary folder, validates it, and moves it into place only on success.
"""
import argparse, pathlib, re, shutil, sys, tempfile

TEMPLATES = pathlib.Path(__file__).resolve().parent.parent / "templates" / "workspace"
LANGS = {"1": "csharp", "2": "java", "3": "both", "csharp": "csharp", "java": "java", "both": "both"}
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
        "Name": name, "name": kebab(name), "Namespace": name, "FoundgineVersion": FOUNDGINE_VERSION,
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
            raise SystemExit(f"error: unresolved token {left[0]} in {src.relative_to(TEMPLATES)}")
        target.write_text(text, encoding="utf-8", newline="\n")

def ask(prompt, default=None):
    answer = input(f"{prompt} [{default}]: " if default else f"{prompt}: ").strip()
    return answer or default

def main(argv=None):
    p = argparse.ArgumentParser(prog="foundgine init")
    p.add_argument("--path"); p.add_argument("--lang"); p.add_argument("--name")
    p.add_argument("--yes", action="store_true"); p.add_argument("--dry-run", action="store_true")
    p.add_argument("--generate", action="store_true", help="run option 2 afterwards without asking")
    a = p.parse_args(argv)
    if a.yes and not a.lang:
        p.error("--lang csharp|java|both is required with --yes")
    path = pathlib.Path(a.path or (".") if a.yes else a.path or ask("Path", ".")).resolve()
    lang = a.lang or (None if a.yes else LANGS.get(ask("Language: [1] C#  [2] Java  [3] Both", "1")))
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
        files = sorted(str(f.relative_to(stage)) for f in stage.rglob("*") if f.is_file())
        if a.dry_run:
            print(f"dry run: would create {len(files)} files in {path}"); [print("  " + f) for f in files]
            return 0
        path.mkdir(parents=True, exist_ok=True)
        for item in stage.iterdir():
            shutil.move(str(item), str(path / item.name))
    print(f"Created workspace '{name}' ({lang}) in {path}: {len(files)} files.")
    if a.generate or (not a.yes and ask("Generate projects from the YAML now? (y/n)", "y").lower().startswith("y")):
        import foundgine_generate
        return foundgine_generate.main(["--path", str(path), "--yes"])
    print("Next: run option 2 to generate projects from the YAML.")
    return 0

if __name__ == "__main__":
    sys.exit(main())
