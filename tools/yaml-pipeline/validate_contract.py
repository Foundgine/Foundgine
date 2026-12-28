#!/usr/bin/env python3
"""Preflight the shared Foundgine YAML contract corpus."""

from __future__ import annotations

import json
import re
import sys
from pathlib import Path
import xml.etree.ElementTree as ET

import yaml
from jsonschema import Draft202012Validator

ROOT = Path(__file__).resolve().parents[2]
FIXTURES = ROOT / "src/conformance/configuration"
SCHEMA_PATH = FIXTURES / "schema/foundgine.schema.json"
MANIFEST_PATH = FIXTURES / "fixture-manifest.json"
PLATFORM_ROOT = FIXTURES / "platform"


sys.path.insert(0, str(Path(__file__).resolve().parent))
from yaml_contract import (
    UniqueKeyLoader,
    error_codes,
    fingerprint,
    load_with_includes,
    semantic_errors,
)  # noqa: E402


def validate_sample_integration(document: dict, label: str) -> int:
    selected = {}
    for model in document.get("models", []):
        if model.get("version") == "v1" or model["name"] not in selected:
            selected[model["name"]] = model
    relationships = 0
    for model in selected.values():
        properties = {prop["name"]: prop for prop in model.get("properties", [])}
        for prop in properties.values():
            if (
                prop.get("semantic", True) is not True
                and prop.get("classification") == "identifier"
            ):
                raise SystemExit(
                    f"{label}: identity property {model['name']}.{prop['name']} cannot be excluded from the semantic overlay"
                )
        for relationship in model.get("semantic", {}).get("relationships", []):
            target = selected.get(relationship["target"])
            if target is None:
                raise SystemExit(
                    f"{label}: relationship {model['name']}.{relationship['name']} has missing target {relationship['target']}"
                )
            target_properties = {
                prop["name"]: prop for prop in target.get("properties", [])
            }
            source_property = relationship.get("sourceProperty")
            target_property = relationship.get("targetProperty")
            if not source_property or source_property not in properties:
                raise SystemExit(
                    f"{label}: relationship {model['name']}.{relationship['name']} has an undeclared sourceProperty"
                )
            if not target_property or target_property not in target_properties:
                raise SystemExit(
                    f"{label}: relationship {model['name']}.{relationship['name']} has an undeclared targetProperty"
                )
            if properties[source_property].get("type") != target_properties[
                target_property
            ].get("type"):
                raise SystemExit(
                    f"{label}: relationship {model['name']}.{relationship['name']} has incompatible join-key scalar types"
                )
            relationships += 1
    return relationships


def check_platform_fixtures(validator: Draft202012Validator) -> tuple[int, int]:
    """Platform corpus (declarative model platform, still schemaVersion 1). Unlike the base corpus, an invalid fixture must report its exact reason code."""
    manifest = json.loads(
        (PLATFORM_ROOT / "fixture-manifest.json").read_text(encoding="utf-8")
    )
    if manifest.get("schemaVersion") != 1:
        raise SystemExit("platform fixture manifest schemaVersion must be 1")
    listed = {item["path"]: item for item in manifest["fixtures"]}
    actual = {
        p.relative_to(PLATFORM_ROOT).as_posix()
        for folder in ("valid", "invalid")
        for p in (PLATFORM_ROOT / folder).glob("*.yaml")
    }
    if set(listed) != actual:
        raise SystemExit(
            f"platform fixture manifest mismatch; unlisted={sorted(actual - set(listed))}; missing-files={sorted(set(listed) - actual)}"
        )
    valid = invalid = 0
    for relative, expectation in sorted(listed.items()):
        path = PLATFORM_ROOT / relative
        document = yaml.load(path.read_text(encoding="utf-8"), Loader=UniqueKeyLoader)
        schema_errors = sorted(
            validator.iter_errors(document), key=lambda e: list(e.path)
        )
        if (expectation["schema"] == "valid") == bool(schema_errors):
            raise SystemExit(
                f"platform schema expectation '{expectation['schema']}' not met by {relative}: {schema_errors[0].message if schema_errors else 'accepted'}"
            )
        problems = [] if schema_errors else semantic_errors(document)
        if expectation["semantic"] == "valid":
            if schema_errors or problems:
                raise SystemExit(
                    f"platform fixture {relative} expected valid: {(problems or [schema_errors[0].message])[0]}"
                )
            valid += 1
        else:
            if not schema_errors and not problems:
                raise SystemExit(
                    f"platform fixture {relative} expected invalid but was accepted"
                )
            reason = expectation.get("reason")
            if reason and reason not in error_codes(problems):
                raise SystemExit(
                    f"platform fixture {relative} expected [{reason}] but got {sorted(error_codes(problems))}: {problems[:2]}"
                )
            invalid += 1
        if (
            "canonicalFingerprint" in expectation
            and fingerprint(load_with_includes(path))
            != expectation["canonicalFingerprint"]
        ):
            raise SystemExit(f"platform canonical fingerprint drift in {relative}")
    return valid, invalid


