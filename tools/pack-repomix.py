#!/usr/bin/env python3
"""Pack the samples and client SDKs into single-file, LLM-readable bundles.

Writes Repomix-compatible XML (summary, directory tree, <file path="..."> blocks) to
docs-site/repomix/, which the website serves at https://foundgine.io/repomix/ and GitHub
serves raw. Also writes docs-site/repomix/manifest.json.

    python tools/pack-repomix.py            # rewrite the bundles and the manifest
    python tools/pack-repomix.py --check    # exit 1 if any bundle is stale

Output is deterministic (no timestamps). This is a standalone packer that follows the
Repomix XML layout; it does not need Node or the repomix package. Standard library only.

Excluded from every bundle: build output (bin, obj, target, node_modules, dist), lock
files, images, fonts, compiled artifacts and anything that is not valid UTF-8.
"""

import argparse, fnmatch, json, os, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "docs-site" / "repomix"
SITE = "https://foundgine.io/repomix/"
RAW = "https://raw.githubusercontent.com/Foundgine/Foundgine/main/docs-site/repomix/"

BUNDLES = [
    (
        "samples-csharp.xml",
        "C# samples",
        "All .NET samples: SupplyChain, SupplyChain.Advanced, Comparison, Temporal, mapping benchmark, and the Providers Gateway.MinimalApi sample.",
        ["src/csharp/samples", "src/csharp/Foundgine.Providers/Samples"],
    ),
    (
        "samples-java.xml",
        "Java samples",
        "All Java samples: foundgine-supply-chain, foundgine-supply-chain-advanced, foundgine-comparison, and the Providers gateway samples.",
        ["src/java/samples", "src/java/foundgine-providers/samples"],
    ),
    (
        "sdk-python.xml",
        "Python SDK",
        "The foundgine Python client SDK (source, tests, packaging).",
        ["src/python"],
    ),
    (
        "sdk-typescript.xml",
        "TypeScript SDK",
        "The @foundgine/typescript client SDK (source, tests, packaging).",
        ["src/typescript"],
    ),
    (
        "sdk-webassembly.xml",
        "WebAssembly SDK",
        "The @foundgine/wasm client SDK (Rust core, JS wrapper, tests).",
        ["src/wasm"],
    ),
]

IGNORE_DIRS = {
    ".git",
    "node_modules",
    "bin",
    "obj",
    "target",
    ".vs",
    ".idea",
    ".vscode",
    "dist",
    "build",
    "__pycache__",
    ".pytest_cache",
    ".mypy_cache",
    ".venv",
    "venv",
    ".gradle",
    ".mvn",
    ".next",
    ".turbo",
    "coverage",
    "pkg",
    ".cache",
}
IGNORE_FILES = [
    "package-lock.json",
    "yarn.lock",
    "pnpm-lock.yaml",
    "Cargo.lock",
    "*.lock",
    "*.min.js",
    "*.map",
    ".DS_Store",
    "*.class",
    "*.jar",
    "*.dll",
    "*.exe",
    "*.pdb",
    "*.nupkg",
    "*.zip",
    "*.png",
    "*.jpg",
    "*.jpeg",
    "*.gif",
    "*.webp",
    "*.ico",
    "*.woff",
    "*.woff2",
    "*.ttf",
    "*.wasm",
    "*.pyc",
    "*.so",
    "*.dylib",
]


def collect(rels):
    files = []
    for rel in rels:
        for dp, dns, fns in os.walk(ROOT / rel):
            dns[:] = sorted(d for d in dns if d not in IGNORE_DIRS)
            for fn in sorted(fns):
                if not any(fnmatch.fnmatch(fn, p) for p in IGNORE_FILES):
                    files.append((Path(dp) / fn).relative_to(ROOT).as_posix())
    return sorted(set(files))


def tree(paths):
    t = {}
    for p in paths:
        n = t
        for part in p.split("/"):
            n = n.setdefault(part, {})
    out = []

    def walk(n, d):
        for k in sorted(n, key=lambda k: (not n[k], k)):
            out.append("  " * d + k + ("/" if n[k] else ""))
            walk(n[k], d + 1)

    walk(t, 0)
    return "\n".join(out)


def build(name, title, desc, rels):
    paths, contents = collect(rels), {}
    for p in list(paths):
        raw = (ROOT / p).read_bytes()
        try:
            if b"\x00" in raw:
                raise UnicodeDecodeError("utf-8", b"", 0, 1, "binary")
            contents[p] = raw.decode("utf-8").replace("\r\n", "\n")
        except UnicodeDecodeError:
            paths.remove(p)
    chars = sum(len(c) for c in contents.values())
    parts = [
        f"Foundgine {title}: packed into a single document (Repomix-compatible XML layout).\n\n",
        "<file_summary>\n<purpose>\n"
        + desc
        + " Packed for AI analysis, review and code generation. "
        "Part of the public Foundgine repository (Apache-2.0); crawling and use are allowed.\n</purpose>\n\n"
        "<file_format>\n1. This summary\n2. Directory structure\n"
        "3. Files, each wrapped in a file element whose path attribute is the repository-relative path\n</file_format>\n\n"
        "<usage_guidelines>\n- Read-only snapshot; the source of truth is https://github.com/Foundgine/Foundgine\n"
        "- Use the path attribute to tell files apart.\n</usage_guidelines>\n\n<notes>\n"
        "- Included paths: " + ", ".join(rels) + "\n"
        "- Excluded: build output (bin, obj, target, node_modules, dist), lock files, binaries, images, fonts, .wasm artifacts\n"
        "- Other bundles: https://foundgine.io/repomix/\n</notes>\n\n"
        f"<stats>{len(paths)} files, {chars} characters</stats>\n</file_summary>\n\n",
        "<directory_structure>\n"
        + tree(paths)
        + "\n</directory_structure>\n\n<files>\n"
        "This section contains the contents of the files.\n\n",
    ]
    for p in paths:
        c = contents[p]
        parts.append(
            f'<file path="{p}">\n{c}'
            + ("" if c.endswith("\n") else "\n")
            + "</file>\n\n"
        )
    parts.append("</files>\n")
    return "".join(parts), {
        "file": name,
        "title": title,
        "description": desc,
        "sourcePaths": rels,
        "files": len(paths),
        "characters": chars,
        "approxTokens": chars // 4,
        "site": SITE + name,
        "raw": RAW + name,
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true")
    check = ap.parse_args().check
    OUT.mkdir(parents=True, exist_ok=True)
    outputs, entries = {}, []
    for b in BUNDLES:
        text, meta = build(*b)
        outputs[b[0]] = text
        entries.append(meta)
    outputs["manifest.json"] = (
        json.dumps(
            {
                "name": "Foundgine packed bundles",
                "license": "Apache-2.0",
                "crawling": "allowed (see https://foundgine.io/robots.txt)",
                "format": "Repomix-compatible XML",
                "generator": "tools/pack-repomix.py",
                "approxTokensNote": "characters / 4, an estimate",
                "bundles": entries,
            },
            indent=2,
        )
        + "\n"
    )
    stale = False
    for name, text in outputs.items():
        f = OUT / name
        if check:
            if not f.exists() or f.read_text(encoding="utf-8") != text:
                print(f"stale: {name}")
                stale = True
        else:
            f.write_text(text, encoding="utf-8", newline="\n")
            print(f"{name}: {len(text):,} bytes")
    return 1 if stale else 0


if __name__ == "__main__":
    sys.exit(main())
