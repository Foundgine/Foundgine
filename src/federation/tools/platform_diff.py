#!/usr/bin/env python3
"""Run the platform-rule negative cases through the Python reference and the Java (and optionally C#) loaders and require identical error lines.

Each case edits a copy of the definitions as text, then compares the ordered `[code] path: message` lines that
platform_check.py's reference validator reports with those the loader prints when it refuses to load.

usage: platform_diff.py --java-classes DIR [--csharp-dll federation.dll] [--definitions DIR]   Exit status 1 on any difference.
"""

import argparse, pathlib, re, shutil, subprocess, sys, tempfile

HERE = pathlib.Path(__file__).resolve()
sys.path.insert(0, str(HERE.parent))
import definition_sets  # noqa: E402
import platform_check  # noqa: E402

LINE = re.compile(r"^\[[a-z-]+\] .*$")
ASK = ["ask", None, "--caller", "analyst", "--as-of", "2026-12-11", "Show me customers"]


def edit(path, old, new):
    text = path.read_text(encoding="utf-8")
    assert old in text, f"{path.name}: {old!r} not found"
    path.write_text(text.replace(old, new, 1), encoding="utf-8")


CASES = {
    "baseline": lambda d: None,
    "model without type": lambda d: edit(
        d / "domains/crm/model.yaml", "  type: atomic\n", ""
    ),
    "model without ownership": lambda d: edit(
        d / "domains/crm/model.yaml", "  ownership: {service: crm-api}\n", ""
    ),
    "owner is not a service": lambda d: edit(
        d / "domains/crm/model.yaml", "service: crm-api", "service: nobody-api"
    ),
    "owner differs from owns list": lambda d: edit(
        d / "domains/crm/model.yaml", "service: crm-api", "service: finance-api"
    ),
    "service owns unknown model": lambda d: edit(
        d / "integration/services.yaml",
        "owns: [Customer@v1]",
        "owns: [Customer@v1, Ghost@v1]",
    ),
    "shared persistence asset": lambda d: edit(
        d / "integration/services.yaml",
        "asset: finance-postgres",
        "asset: crm-postgres",
    ),
    "shared dbcontext": lambda d: edit(
        d / "integration/services.yaml",
        "dbContext: FinanceDbContext",
        "dbContext: CrmDbContext",
    ),
    "duplicate service id": lambda d: edit(
        d / "integration/services.yaml", "id: finance-api", "id: crm-api"
    ),
    "model missing from owns": lambda d: edit(
        d / "integration/services.yaml", "owns: [Customer@v1]", "owns: []"
    ),
    "wrong events topic": lambda d: edit(
        d / "integration/services.yaml",
        "topic: foundgine.api.crm-api.events",
        "topic: foundgine.api.crm.events",
    ),
    "wrong runtime topic": lambda d: edit(
        d / "integration/services.yaml",
        "runtimeTopic: foundgine.api.crm-api.runtime",
        "runtimeTopic: foundgine.api.crm-api.rt",
    ),
    "duplicate subscription": lambda d: edit(
        d / "integration/services.yaml",
        "  - { model: Requester@v1, from: support-api, consumerGroup: customer-health-api }\n",
        "  - { model: Requester@v1, from: support-api, consumerGroup: customer-health-api }\n  - { model: Customer@v1, from: crm-api }\n",
    ),
    "subscription from an unknown service": lambda d: edit(
        d / "integration/services.yaml",
        "model: Customer@v1, from: crm-api",
        "model: Customer@v1, from: ghost-api",
    ),
    "subscription from self": lambda d: edit(
        d / "integration/services.yaml",
        "model: Customer@v1, from: crm-api",
        "model: Customer@v1, from: customer-health-api",
    ),
    "subscription source is not the owner": lambda d: edit(
        d / "integration/services.yaml",
        "model: Customer@v1, from: crm-api",
        "model: Customer@v1, from: finance-api",
    ),
    "composition of a model the service does not own": lambda d: edit(
        d / "integration/services.yaml",
        "    model: CustomerHealth@v1\n",
        "    model: Customer@v1\n",
    ),
    "enabled reconciliation without interval": lambda d: edit(
        d / "integration/services.yaml",
        "reconciliation: { enabled: true, interval: 15m }",
        "reconciliation: { enabled: true }",
    ),
    "part that is not subscribed": lambda d: edit(
        d / "integration/services.yaml",
        "  - { model: Requester@v1, from: support-api, consumerGroup: customer-health-api }\n",
        "",
    ),
    "part join property that does not exist": lambda d: edit(
        d / "integration/services.yaml",
        "joinProperty: CustomerNumber }\n    - { model: BillingAccount",
        "joinProperty: Nope }\n    - { model: BillingAccount",
    ),
    "no required part": lambda d: (
        edit(
            d / "integration/services.yaml",
            "joinProperty: CustomerNumber }\n    - { model: Bill",
            "joinProperty: CustomerNumber, required: false }\n    - { model: Bill",
        )
        or edit(
            d / "integration/services.yaml",
            "model: BillingAccount@v1, joinProperty: CustomerNumber }",
            "model: BillingAccount@v1, joinProperty: CustomerNumber, required: false }",
        )
    ),
    "composition parts without an inbox": lambda d: edit(
        d / "integration/services.yaml", ", inbox: { table: customer_health_inbox }", ""
    ),
    "cache key with an unknown placeholder": lambda d: edit(
        d / "integration/services.yaml",
        "  runtimeTopic: foundgine.api.crm-api.runtime\n",
        '  runtimeTopic: foundgine.api.crm-api.runtime\n  cache: { provider: redis, strategy: refresh-after-commit, key: "foundgine:{id}:{tenant}" }\n',
    ),
    "cache key without id": lambda d: edit(
        d / "integration/services.yaml",
        "  runtimeTopic: foundgine.api.crm-api.runtime\n",
        '  runtimeTopic: foundgine.api.crm-api.runtime\n  cache: { provider: redis, strategy: refresh-after-commit, key: "foundgine:{service}" }\n',
    ),
    "property references an unknown model": lambda d: edit(
        d / "domains/crm/model.yaml",
        "{ name: CustomerNumber, type: string }",
        "{ name: CustomerNumber, type: string, references: Ghost@v1 }",
    ),
    "service captured twice": lambda d: edit(
        d / "integration/capture.yaml",
        "  - { service: finance-api,",
        "  - { service: crm-api, outboxTable: crm_outbox_2 }\n  - { service: finance-api,",
    ),
    "captured service is unknown": lambda d: edit(
        d / "integration/capture.yaml", "service: crm-api", "service: ghost-api"
    ),
    "captured service publishes nothing": lambda d: edit(
        d / "integration/services.yaml",
        "  events: { topic: foundgine.api.crm-api.events, publishing: transactional-outbox }\n",
        "",
    ),
    "two services share an outbox table": lambda d: edit(
        d / "integration/capture.yaml",
        "outboxTable: finance_outbox",
        "outboxTable: crm_outbox",
    ),
    "outbox table is the inbox table": lambda d: edit(
        d / "integration/capture.yaml",
        "outboxTable: customer_health_outbox",
        "outboxTable: customer_health_inbox",
    ),
    "service without a captured outbox": lambda d: edit(
        d / "integration/capture.yaml",
        "  - { service: crm-api, outboxTable: crm_outbox }\n",
        "",
    ),
    "composition cycle": lambda d: edit(
        d / "integration/services.yaml",
        "  runtimeTopic: foundgine.api.crm-api.runtime\n",
        "  runtimeTopic: foundgine.api.crm-api.runtime\n  subscriptions:\n  - { model: CustomerHealth@v1, from: customer-health-api }\n  composition: { model: Customer@v1 }\n",
    ),
}