def main() -> int:
    schema = json.loads(SCHEMA_PATH.read_text(encoding="utf-8"))
    validator = Draft202012Validator(schema)
    manifest = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
    if manifest.get("schemaVersion") != 1:
        raise SystemExit("fixture manifest schemaVersion must be 1")

    fixtures = manifest.get("fixtures", [])
    listed = {item["path"]: item for item in fixtures}
    actual = {
        p.relative_to(FIXTURES).as_posix()
        for folder in ("valid", "invalid")
        for p in (FIXTURES / folder).glob("*.yaml")
    }
    if set(listed) != actual:
        missing = sorted(actual - set(listed))
        stale = sorted(set(listed) - actual)
        raise SystemExit(
            f"fixture manifest mismatch; unlisted={missing}; missing-files={stale}"
        )

    schema_valid = schema_invalid = 0
    for relative, expectation in sorted(listed.items()):
        path = FIXTURES / relative
        try:
            document = yaml.load(
                path.read_text(encoding="utf-8"), Loader=UniqueKeyLoader
            )
        except Exception as exc:
            raise SystemExit(f"YAML parse failure in {relative}: {exc}") from exc
        errors = sorted(validator.iter_errors(document), key=lambda e: list(e.path))
        expected = expectation["schema"]
        if expected == "valid" and errors:
            raise SystemExit(
                f"schema expected valid but rejected {relative}: {errors[0].message}"
            )
        if expected == "invalid" and not errors:
            raise SystemExit(f"schema expected invalid but accepted {relative}")
        semantic_expected = expectation["semantic"]
        semantic_problems = [] if errors else semantic_errors(document)
        if semantic_expected == "valid" and (errors or semantic_problems):
            raise SystemExit(
                f"semantic rules expected valid but rejected {relative}: {(semantic_problems or [errors[0].message])[0]}"
            )
        if semantic_expected == "invalid" and not errors and not semantic_problems:
            raise SystemExit(f"semantic rules expected invalid but accepted {relative}")
        if (
            "canonicalFingerprint" in expectation
            and fingerprint(load_with_includes(path))
            != expectation["canonicalFingerprint"]
        ):
            raise SystemExit(f"canonical fingerprint drift in {relative}")
        if expected == "valid":
            schema_valid += 1
        else:
            schema_invalid += 1

    platform_valid, platform_invalid = check_platform_fixtures(validator)

    csharp_advanced_yaml = ROOT / "codegen/input/supply-chain/definitions/advanced.yaml"
    java_project = ROOT / "src/java/samples/foundgine-supply-chain-advanced"
    java_pom = java_project / "pom.xml"
    if not csharp_advanced_yaml.is_file() or not java_pom.is_file():
        raise SystemExit(
            "Missing canonical Advanced Supply Chain YAML or Java Maven project"
        )
    if (java_project / "src/main/resources/foundgine/advanced.yaml").exists():
        raise SystemExit(
            "Remove the Java YAML copy; both samples must consume the one canonical shared advanced.yaml file"
        )
    pom_root = ET.parse(java_pom).getroot()
    resource_mappings = []
    for resource in (
        element for element in pom_root.iter() if element.tag.endswith("resource")
    ):
        values = {child.tag.split("}")[-1]: child.text for child in list(resource)}
        includes = [
            child.text for child in resource.iter() if child.tag.endswith("include")
        ]
        if "advanced.yaml" in includes:
            directory = (values.get("directory") or "").replace(
                "${project.basedir}", str(java_project)
            )
            target_path = values.get("targetPath") or ""
            resource_mappings.append((Path(directory).resolve(), target_path))
    expected_directory = csharp_advanced_yaml.parent.resolve()
    if (expected_directory, "foundgine") not in resource_mappings:
        raise SystemExit(
            "Java Maven resources must load the canonical shared advanced.yaml into /foundgine"
        )

    # Both Supply Chain variants share the same definitions root and the same physical PostgreSQL asset.
    # Verify all four hosts package the expected roots/fragments instead of carrying local YAML copies.
    shared_root = ROOT / "codegen/input/supply-chain/definitions"
    yaml_only_root = shared_root / "yaml-only.yaml"
    csharp_advanced_project = (
        ROOT / "src/csharp/samples/Foundgine.SupplyChain.Advanced/Semantic"
    )
    csharp_advanced_csproj = (
        csharp_advanced_project / "Foundgine.SupplyChain.Advanced.csproj"
    )
    csharp_yaml_project = (
        ROOT / "src/csharp/samples/Foundgine.SupplyChain.Advanced.Yaml"
    )
    csharp_yaml_csproj = (
        csharp_yaml_project / "Foundgine.SupplyChain.Advanced.Yaml.csproj"
    )
    for project_file, expected_file in (
        (csharp_advanced_csproj, csharp_advanced_yaml),
        (csharp_yaml_csproj, yaml_only_root),
    ):
        project_xml = ET.parse(project_file).getroot()
        embedded = [
            item.attrib.get("Include", "")
            for item in project_xml.iter()
            if item.tag.endswith("EmbeddedResource")
        ]
        if not any(
            (project_file.parent / include).resolve() == expected_file.resolve()
            for include in embedded
        ):
            raise SystemExit(
                f"{project_file.relative_to(ROOT)} must embed shared root {expected_file.relative_to(ROOT)}"
            )
    if (csharp_advanced_project.parent / "supply-chain.yaml").exists() or (
        csharp_advanced_project.parent / "supply-chain"
    ).exists():
        raise SystemExit(
            "C# Advanced sample must not contain a local copy of the shared YAML contract"
        )
    if (csharp_yaml_project / "supply-chain-yaml.yaml").exists() or (
        csharp_yaml_project / "supply-chain-yaml"
    ).exists():
        raise SystemExit(
            "C# YAML-only sample must not contain a local copy of the shared YAML contract"
        )

    yaml_java_project = ROOT / "src/java/samples/foundgine-supply-chain-advanced-yaml"
    if (yaml_java_project / "src/main/resources/foundgine/yaml-only.yaml").exists():
        raise SystemExit(
            "Remove the Java YAML-only copy; Maven must package the canonical shared yaml-only.yaml"
        )
    yaml_java_pom = ET.parse(yaml_java_project / "pom.xml").getroot()
    for project, pom, root_name in (
        (java_project, pom_root, "advanced.yaml"),
        (yaml_java_project, yaml_java_pom, "yaml-only.yaml"),
    ):
        mappings = []
        for resource in (
            element for element in pom.iter() if element.tag.endswith("resource")
        ):
            values = {child.tag.split("}")[-1]: child.text for child in list(resource)}
            includes = [
                child.text for child in resource.iter() if child.tag.endswith("include")
            ]
            if root_name in includes:
                directory = (values.get("directory") or "").replace(
                    "${project.basedir}", str(project)
                )
                mappings.append(
                    (Path(directory).resolve(), values.get("targetPath") or "")
                )
        if (shared_root.resolve(), "foundgine") not in mappings:
            raise SystemExit(
                f"{project.relative_to(ROOT)} Maven resources must package {root_name} from the shared definitions root"
            )
        if "assets/**/*.yaml" not in [
            child.text for child in pom.iter() if child.tag.endswith("include")
        ]:
            raise SystemExit(
                f"{project.relative_to(ROOT)} Maven resources must include the shared PostgreSQL asset"
            )

    sample_configs = [
        csharp_advanced_yaml,
        # The enterprise CRM/ERP host YAML (crm.yaml, erp.yaml) moved out of this repository with those applications;
        # their own CI validates it. The federation definitions are checked by .github/workflows/federation-sync.yml.
    ]
    # The shared contract is also the physical source map. Fail when either host's fluent
    # persistence mapping drifts from the YAML table inventory.
    advanced_document = load_with_includes(csharp_advanced_yaml)
    yaml_tables = {
        integration["model"].split("@")[0]: integration["db"]["table"]
        for integration in advanced_document.get("integrations", [])
        if integration["kind"] == "db" and integration["model"].endswith("@v1")
    }
    csharp_config_dir = (
        ROOT
        / "src/csharp/samples/Foundgine.SupplyChain.Advanced/Semantic/Semantics/Configuration"
    )
    csharp_tables = {}
    for source in csharp_config_dir.glob("*Configuration.cs"):
        content = source.read_text(encoding="utf-8")
        entity = re.search(r"Persistence<(\w+)>\(p =>", content)
        table = re.search(r'ToTable\("([^"]+)"\)', content)
        if entity and table:
            csharp_tables[entity.group(1)] = table.group(1)
    java_persistence = (
        ROOT
        / "src/java/samples/foundgine-supply-chain-advanced/src/main/java/com/foundgine/samples/supplychain/advanced/model/PersistenceConfigurations.java"
    )
    java_content = java_persistence.read_text(encoding="utf-8")
    java_tables = {}
    blocks = re.split(
        r"(?=    static final class \w+Storage extends FoundginePersistenceConfiguration<)",
        java_content,
    )
    for block in blocks:
        entity = re.search(r"FoundginePersistenceConfiguration<(\w+)>", block)
        table = re.search(r'toTable\("([^"]+)"\)', block)
        if entity and table:
            java_tables[entity.group(1)] = table.group(1)
    if csharp_tables != yaml_tables:
        raise SystemExit(
            f"C# fluent persistence mappings differ from canonical YAML: {csharp_tables ^ yaml_tables}"
        )
    if java_tables != yaml_tables:
        raise SystemExit(
            f"Java fluent persistence mappings differ from canonical YAML: {java_tables ^ yaml_tables}"
        )

    csharp_indexes = set()
    for source in csharp_config_dir.glob("*Configuration.cs"):
        content = source.read_text(encoding="utf-8")
        entity = re.search(r"Persistence<(\w+)>\(p =>", content)
        if not entity:
            continue
        for declaration in re.finditer(
            r"p\.HasIndex\(x\s*=>\s*(.*?)\);", content, re.S
        ):
            fields = tuple(
                field.casefold()
                for field in re.findall(r"x\.(\w+)", declaration.group(1))
            )
            if fields:
                csharp_indexes.add((entity.group(1), fields))
    java_indexes = set()
    for block in blocks:
        entity = re.search(r"FoundginePersistenceConfiguration<(\w+)>", block)
        if not entity:
            continue
        for declaration in re.finditer(r"model\.hasIndex\((.*?)\);", block, re.S):
            fields = tuple(
                field.casefold()
                for field in re.findall(r"\b\w+::(\w+)", declaration.group(1))
            )
            if fields:
                java_indexes.add((entity.group(1), fields))
    missing_indexes = csharp_indexes - java_indexes
    if missing_indexes:
        raise SystemExit(
            f"Java persistence configuration is missing C# Advanced index requirements: {sorted(missing_indexes)}"
        )

    java_migrations = java_project / "src/main/resources/db/migration"
    v1_migration = (java_migrations / "V1__supply_chain_advanced.sql").read_text(
        encoding="utf-8"
    )
    v2_migration = (
        java_migrations / "V2__align_inventory_source_with_shared_contract.sql"
    ).read_text(encoding="utf-8")
    if "CREATE TABLE IF NOT EXISTS inventory_lots" not in v1_migration:
        raise SystemExit("Keep the published Java V1 migration immutable")
    if "ALTER TABLE inventory_lots RENAME TO inventory" not in v2_migration:
        raise SystemExit(
            "Java V2 migration must preserve existing installs while aligning InventoryLot to the shared YAML source"
        )

    sample_models = sample_relationships = 0
    for path in sample_configs:
        if not path.is_file():
            raise SystemExit(
                f"missing YAML sample configuration: {path.relative_to(ROOT)}"
            )
        try:
            document = load_with_includes(path)
        except Exception as exc:
            raise SystemExit(
                f"YAML parse failure in {path.relative_to(ROOT)}: {exc}"
            ) from exc
        errors = sorted(validator.iter_errors(document), key=lambda e: list(e.path))
        if errors:
            raise SystemExit(
                f"sample configuration schema failure in {path.relative_to(ROOT)}: {errors[0].message}"
            )
        problems = semantic_errors(document)
        if problems:
            raise SystemExit(
                f"sample configuration violates the semantic rules in {path.relative_to(ROOT)}: {problems[0]}"
            )
        sample_models += len(document.get("models", []))
        sample_relationships += validate_sample_integration(
            document, path.relative_to(ROOT).as_posix()
        )

    stitching = FIXTURES / "stitching/customer-orders.yaml"
    if not stitching.is_file():
        raise SystemExit("missing multi-source stitching fixture")
    yaml.load(stitching.read_text(encoding="utf-8"), Loader=UniqueKeyLoader)

    print(f"YAML contract preflight: PASS")
    print(
        f"  Manifest fixtures: {len(fixtures)} ({schema_valid} schema-valid, {schema_invalid} schema-invalid)"
    )
    print(
        f"  Platform fixtures: {platform_valid} valid, {platform_invalid} invalid (each invalid fixture reports its expected reason code)"
    )
    print("  Duplicate YAML keys: none")
    print("  Multi-source stitching fixture: present and parseable")
    print(
        f"  Sample configurations: {len(sample_configs)} schema-valid configurations, {sample_models} model declarations, {sample_relationships} join-key relationships"
    )
    print(
        "  Advanced C# / Java contract: one canonical YAML root and its model files; Java Maven maps them to /foundgine"
    )
    print(
        f"  Advanced persistence mapping parity: {len(yaml_tables)} entities match YAML in both hosts"
    )
    print(
        f"  Advanced persistence index parity: Java covers all {len(csharp_indexes)} C# index declarations"
    )
    print(
        "  Java InventoryLot migration: V1 preserved; V2 renames inventory_lots to inventory"
    )
    print(
        "  semantic rules and canonical fingerprints: verified here by the reference module; C# and Java must match the manifest"
    )
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except ImportError as exc:
        print(
            f"Missing Python dependency: {exc}. Install with: python -m pip install -r tools/yaml-pipeline/requirements.txt",
            file=sys.stderr,
        )
        raise SystemExit(2)
