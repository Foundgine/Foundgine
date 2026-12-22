#!/usr/bin/env python3
"""Builds the foundgine-codegen Python package from the sources the repository already uses (nothing is duplicated in git).

    python tools/build-codegen-package.py            wheel into codegen/package/dist/ and docs-site/assets/codegen/
    python tools/build-codegen-package.py --sdist    also a source distribution in codegen/package/dist/ (needs `build`)
    python tools/build-codegen-package.py --check    fail when the website's wheel is older than the sources (CI)

Needs setuptools and wheel. The website wheel is committed, like spec-templates.js, because Cloudflare serves docs-site as is.
"""
from __future__ import annotations

import argparse
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
SITE = ROOT / "docs-site" / "assets" / "codegen"
DIST = ROOT / "codegen" / "package" / "dist"
FORM = ROOT / "docs-site" / "assets" / "spec-form.js"
sys.path.insert(0, str(ROOT / "tools"))
from foundgine_init import FOUNDGINE_VERSION  # noqa: E402

PYPROJECT = """[build-system]
requires = ["setuptools>=69", "wheel"]
build-backend = "setuptools.build_meta"

[project]
name = "foundgine-codegen"
version = "@VERSION@"
description = "Generate Foundgine solutions (C# and Java) from a YAML setup"
readme = "README.md"
requires-python = ">=3.10"
license = { text = "Apache-2.0" }
dependencies = ["PyYAML>=6.0"]
keywords = ["foundgine", "codegen", "scaffolding", "yaml"]

[project.urls]
Homepage = "https://foundgine.io"
Repository = "https://github.com/Foundgine/Foundgine"

[project.scripts]
foundgine-codegen = "foundgine_codegen.cli:main"

[tool.setuptools.packages.find]
where = ["src"]
include = ["foundgine_codegen", "foundgine_codegen.scaffold", "foundgine_platform"]

[tool.setuptools.package-data]
"foundgine_codegen.scaffold" = ["templates/**/*"]
foundgine_platform = ["_data/**/*"]
"""

INIT = '''"""Foundgine code generation: a YAML setup in, a solution out."""
from .solution import Solution, SolutionError, generate_solution, read_setup

__all__ = ["Solution", "SolutionError", "generate_solution", "read_setup"]
'''


def copy(source: pathlib.Path, target: pathlib.Path) -> None:
    """Text files with LF line endings, so a Windows checkout builds the same package."""
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(source.read_bytes().replace(b"\r\n", b"\n"))


def tree(source: pathlib.Path, target: pathlib.Path, pattern: str = "*") -> None:
    for path in sorted(source.rglob(pattern)):
        if path.is_file() and "__pycache__" not in path.parts:
            copy(path, target / path.relative_to(source))


def stage(folder: pathlib.Path) -> None:
    """A self-contained Python project: everything a wheel or sdist needs."""
    src = folder / "src"
    codegen, platform = src / "foundgine_codegen", src / "foundgine_platform"
    tree(ROOT / "codegen" / "foundgine_codegen", codegen, "*.py")
    (codegen / "__init__.py").write_text(INIT, encoding="utf-8", newline="\n")
    scaffold = codegen / "scaffold"
    scaffold.mkdir()
    (scaffold / "__init__.py").write_text('"""Workspace scaffolding (tools/ of the repository)."""\n', encoding="utf-8", newline="\n")
    for name in ("foundgine_init.py", "foundgine_generate.py"):
        copy(ROOT / "tools" / name, scaffold / name)
    tree(ROOT / "templates", scaffold / "templates")
    tree(ROOT / "src" / "platform" / "compiler" / "foundgine_platform", platform, "*.py")
    tree(ROOT / "src" / "platform" / "contracts" / "schemas", platform / "_data" / "contracts" / "schemas", "*.json")
    tree(ROOT / "src" / "platform" / "registries", platform / "_data" / "registries")
    copy(ROOT / "LICENSE", folder / "LICENSE")
    for name, text in (("pyproject.toml", PYPROJECT), ("README.md", (ROOT / "codegen" / "package" / "README.md").read_text(encoding="utf-8"))):
        (folder / name).write_text(text.replace("@VERSION@", FOUNDGINE_VERSION), encoding="utf-8", newline="\n")


def build(out: pathlib.Path, sdist: bool) -> pathlib.Path:
    """Builds into `out` and returns the wheel."""
    env = {**os.environ, "SOURCE_DATE_EPOCH": "315532800"}
    with tempfile.TemporaryDirectory() as tmp:
        project = pathlib.Path(tmp) / "project"
        project.mkdir()
        stage(project)
        commands = [[sys.executable, "-m", "pip", "wheel", "--quiet", "--no-deps", "--no-build-isolation", "-w", str(out), str(project)]]
        if sdist:
            commands.append([sys.executable, "-m", "build", "--sdist", "--outdir", str(out), str(project)])
        for command in commands:
            subprocess.run(command, check=True, env=env, cwd=tmp)
    return next(out.glob(f"foundgine_codegen-{FOUNDGINE_VERSION}-*.whl"))


def contents(wheel: pathlib.Path) -> dict[str, bytes]:
    """What matters in a wheel: the package files and its declared dependencies and command (not the build tool's stamps)."""
    out = {}
    with zipfile.ZipFile(wheel) as z:
        for name in z.namelist():
            top, _, rest = name.partition("/")
            if not top.endswith(".dist-info"):
                out[name] = z.read(name)
            elif rest == "entry_points.txt":
                out[rest] = z.read(name)
            elif rest == "METADATA":
                out[rest] = b"\n".join(l for l in z.read(name).splitlines() if l.startswith((b"Version:", b"Requires-")))
    return out


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--sdist", action="store_true")
    a = ap.parse_args()
    manifest = SITE / "manifest.json"
    with tempfile.TemporaryDirectory() as tmp:
        wheel = build(pathlib.Path(tmp), a.sdist and not a.check)
        text = json.dumps({"version": FOUNDGINE_VERSION, "wheel": wheel.name}, indent=2) + "\n"
        if a.check:
            current = SITE / wheel.name
            if not (current.is_file() and manifest.is_file() and manifest.read_text(encoding="utf-8") == text
                    and contents(current) == contents(wheel)
                    and f"/assets/codegen/{wheel.name}" in FORM.read_text(encoding="utf-8")):
                print("stale: run python tools/build-codegen-package.py", file=sys.stderr)
                return 1
            print(f"ok: {current.relative_to(ROOT).as_posix()} is current")
            return 0
        for folder in (SITE, DIST):
            folder.mkdir(parents=True, exist_ok=True)
            for old in [*folder.glob("foundgine_codegen-*")]:
                old.unlink()
        for artifact in pathlib.Path(tmp).iterdir():
            shutil.copy(artifact, DIST / artifact.name)
        shutil.copy(wheel, SITE / wheel.name)
        manifest.write_text(text, encoding="utf-8", newline="\n")
        # the page's `pip install` link follows the version
        form = FORM.read_bytes()
        FORM.write_bytes(re.sub(rb"foundgine_codegen-[0-9][A-Za-z0-9.]*-py3-none-any\.whl", wheel.name.encode(), form))
        print(f"wrote {(SITE / wheel.name).relative_to(ROOT).as_posix()} and {DIST.relative_to(ROOT).as_posix()}/")
    return 0


if __name__ == "__main__":
    sys.exit(main())
