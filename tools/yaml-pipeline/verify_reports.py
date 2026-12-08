#!/usr/bin/env python3
"""Fail if C# or Java YAML test reports are absent or report zero tests."""
from __future__ import annotations
import argparse, glob, json, sys
import xml.etree.ElementTree as ET
from pathlib import Path

CSHARP_CLASSES = [
    "FoundgineYamlAdapterContextTests",
    "FoundgineYamlConfigurationCompilerTests",
    "FoundgineYamlHttpApiSourceTests",
    "FoundgineYamlOperationExecutorTests",
    "FoundgineYamlRelationshipStitcherTests",
    "FoundgineYamlStitchedExecutorTests",
    "FoundgineYamlStitchingE2ETests",
    "FoundgineYamlValueConverterTests",
    "YamlConfigurationTests",
]
JAVA_CLASSES = [
    "FoundgineYamlAdapterContextTest",
    "FoundgineYamlConfigurationCompilerTest",
    "FoundgineYamlHttpApiSourceTest",
    "FoundgineYamlOperationExecutorTest",
    "FoundgineYamlRelationshipStitcherTest",
    "FoundgineYamlStitchedExecutorTest",
    "FoundgineYamlStitchingE2ETest",
    "FoundgineYamlValueConverterTest",
    "YamlConfigurationTest",
]

def check(patterns, expected, label):
    failed = False
    for cls in expected:
        matches = []
        for pattern in patterns:
            matches.extend(glob.glob(pattern.format(cls=cls), recursive=True))
        matches = sorted(set(matches))
        if not matches:
            print(f"FAIL {label}: no test report for {cls}")
            failed = True
            continue
        tests = skipped = 0
        for path in matches:
            root = ET.parse(path).getroot()
            tests += int(root.attrib.get("tests", root.attrib.get("total", 0)))
            skipped += int(root.attrib.get("skipped", root.attrib.get("notrun", 0)))
        print(f"{label} {cls}: {tests} tests, {skipped} skipped")
        if tests <= 0 or skipped >= tests:
            failed = True
            print(f"FAIL {label}: {cls} did not execute an active test")
    return failed

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--csharp", required=True)
    parser.add_argument("--java-root", required=True)
    parser.add_argument("--only", choices=("all", "csharp", "java"), default="all")
    args = parser.parse_args()
    failed = False
    if args.only in ("all", "csharp"):
        cs_patterns = [str(Path(args.csharp) / "**" / "*.trx")]
        trx_files = []
        for pattern in cs_patterns: trx_files.extend(glob.glob(pattern, recursive=True))
        if not trx_files:
            print("FAIL C#: no TRX report found")
            failed = True
        else:
            names = set()
            cs_tests = cs_skipped = 0
            for path in trx_files:
                root = ET.parse(path).getroot()
                for node in root.iter():
                    if node.tag.endswith("UnitTestResult"):
                        names.add(node.attrib.get("testName", ""))
                        cs_tests += 1
                        if node.attrib.get("outcome") in {"NotExecuted", "Skipped"}: cs_skipped += 1
            for cls in CSHARP_CLASSES:
                if not any(cls in name for name in names):
                    print(f"FAIL C#: no executed test from {cls}")
                    failed = True
            print(f"C# YAML configuration suite: {cs_tests} tests, {cs_skipped} skipped")
            if cs_tests <= 0 or cs_skipped >= cs_tests: failed = True
    if args.only in ("all", "java"):
        java_patterns = [str(Path(args.java_root) / "**/target/surefire-reports/TEST-*{cls}.xml")]
        if check(java_patterns, JAVA_CLASSES, "Java"): failed = True
    if args.only == "all":
        generated = Path(args.csharp).parent / "enterprise-workflow" / "foundgine" / "generated"
        for name in ("CrmWorkflowMetadata.g.cs", "SupplyChainWorkflowMetadata.g.cs"):
            path = generated / name
            if not path.is_file() or not path.read_text(encoding="utf-8").strip():
                print(f"FAIL workflow metadata: missing or empty {path}")
                failed = True
            else:
                print(f"Workflow metadata emitted: {name}")
        for name in ("crm.workflow-model.v1.json", "supply-chain.workflow-model.v1.json"):
            path = generated / name
            try:
                json.loads(path.read_text(encoding="utf-8"))
                print(f"Workflow JSON valid: {name}")
            except Exception as exc:
                print(f"FAIL workflow JSON {name}: {exc}")
                failed = True
    return 1 if failed else 0

if __name__ == "__main__": raise SystemExit(main())
