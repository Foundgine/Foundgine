# Customer360 mutation test

Onboarding a customer across CRM, finance and support. Cases are in `cases.json`.

```powershell
powershell -ExecutionPolicy Bypass -File .\run-whole-test.ps1 -Repeats 5        # read questions and mutations
powershell -ExecutionPolicy Bypass -File .\run-customer360-mutations.ps1 -SkipLlm
```

| Approach | Track | What it is |
| --- | --- | --- |
| foundgine-named | execution | The declared `OnboardCustomer` mutation |
| foundgine-open | execution | An open intent composed by code |
| web-api | execution | Hand-written API with validation, permissions, idempotency and compensation |
| foundgine-phrases | intent | `OnboardCustomer` chosen by phrase matching, no model |
| ai-foundgine-open | intent | A model composes the open intent; Foundgine validates and runs it |
| ai-web-api | intent | A model calls the hand-written API as one tool |
| maf-agent | intent | One agent with create and delete tools |
| maf-workflow | intent | CRM, finance and support specialists, then a coordinator |

With `-SkipJava` left off, the four approaches that call no model also run in Java (`java/MutationBench.java`, JDK 21) on the
same cases and plan, and `csharp-java.md` puts the times side by side. The model approaches and the read test are C# only.

A case is correct when the store ends as expected **and** the reply says truthfully what happened.

## Limits

- The store is in memory. There is no network, database or Temporal, so crash recovery is not tested and Temporal's
  retries do not happen. Times of approaches without a model are processing time only.
- One tenant; cross-tenant access is not tested here.
- One mutation, create only. 13 execution and 12 intent cases.
- The test sentences were written by the same author as the Foundgine phrases' test. Have someone else add their own
  before publishing anything.
- `foundgine-open` and `ai-foundgine-open` do not enforce the links that `OnboardCustomer` declares; the composer chooses them.
- The AI approaches have been type-checked against stand-ins for their packages, not built against the real ones or run.

The approaches that call no model are warmed up for 10,000 untimed rounds in both languages (`-Warmup N` or `--warmup N`).
The reports show each approach's first call separately. All approaches share one process per language, so the first one to
run also carries that process's startup: do not compare first-call times between approaches.
