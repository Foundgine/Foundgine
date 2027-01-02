"""Sample discovery: the one place that knows where samples live, what a valid one looks like and how it is generated.

Every sample has the same shape, whatever it generates:

    codegen/input/<name>/              the one folder the generators read from: the applications that ship with the
                                       repository and the ones you add are the same thing
        codegen.yaml                   manifest: description, mirrors, and for contract samples roots / v1Models
        definitions/                   the input YAML and nothing else (never generated files)
        reference/                     optional: hand-kept reference files such as a SQL schema (never generated)
        README.md                      optional

    codegen/output/<name>/             everything generated from it (never edited by hand)

What a sample generates is decided by its definitions, not by where it lives:

    definitions/federation.yaml present        -> kind "federation": sync plan, catalogs, C#/Java hosts per service
                                                   (domain.name in federation.yaml must equal <name>)
    otherwise                                  -> kind "contracts": typed C#/Java contract types and platform JSON

Only the Python standard library plus PyYAML is needed.
"""

from __future__ import annotations

import pathlib
import re
from dataclasses import dataclass

import yaml

ROOT = pathlib.Path(__file__).resolve().parents[2]
INPUT_DIR = ROOT / "codegen" / "input"
RETIRED_DIRS = (
    "apps",
    "definitions",
    "samples",
)  # earlier homes of the input, under codegen/
OUTPUT_DIR = ROOT / "codegen" / "output"

MANIFEST = "codegen.yaml"
DEFINITIONS = "definitions"
FEDERATION_ROOT = "federation.yaml"
CONTRACTS_ROOT = "foundgine.root.yaml"
FEDERATION, CONTRACTS = "federation", "contracts"
NAME = re.compile(r"[A-Za-z][A-Za-z0-9_-]*")

ALLOWED_ENTRIES = {
    MANIFEST,
    DEFINITIONS,
    "reference",
    "generator",
    "README.md",
    "run-tests.ps1",
    "run-tests.sh",
}
ALLOWED_KEYS = {
    "description",
    "mirrors",
    "roots",
    "v1Models",
    "targets",
    "generators",
    "hooks",
}
CONTRACT_ONLY_KEYS = {"roots", "v1Models", "targets", "generators", "hooks"}
# What a generator writes; none of it may sit in the inputs, or the next run would read its own output.
GENERATED_NAMES = {"SHA256SUMS", "generated", "bin", "obj", "__pycache__"}
GENERATED_SUFFIXES = (".g.cs", ".g.java")


class DiscoveryError(Exception):
    pass


@dataclass(frozen=True)
class Sample:
    name: str
    path: pathlib.Path  # codegen/input/<name>
    kind: str  # FEDERATION or CONTRACTS
    description: str
    mirrors: tuple[str, ...]  # repo-relative project folders that consume this sample
    roots: tuple[
        str, ...
    ]  # contracts: root files (relative to definitions/) bound as v1 configurations
    v1_models: tuple[
        str, ...
    ]  # contracts: repo-relative v1 files whose models are imported
    targets: tuple = ()  # C# class shapes for consumers, see foundgine_codegen/targets.py
    generators: tuple[str, ...] = ()  # the sample's own scripts, relative to its folder
    hooks: dict | None = None  # settings for generate_hooks.py

    @property
    def definitions(self) -> pathlib.Path:
        return self.path / DEFINITIONS

    @property
    def output(self) -> pathlib.Path:
        return OUTPUT_DIR / self.name

    @property
    def root_paths(self) -> list[pathlib.Path]:
        return [self.definitions / r for r in self.roots]

    @property
    def v1_model_paths(self) -> list[pathlib.Path]:
        return [ROOT / r for r in self.v1_models]


def _load(path: pathlib.Path) -> dict:
    try:
        with path.open(encoding="utf-8") as f:
            data = yaml.safe_load(f)
    except yaml.YAMLError as error:
        raise DiscoveryError(f"{path}: not valid YAML: {error}") from error
    if data is None:
        return {}
    if not isinstance(data, dict):
        raise DiscoveryError(f"{path}: expected a mapping at the top level")
    return data


def _java_words() -> set[str]:
    from . import contracts_gen  # noqa: PLC0415  (kept lazy: the federation tools import this module without needing it)

    return contracts_gen.JAVA_WORDS


