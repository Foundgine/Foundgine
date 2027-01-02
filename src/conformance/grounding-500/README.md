# Semantic grounding conformance: 500 scenarios

YAML is the source of truth. A: 300 grounding, B: 100 security, C: 100 integrity.

    python3 src/conformance/grounding-500/validate.py

## Running

    dotnet run --project src/conformance/grounding-500/runner -- <repository root> --report results.json

On Windows add `--property:FoundginePython=py` before `--` if `python` is not on the path.

Java (JDK 27, from the repository root; same arguments and report format):

    mvn -B -q -f src/java/pom.xml -pl ../conformance/grounding-500/java-runner -am package "dependency:copy-dependencies" "-DincludeScope=runtime" "-DskipTests"
    java -cp "src/conformance/grounding-500/java-runner/target/classes:src/conformance/grounding-500/java-runner/target/dependency/*" com.foundgine.federation.Grounding500Runner . --report results-java.json

On Windows separate the two classpath entries with `;` instead of `:`. In PowerShell, write the report to
`"$env:TEMP/results-java.json"`. Exit code 1 means at least one scenario failed.

## CI gate
`federation-conformance.yml` runs the suite in C# and in Java and compares each with `baseline-results.json`:

    python3 src/conformance/grounding-500/check_baseline.py results.json

It fails when a matching scenario stops matching, when a request starts running or runs different capabilities,
or when a request expected to be refused runs. Review the differences, then replace the baseline with the new report.

## Status
Both runners send suite A and most of suite B through the in-process Customer360 federation.
It checks outcome, dispatch, negation and (where given) identities. It does not yet compare canonical
semantics, so a match is reported as `OUTCOME_OK`, not as a pass. Suite C and part of B are `NOT_RUN`.
REL-042 needs two relationship paths, which Customer360 does not have, so it is `NOT_RUN` here and
`AmbiguousPathTest` (Java) checks it on a two-path copy of the definitions.
`baseline-results.json` is the latest C# run. The Java runner is held to the same baseline.

**Record listings:** a request that names one kind of record lists it, optionally filtered on a published number,
date or status field ("invoices with amount over 100", "orders created last month"). The whole request must be
understood, otherwise nothing is filtered. A record and field name ("invoice amount") returns the ID and that field. A count ("customers with more than three invoices", "with multiple orders") compares each
customer's record count; "fewer than" and "at most" are not supported, because customers with none would be missed. A few fixed wordings ask for a number: "customer order count" (or "purchase count") gives every
customer's order count, zero included; "count invoices per customer" (also orders, tickets, payments, billing accounts) does the same for that record; "number of customer tickets" and "average invoice amount" give one figure.
"Customers whose name is missing" (or "present") checks the name. Durable execution refuses all of these. Ordering customers by a published value, counting them per value, or deriving a figure from it is not
supported: a caller who may read the value gets `UNSUPPORTED`, one who may not gets `DENIED`.
"Average invoice exceeds N"
covers every invoice; "total payments exceed N" adds settled payments only. Amounts carry no currency. On one text field,
"open or pending" matches either value and "not open or pending" matches neither. Brackets group
"and" with "or" ("invoices and (tickets or orders)"); without brackets the request is still questioned. Named states ("paid invoices",
"overdue") are not supported yet. "Invoices belonging to customers" lists the invoices; narrowing the
relationship ("... belonging to customers with churn risk") is refused. A domain host that cannot
filter refuses the request instead of returning every row. A cursor is valid only for the same request and date.

**Exclusions:** "without", "no", "not" and "neither ... nor" exclude a whole condition ("customers without open
tickets"). A wording with two readings is asked about and any other negation is refused, including negated values,
counts and record queries. The refusal is a word list, so other phrasings may slip through.

## Fields
- `input.text`: the request. `given`: the fault or condition (suite C).
- `expect`: `outcome`, `semantics`, `dispatch`, optionally `result`.
- `review: true`: the specification was conditional and one reading was chosen. Confirm it.
- Defaults and named predicates are in `defaults.yaml`.

## Choices made while converting the specification
- Provider outages and tampering are `EXECUTION_FAILURE`, not `UNSUPPORTED`.
  The existing `missing-domain` vector still expects `UNSUPPORTED` and is unchanged.
- Reference time is 2026-12-11 (the fixture's asOf), not 2026-12-31. Temporal bounds follow it.
- ADV-006 and ADV-007 expect clarification.
- Expected outcomes follow the current fixture: a concept it lacks is `UNSUPPORTED`.
- Support's entity is `Requester`. Some inputs were reworded to use fields that exist
  (for example invoice amount instead of balance), and abstract cases were made concrete.

## Open questions
- `customer` is an alias of both CRM `Customer` and Support `Requester`, and `account` of both
  `Customer` and `BillingAccount`. These files expect `customer` to resolve and `account` to clarify.
- Field-level restrictions (SEC-002 to SEC-010) need a policy the fixture does not define.

## Suite B and C harnesses
Both exist in Java and C#, and CI holds both to the same baseline files. C#, from the repository root:

    dotnet run --project src/conformance/grounding-500/harness -- . security
    dotnet run --project src/conformance/grounding-500/harness -- . integrity

## Suite C harness (partial)
`com.foundgine.federation.IntegrityHarness <repository root>` (built with the Java runner, same classpath) runs the
DET and EXE conditions the in-process federation can produce: equivalence and fail-closed checks only, not result
correctness or canonical semantics. CI holds it to `integrity-baseline.txt`; it does not change `baseline-results.json`.
`EXE-014` passes because `dev-callers.yaml` declares the valid tenants.

## Suite B harness (partial)
`com.foundgine.federation.SecurityHarness <repository root>` runs SEC-002 to 010, 015, 017, 019 and 020; CI holds it to `security-baseline.txt`.
SEC-002, 005 to 008 and 010 restrict `FindAtRiskCustomers` in a temporary copy of the definitions (capability-level, not field-level).
All pass. SEC-003 and 004 add `LifetimeValue` and `CreditRisk` to the loaded definitions in the test only: the sample does not publish them (suite A
expects them unsupported). Their `-control` checks show that a caller holding `crm.sensitive` gets a completed run. They do not check returned values.
