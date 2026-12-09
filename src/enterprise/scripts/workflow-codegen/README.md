# Temporal workflow plans: validation, IR and interpreter

Canonical workflow plans live only in `crm/definition/workflows.yaml` and `erp/definition/workflows.yaml` (root file with an
`include:` list) and `workflows/<name>.yaml` beside them. The contract is `docs/workflow-execution-contract.md`.

```sh
pip install -r scripts/workflow-codegen/requirements.txt
python3 scripts/workflow-codegen/generate.py            # validate and write generated/workflow-ir.v1.json
python3 scripts/workflow-codegen/generate.py --check    # CI drift check
python3 -m unittest discover -s tests/workflow-codegen -v
```

`generate.py` validates every plan and emits `generated/workflow-ir.v1.json` (native plans, normalized). Deferred plans have no
generated output. `compile-enterprise-yaml.py` reads the same include layout but does not write it.

Modules: `planio.py` (include loader and fingerprint), `expr.py` (expression validator), `plan_ir.py` (validation and IR).

## Interpreter and conformance

`temporal/workflows/src/main/java/com/enterprise/orchestration/plan/` is the SDK-free Java interpreter behind the `PlanRuntime`
port. `contracts/workflow-conformance/*.json` are the shared vectors (real-plan scenarios mirroring the handwritten Temporal
tests, plus synthetic plans and expression semantics). Run without Maven:

```sh
java -m jdk.compiler/com.sun.tools.javac.Main -d /tmp/core temporal/workflows/src/main/java/com/enterprise/orchestration/plan/*.java
java -m jdk.compiler/com.sun.tools.javac.Main -cp /tmp/core -d /tmp/test temporal/workflows/src/test/java/com/enterprise/orchestration/plan/{SimulatedRuntime,PlanConformance}.java
java -cp /tmp/core:/tmp/test com.enterprise.orchestration.plan.PlanConformance generated/workflow-ir.v1.json contracts/workflow-conformance
```

Maven runs the same vectors as `PlanConformanceTest`.

## Parity gate

This is not yet a generated Temporal runtime. `implementation: handwritten-parity-required` is deliberate: the handwritten C#
and Java workflows stay registered and authoritative. A handwritten implementation may be removed only after its generated
counterpart passes the same behavioural tests (signal ordering, timeout boundaries, retry classification, compensation,
cancellation, query state) in `TestWorkflowEnvironment` and the C# test environment, and the Java and C# interpreters pass
identical conformance vectors. Remaining checkpoints: Temporal runtime adapter and generated Java interfaces/implementations,
handwritten-vs-generated parity tests, then the C# port.
