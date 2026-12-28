#!/usr/bin/env python3
"""Build the foundgine-codegen Python package from the repository sources.

    python tools/build-codegen-package.py            build wheel into codegen/package/dist/
    python tools/build-codegen-package.py --sdist    also build a source distribution (needs `build`)
    python tools/build-codegen-package.py --check    verify the website's PyPI version reference (CI)

The website installs the published package from PyPI in Pyodide. Release wheels are not committed to the website.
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
import tarfile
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
    (scaffold / "__init__.py").write_text(
        '"""Workspace scaffolding (tools/ of the repository)."""\n',
        encoding="utf-8",
        newline="\n",
    )
    for name in ("foundgine_init.py", "foundgine_generate.py"):
        copy(ROOT / "tools" / name, scaffold / name)
    tree(ROOT / "templates", scaffold / "templates")
    tree(
        ROOT / "src" / "platform" / "compiler" / "foundgine_platform", platform, "*.py"
    )
    tree(
        ROOT / "src" / "platform" / "contracts" / "schemas",
        platform / "_data" / "contracts" / "schemas",
        "*.json",
    )
    tree(ROOT / "src" / "platform" / "registries", platform / "_data" / "registries")
    copy(ROOT / "LICENSE", folder / "LICENSE")
    for name, text in (
        ("pyproject.toml", PYPROJECT),
        (
            "README.md",
            (ROOT / "codegen" / "package" / "README.md").read_text(encoding="utf-8"),
        ),
    ):
        (folder / name).write_text(
            text.replace("@VERSION@", FOUNDGINE_VERSION), encoding="utf-8", newline="\n"
        )


def build(out: pathlib.Path, sdist: bool) -> pathlib.Path:
    """Builds into `out` and returns the wheel."""
    env = {**os.environ, "SOURCE_DATE_EPOCH": "315532800"}
    with tempfile.TemporaryDirectory() as tmp:
        project = pathlib.Path(tmp) / "project"
        project.mkdir()
        stage(project)
        commands = [
            [
                sys.executable,
                "-m",
                "pip",
                "wheel",
                "--quiet",
                "--no-deps",
                "--no-build-isolation",
                "-w",
                str(out),
                str(project),
            ]
        ]
        if sdist:
            commands.append(
                [
                    sys.executable,
                    "-c",
                    "from setuptools.build_meta import build_sdist; build_sdist("
                    + repr(str(out))
                    + ")",
                ]
            )
        for index, command in enumerate(commands):
            subprocess.run(
                command, check=True, env=env, cwd=project if index == 1 else tmp
            )
    wheel = next(out.glob(f"foundgine_codegen-{FOUNDGINE_VERSION}-*.whl"))
    with zipfile.ZipFile(wheel) as archive:
        metadata = next(
            archive.read(name).decode("utf-8")
            for name in archive.namelist()
            if name.endswith(".dist-info/METADATA")
        )
        if (
            f"Name: foundgine-codegen\n" not in metadata
            or f"Version: {FOUNDGINE_VERSION}\n" not in metadata
        ):
            raise RuntimeError(
                "built wheel metadata does not match foundgine-codegen release version"
            )
    if sdist:
        source = next(out.glob(f"foundgine_codegen-{FOUNDGINE_VERSION}.tar.gz"))
        with tarfile.open(source, "r:gz") as archive:
            metadata_name = next(
                name for name in archive.getnames() if name.endswith("/PKG-INFO")
            )
            metadata = archive.extractfile(metadata_name).read().decode("utf-8")
            if (
                f"Name: foundgine-codegen\n" not in metadata
                or f"Version: {FOUNDGINE_VERSION}\n" not in metadata
            ):
                raise RuntimeError(
                    "built source distribution metadata does not match foundgine-codegen release version"
                )
    return wheel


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
                out[rest] = b"\n".join(
                    l
                    for l in z.read(name).splitlines()
                    if l.startswith((b"Version:", b"Requires-"))
                )
    return out


def main() -> int:
    ap = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--sdist", action="store_true")
    a = ap.parse_args()
    manifest = SITE / "manifest.json"
    text = json.dumps({"version": FOUNDGINE_VERSION}, indent=2) + "\n"
    form = FORM.read_text(encoding="utf-8")
    browser_loader = (ROOT / "docs-site" / "assets" / "spec-codegen.js").read_text(
        encoding="utf-8"
    )
    if a.check:
        if not (
            manifest.is_file()
            and manifest.read_text(encoding="utf-8") == text
            and "pip install foundgine-codegen" in form
            and "foundgine-codegen==@VERSION@"
            in (ROOT / "codegen" / "package" / "README.md").read_text(encoding="utf-8")
            and "micropip.install" in browser_loader
            and not any(SITE.glob("*.whl"))
        ):
            print("stale: run python tools/build-codegen-package.py", file=sys.stderr)
            return 1
        print(
            f"ok: website installs foundgine-codegen=={FOUNDGINE_VERSION} from PyPI; no wheel is committed"
        )
        return 0
    with tempfile.TemporaryDirectory() as tmp:
        build(pathlib.Path(tmp), a.sdist)
        DIST.mkdir(parents=True, exist_ok=True)
        for old in [*DIST.glob("foundgine_codegen-*")]:
            old.unlink()
        for artifact in pathlib.Path(tmp).iterdir():
            shutil.copy(artifact, DIST / artifact.name)
        SITE.mkdir(parents=True, exist_ok=True)
        for old in [*SITE.glob("foundgine_codegen-*")]:
            old.unlink()
        manifest.write_text(text, encoding="utf-8", newline="\n")
        form = re.sub(
            r"foundgine_codegen-[0-9][A-Za-z0-9.]*-py3-none-any\.whl",
            f"foundgine-codegen=={FOUNDGINE_VERSION}",
            form,
        )
        FORM.write_text(form, encoding="utf-8", newline="\n")
        print(
            f"wrote {DIST.relative_to(ROOT).as_posix()}/; website references PyPI version {FOUNDGINE_VERSION}"
        )
    return 0


if __name__ == "__main__":
    sys.exit(main())
