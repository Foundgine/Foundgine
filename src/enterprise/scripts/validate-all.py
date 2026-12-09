#!/usr/bin/env python3
"""Run the enterprise contract fixtures, YAML vocabulary generation check and composition validation."""
import pathlib
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent
CHECKS = ("compile-enterprise-yaml.py", "validate-contracts.py", "semantic-vocabulary.py", "workflow-codegen/generate.py")


def main():
    for script in CHECKS:
        print(f"\n== {script}", flush=True)
        args = [sys.executable, str(ROOT / script)]
        if script in ("compile-enterprise-yaml.py", "workflow-codegen/generate.py"):
            args.append("--check")
        result = subprocess.run(args, cwd=ROOT.parent)
        if result.returncode:
            return result.returncode
    print("\nALL_CONTRACTS_VALID", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
