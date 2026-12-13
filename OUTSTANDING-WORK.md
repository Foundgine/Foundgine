# Outstanding work — current archive baseline (2026-12-13)

The authoritative 17-area scope, verified baseline checks, implementation sequence and acceptance gates are maintained in [`IMPLEMENTATION-PLAN-enterprise-platform.md`](IMPLEMENTATION-PLAN-enterprise-platform.md). This file is intentionally a short status pointer; do not use the archived checkpoint log as evidence that the current archive contains those files or that its SDK-dependent builds passed.

## Canonical IR v1 (area 1, in progress)

Python, C# and Java builders exist ([`docs/architecture/canonical-ir-v1.md`](docs/architecture/canonical-ir-v1.md)). All 10 golden
cases match in Python and Java (JUnit, JDK 21). The C# builder matches them when fed the Python-normalized documents; its xUnit
test, which goes through the C# YAML compiler, has not been run (no NuGet access).

## Current hard blockers

- The supplied ZIP contains no `.git` metadata; branch and commit identity cannot be established.
- .NET SDK, Maven, JDK 27 and Docker are unavailable in the current execution environment.
- `src/enterprise` is empty in the supplied archive. The federation CRM/Finance/Support sample is not the requested standalone CRM/ERP implementation.
- The current Finance domain has no Payment model or payment-allocation facts; outstanding/overdue measures currently sum open invoice amounts.
- The federation sync module has transport ports and in-memory transports, but no concrete Kafka client adapter was found in the inspected modules.
- Redis distributed cache/invalidation consistency and live infrastructure verification remain outstanding.
- Platform Python tests pass when run module-by-module; two enterprise bridge tests are skipped because CRM/ERP source fixtures are absent.

## Verification rule

Only record a build, test, integration or CI gate as passed when its actual command ran successfully against the intended SDK/runtime and dependencies. Source inspection, generated-file freshness and reduced offline harnesses must be reported separately.
