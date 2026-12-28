#!/usr/bin/env python3
"""Pin container images in Dockerfiles and compose files to immutable digests.

OpenSSF Scorecard's Pinned-Dependencies check flags every `FROM image:tag` and
compose `image: image:tag` that has no `@sha256:` digest. Dependabot (docker and
docker-compose ecosystems) understands `image:tag@sha256:...` and bumps the tag
and the digest together, so pinning does not freeze the images.

Usage (needs network plus `crane` or `docker buildx` on PATH):
    python3 tools/ci/pin_docker_images.py            # pin every unpinned image in place
    python3 tools/ci/pin_docker_images.py --check    # list unpinned images, exit 1 if any (for CI)
    python3 tools/ci/pin_docker_images.py --dry-run  # show what would change

Already-pinned images are left alone. `scratch` and references to earlier build
stages are skipped. Run it again after changing a tag.
"""

from __future__ import annotations

import argparse
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SKIP_DIRS = {".git", "node_modules", "bin", "obj", "target", "site", ".venv", "repomix"}
DIGEST = re.compile(r"@sha256:[0-9a-f]{64}")
FROM_LINE = re.compile(
    r"^(?P<head>\s*FROM\s+(?:--platform=\S+\s+)?)(?P<image>\S+)(?P<tail>(?:\s+AS\s+\S+)?\s*)$",
    re.I,
)
IMAGE_LINE = re.compile(
    r"^(?P<head>\s*image:\s*)(?P<q>[\"']?)(?P<image>[^\s\"'#]+)(?P=q)(?P<tail>\s*(?:#.*)?)$"
)
_cache: dict[str, str] = {}


def candidate_files() -> list[Path]:
    found: list[Path] = []
    for path in ROOT.rglob("*"):
        if not path.is_file() or any(
            part in SKIP_DIRS for part in path.relative_to(ROOT).parts
        ):
            continue
        name = path.name.lower()
        if (
            name == "dockerfile"
            or name.startswith("dockerfile.")
            or name.endswith(".dockerfile")
        ):
            found.append(path)
        elif name.endswith((".yml", ".yaml")) and (
            "compose" in name or "compose" in path.parent.name.lower()
        ):
            found.append(path)
    return sorted(found)


def resolve(image: str) -> str:
    if image in _cache:
        return _cache[image]
    commands: list[list[str]] = []
    if shutil.which("crane"):
        commands.append(["crane", "digest", image])
    if shutil.which("docker"):
        commands.append(
            [
                "docker",
                "buildx",
                "imagetools",
                "inspect",
                image,
                "--format",
                "{{.Manifest.Digest}}",
            ]
        )
    if not commands:
        sys.exit("error: install `crane` or Docker with buildx to resolve digests")
    for command in commands:
        done = subprocess.run(command, capture_output=True, text=True)
        digest = (
            done.stdout.strip().splitlines()[-1].strip() if done.stdout.strip() else ""
        )
        if done.returncode == 0 and re.fullmatch(r"sha256:[0-9a-f]{64}", digest):
            _cache[image] = digest
            return digest
    sys.exit(f"error: could not resolve a digest for {image}")


def process(path: Path, write: bool) -> list[tuple[int, str]]:
    """Returns (line number, image) for every unpinned image; rewrites the file when `write`."""
    is_docker = path.name.lower().startswith(
        "dockerfile"
    ) or path.name.lower().endswith(".dockerfile")
    lines = path.read_text(encoding="utf-8").splitlines(keepends=True)
    stages: set[str] = set()
    unpinned: list[tuple[int, str]] = []
    for index, raw in enumerate(lines):
        eol = raw[len(raw.rstrip("\r\n")) :]
        text = raw.rstrip("\r\n")
        match = FROM_LINE.match(text) if is_docker else IMAGE_LINE.match(text)
        if not match:
            continue
        if is_docker:
            alias = re.search(r"\sAS\s+(\S+)\s*$", text, re.I)
            image = match["image"]
            skip = image.lower() == "scratch" or image.lower() in stages or "$" in image
            if alias:
                stages.add(alias.group(1).lower())
            if skip:
                continue
        else:
            image = match["image"]
            if "$" in image:
                continue
        if DIGEST.search(image):
            continue
        unpinned.append((index + 1, image))
        if write:
            pinned = f"{image}@{resolve(image)}"
            quote = match.groupdict().get("q", "") or ""
            if is_docker:
                lines[index] = f"{match['head']}{pinned}{match['tail']}{eol}"
            else:
                lines[index] = (
                    f"{match['head']}{quote}{pinned}{quote}{match['tail']}{eol}"
                )
    if write and unpinned:
        path.write_text("".join(lines), encoding="utf-8", newline="")
    return unpinned


def main() -> int:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument(
        "--check", action="store_true", help="report unpinned images and exit 1 if any"
    )
    parser.add_argument(
        "--dry-run", action="store_true", help="report only, change nothing"
    )
    args = parser.parse_args()
    write = not (args.check or args.dry_run)
    total = 0
    for path in candidate_files():
        for line, image in process(path, write):
            total += 1
            print(f"{path.relative_to(ROOT)}:{line}: {image}")
    verb = "pinned" if write else "unpinned"
    print(f"{total} image reference(s) {verb}.")
    return 1 if (args.check and total) else 0


if __name__ == "__main__":
    sys.exit(main())
