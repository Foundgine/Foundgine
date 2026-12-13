"""Shared helpers for the platform tests (stdlib unittest; pytest also collects these)."""
import copy
import sys
import tempfile
import textwrap
from pathlib import Path

import yaml

PLATFORM = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(PLATFORM / "compiler"))

from foundgine_platform.compiler import compile_platform  # noqa: E402

SAMPLES = PLATFORM.parents[1] / "codegen" / "samples"  # the YAML-driven samples live under codegen/samples
EXAMPLES = SAMPLES / "platform-examples" / "product-catalog"
V1_CUSTOMER = PLATFORM.parent / "conformance" / "configuration" / "valid" / "customer-integration.yaml"
PRODUCT_MODEL = (EXAMPLES / "models" / "product.yaml").read_text(encoding="utf-8")


def compile_with(*snippets, examples=False, v1=False):
    """Compiles the baseline registries plus the given YAML snippets (and optionally the product example)."""
    with tempfile.TemporaryDirectory() as tmp:
        for index, snippet in enumerate(snippets):
            Path(tmp, f"c{index:02d}.yaml").write_text(textwrap.dedent(snippet), encoding="utf-8")
        inputs = [Path(tmp)] + ([EXAMPLES] if examples else [])
        use_v1 = v1 or examples  # the examples bind a model imported from a YAML v1 configuration
        return compile_platform(inputs, v1_configs=[V1_CUSTOMER] if use_v1 else [])


def contract(kind, name, spec, version="1.0.0"):
    return yaml.safe_dump({"apiVersion": "foundgine.io/v1", "kind": kind,
                           "metadata": {"name": name, "version": version}, "spec": spec}, sort_keys=False)


def integration(name="probe", **overrides):
    spec = {
        "integrationKind": "database", "model": "Catalog.Product@v1",
        "protocol": {"name": "postgresql-wire", "version": "3.0"}, "provider": {"name": "postgresql", "version": "16"},
        "capabilities": ["query"], "propertyMappings": {"Id": "id", "Sku": "sku", "Name": "name"},
    }
    spec.update(overrides)
    return contract("Integration", name, spec)


def example_grounding(mutate=None, name="probe-grounding"):
    body = yaml.safe_load((EXAMPLES / "grounding" / "product-knowledge.yaml").read_text(encoding="utf-8"))
    body = copy.deepcopy(body)
    body["metadata"]["name"] = name
    if mutate:
        mutate(body["spec"])
    return yaml.safe_dump(body, sort_keys=False)


SUPPLY_EXAMPLES = SAMPLES / "platform-examples" / "supply-chain"
SUPPLY_V1 = SAMPLES / "supply-chain" / "definitions" / "supply-chain" / "advanced.yaml"


def compile_supply(*snippets, example=True):
    """Compiles the supply-chain baseline (YAML v1 with includes, db integrations bound) plus extra contracts."""
    from foundgine_platform.compiler import compile_platform as compile_it
    with tempfile.TemporaryDirectory() as tmp:
        for index, snippet in enumerate(snippets):
            Path(tmp, f"s{index:02d}.yaml").write_text(textwrap.dedent(snippet), encoding="utf-8")
        return compile_it([Path(tmp)] + ([SUPPLY_EXAMPLES] if example else []), v1_bound_configs=[SUPPLY_V1])


def mutated(path, change, name):
    """Loads an example contract, applies change(spec) and returns it renamed, as YAML."""
    body = yaml.safe_load(Path(path).read_text(encoding="utf-8"))
    body["metadata"]["name"] = name
    change(body["spec"])
    return yaml.safe_dump(body, sort_keys=False)


def model(domain, name, properties, relationships=None, **extra):
    spec = {"domain": domain, "name": name, "version": "v1", "properties": properties, **extra}
    if relationships:
        spec["relationships"] = relationships
    return contract("Model", f"{domain}-{name}".lower().replace(".", "-"), spec)
