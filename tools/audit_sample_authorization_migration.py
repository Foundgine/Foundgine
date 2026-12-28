#!/usr/bin/env python3
"""Audit sample authorization declarations and legacy policy wiring.

This is deliberately an inventory/guardrail, not a security verifier: it does
not infer that a sample is secure merely because it contains generated auth.
It reports source files and wiring markers so migration work can be reviewed.
"""

from __future__ import annotations
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SAMPLE_ROOTS = [ROOT / "src" / "csharp" / "samples", ROOT / "src" / "java" / "samples"]
PATTERNS = {
    "generated_declaration": (
        "GeneratedShopAuthorizationDeclaration",
        "GeneratedGrantAuthorizationDeclaration",
    ),
    "fluent_authorization_source": (
        "model.Authorization<",
        ".authorization(",
        "authorization(",
        "authorizationModel",
    ),
    "legacy_policy_or_authorizer": (
        "ConfiguredSemanticAuthorizationPolicy",
        "ICapabilityAuthorizer",
        "AllowAllSemanticAuthorizationPolicy",
        "addEntityRule",
        ".addEntityRule(",
    ),
    "claim_or_predicate_security": (
        "TenantPredicate",
        "tenantPredicate",
        "warehouse",
        "CustomerId",
        "customer_id",
        "allowedWarehouses",
    ),
}


def files_under(root: Path):
    for path in root.rglob("*"):
        if path.is_file() and path.suffix in {
            ".cs",
            ".java",
            ".md",
            ".xml",
            ".csproj",
            ".json",
        }:
            if any(part in {"bin", "obj", "target", ".git"} for part in path.parts):
                continue
            yield path


def main() -> int:
    rows = []
    for root in SAMPLE_ROOTS:
        if not root.exists():
            continue
        for project_file in sorted([*root.rglob("*.csproj"), *root.rglob("pom.xml")]):
            project_dir = project_file.parent
            scanned = [p for p in files_under(project_dir)]
            text_by_file = {}
            for path in scanned:
                try:
                    text_by_file[path] = path.read_text(
                        encoding="utf-8", errors="ignore"
                    )
                except OSError:
                    pass
            hits = {}
            for label, needles in PATTERNS.items():
                hits[label] = [
                    str(path.relative_to(ROOT))
                    for path, content in text_by_file.items()
                    if any(needle in content for needle in needles)
                ]
            rows.append(
                {
                    "project": str(project_dir.relative_to(ROOT)),
                    "build_descriptor": str(project_file.relative_to(ROOT)),
                    "generated_declaration_present": bool(
                        hits["generated_declaration"]
                    ),
                    "fluent_authorization_source_present": bool(
                        hits["fluent_authorization_source"]
                    ),
                    "legacy_policy_or_authorizer_present": bool(
                        hits["legacy_policy_or_authorizer"]
                    ),
                    "claim_or_predicate_security_present": bool(
                        hits["claim_or_predicate_security"]
                    ),
                    "evidence": hits,
                }
            )
    output = {
        "schema_version": 1,
        "purpose": "source-level migration inventory; not a proof of runtime authorization",
        "project_count": len(rows),
        "projects": rows,
    }
    print(json.dumps(output, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