def namespace_of(name: str) -> str:
    """The C# namespace root and (lower-cased) Java package root a contract sample generates; two samples may not share it."""
    from . import contracts_gen  # noqa: PLC0415

    return contracts_gen.pascal(name)


def kind_of(definitions: pathlib.Path) -> str:
    return FEDERATION if (definitions / FEDERATION_ROOT).is_file() else CONTRACTS


def _strings(manifest: pathlib.Path, key: str, value) -> list[str]:
    if value is None:
        return []
    if not isinstance(value, list) or not all(isinstance(v, str) and v for v in value):
        raise DiscoveryError(f"{manifest}: `{key}` must be a list of paths")
    return value


def _inside(base: pathlib.Path, relative: str) -> pathlib.Path:
    path = (base / relative).resolve()
    if pathlib.PurePath(relative).is_absolute() or not path.is_relative_to(
        base.resolve()
    ):
        raise DiscoveryError(f"{relative}: must be a relative path inside {base}")
    return path


def problems(path: pathlib.Path) -> list[str]:
    """Everything wrong with the sample folder `path`, as readable sentences (empty = valid). Never raises."""
    found: list[str] = []
    name = path.name
    if not NAME.fullmatch(name):
        found.append(
            f"{name}: a sample name is letters, digits, _ or - and starts with a letter"
        )
    for entry in sorted(path.iterdir()):
        if entry.name not in ALLOWED_ENTRIES:
            found.append(
                f"{name}/{entry.name}: not part of the sample layout; allowed: {', '.join(sorted(ALLOWED_ENTRIES))}"
            )
    definitions = path / DEFINITIONS
    if not definitions.is_dir():
        return found + [f"{name}: has no {DEFINITIONS}/ folder"]

    for entry in sorted(definitions.rglob("*")):
        if entry.name in GENERATED_NAMES or entry.name.endswith(GENERATED_SUFFIXES):
            found.append(
                f"{name}/{DEFINITIONS}/{entry.relative_to(definitions).as_posix()}: generated output does not belong in the inputs (it goes to codegen/output/{name}/)"
            )

    kind = kind_of(definitions)
    if (
        kind == CONTRACTS
        and name.lower().replace("-", "").replace("_", "") in _java_words()
    ):
        found.append(
            f"{name}: the Java package of a contract sample is derived from its name, and `{name}` is a Java keyword; rename the folder"
        )
    manifest_path = path / MANIFEST
    if not manifest_path.is_file():
        return found  # optional for a dropped-in sample; the repository's own samples must have one (tests enforce that)
    try:
        manifest = _load(manifest_path)
    except DiscoveryError as error:
        return found + [str(error)]
    for key in sorted(set(manifest) - ALLOWED_KEYS):
        found.append(
            f"{name}/{MANIFEST}: unknown key `{key}`; allowed: {', '.join(sorted(ALLOWED_KEYS))}"
        )
    if "description" in manifest and not (
        isinstance(manifest["description"], str) and manifest["description"].strip()
    ):
        found.append(f"{name}/{MANIFEST}: `description` must be a non-empty string")
    if kind == FEDERATION:
        for key in sorted(CONTRACT_ONLY_KEYS & set(manifest)):
            found.append(
                f"{name}/{MANIFEST}: `{key}` only applies to contract samples; {name} has {FEDERATION_ROOT}"
            )
    if "hooks" in manifest and not isinstance(manifest["hooks"], dict):
        found.append(f"{name}/{MANIFEST}: `hooks` must be a mapping")
    for key, base in (
        ("mirrors", ROOT),
        ("roots", definitions),
        ("v1Models", ROOT),
        ("generators", path),
    ):
        try:
            entries = _strings(manifest_path, key, manifest.get(key))
            for relative in entries:
                if not _inside(base, relative).exists():
                    found.append(
                        f"{name}/{MANIFEST}: `{key}` names {relative}, which does not exist"
                    )
        except DiscoveryError as error:
            found.append(str(error))
    return found