def lines(text):
    return [l.strip() for l in text.splitlines() if LINE.match(l.strip())]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--definitions", default=str(definition_sets.default_definitions()))
    ap.add_argument("--java-classes", required=True)
    ap.add_argument("--csharp-dll")
    args = ap.parse_args()
    source = pathlib.Path(args.definitions)
    failures = 0
    for label, change in CASES.items():
        with tempfile.TemporaryDirectory() as tmp:
            d = pathlib.Path(tmp) / "d"
            shutil.copytree(source, d)
            change(d)
            expected = platform_check.check(platform_check.load(d))
            runners = {
                "java": [
                    "java",
                    "-cp",
                    args.java_classes,
                    "com.foundgine.federation.FederationCli",
                ]
            }
            if args.csharp_dll:
                runners["csharp"] = ["dotnet", args.csharp_dll]
            before = failures
            for name, cmd in runners.items():
                run = subprocess.run(
                    cmd + [a or str(d) for a in ASK], capture_output=True, text=True
                )
                got = lines(run.stdout + run.stderr)
                if got != expected:
                    failures += 1
                    print(f"CASE {label} [{name}]: expected {expected} but got {got}")
            print(
                f"{'ok  ' if failures == before else 'FAIL'} {label}: {len(expected)} error line(s)"
            )
    print(f"{len(CASES)} cases, {failures} difference(s)")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