def read(path: pathlib.Path) -> Sample:
    """The sample in folder `path`; raises DiscoveryError listing every problem."""
    issues = problems(path)
    if issues:
        raise DiscoveryError("; ".join(issues))
    manifest = _load(path / MANIFEST) if (path / MANIFEST).is_file() else {}
    kind = kind_of(path / DEFINITIONS)
    if kind == FEDERATION:
        domain = (_load(path / DEFINITIONS / FEDERATION_ROOT).get("domain") or {}).get(
            "name"
        )
        if not domain or not NAME.fullmatch(str(domain)):
            raise DiscoveryError(
                f"{path.name}/{DEFINITIONS}/{FEDERATION_ROOT} needs a valid domain.name (letters, digits, _ or -)"
            )
        if domain != path.name:
            raise DiscoveryError(
                f"{path.name}: domain.name in {FEDERATION_ROOT} is '{domain}'; rename the folder or the domain so they match"
            )
    elif not manifest.get("roots") and not any(_has_contracts(path / DEFINITIONS)):
        raise DiscoveryError(
            f"{path.name}: {DEFINITIONS}/ has no {CONTRACTS_ROOT}, no `roots` in {MANIFEST} and no platform contracts (apiVersion)"
        )
    return Sample(
        name=path.name,
        path=path,
        kind=kind,
        description=(manifest.get("description") or "").strip(),
        mirrors=tuple(manifest.get("mirrors") or ()),
        roots=tuple(manifest.get("roots") or ()),
        v1_models=tuple(manifest.get("v1Models") or ()),
        targets=tuple(manifest.get("targets") or ()),
        generators=tuple(manifest.get("generators") or ()),
        hooks=manifest.get("hooks"),
    )


def _has_contracts(definitions: pathlib.Path):
    if (definitions / CONTRACTS_ROOT).is_file():
        yield True
    for p in definitions.rglob("*.y*ml"):
        if p.suffix in (".yaml", ".yml") and re.search(
            r"(?m)^apiVersion:\s*['\"]?foundgine\.io/", p.read_text(encoding="utf-8")
        ):
            yield True


def has_files(folder: pathlib.Path) -> bool:
    """True when any file sits under `folder`. Git does not track folders, so a move or a delete can leave empty ones behind."""
    return any(p.is_file() for p in folder.rglob("*"))


def candidates(base: pathlib.Path | None = None) -> list[pathlib.Path]:
    """Folders that look like a sample (they hold a definitions/ folder), sorted by name."""
    folder = base or INPUT_DIR
    if not folder.is_dir():
        return []
    return [
        p for p in sorted(folder.iterdir()) if p.is_dir() and (p / DEFINITIONS).is_dir()
    ]


def discover(
    base: pathlib.Path | None = None, kind: str | None = None, required: bool = True
) -> list[Sample]:
    """Every sample (optionally only one kind), sorted by name. Without `base`: codegen/input."""
    for old in RETIRED_DIRS:
        legacy = ROOT / "codegen" / old
        if (
            base is None
            and legacy.is_dir()
            and any(has_files(p) for p in legacy.glob("*/definitions"))
        ):
            raise DiscoveryError(
                f"codegen/{old}/<name>/ is retired: move each application to codegen/input/<name>/ "
                f"(its definitions/ folder stays as it is; add a {MANIFEST} with a description)"
            )
    samples = [read(p) for p in candidates(base)]
    _unique(samples)
    if kind:
        samples = [s for s in samples if s.kind == kind]
    if not samples and required:
        raise DiscoveryError(
            f"no sample found: expected {(base or INPUT_DIR)}/<name>/{DEFINITIONS}/"
        )
    return samples


def _unique(samples: list[Sample]) -> None:
    """Names that differ only by case collide on Windows and macOS; contract samples with the same namespace collide in one solution."""
    folded: dict[str, str] = {}
    spaces: dict[str, str] = {}
    for s in samples:
        other = folded.setdefault(s.name.casefold(), s.name)
        if other != s.name:
            raise DiscoveryError(
                f"samples '{other}' and '{s.name}' differ only by case; their output folders would collide on case-insensitive file systems"
            )
        if s.kind == CONTRACTS:
            clash = spaces.setdefault(namespace_of(s.name).casefold(), s.name)
            if clash != s.name:
                raise DiscoveryError(
                    f"samples '{clash}' and '{s.name}' generate the same C# namespace and Java package ({namespace_of(s.name)}); rename one"
                )


def locate(name: str) -> Sample:
    for p in candidates():
        if p.name == name:
            return read(p)
    raise DiscoveryError(
        f"no sample '{name}': expected codegen/input/{name}/{DEFINITIONS}/"
    )
