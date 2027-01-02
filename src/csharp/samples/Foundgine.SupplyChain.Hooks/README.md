# Supply Chain end to end: one order, from question to cancellation

Start here to see what Foundgine does. You describe the business in YAML; codegen writes the C#; every question and
change goes through the same checks. No hand-written C#.

![How a request flows](e2e.png)

| What | Where | Written by |
|---|---|---|
| Objects, aliases, relationships, permissions | [`simple.yaml`](../../../../codegen/input/supply-chain-simple/definitions/simple.yaml) | you |
| Business rules | [`rules.yaml`](../../../../codegen/input/supply-chain-simple/definitions/rules.yaml) | you |
| The story: one order in ten steps | [`story.yaml`](../../tests/Foundgine.SupplyChain.Hooks.Tests/story.yaml) | you |
| Data and tests | [`tests.yaml`](../../tests/Foundgine.SupplyChain.Hooks.Tests/tests.yaml) | you |
| Hooks, handler, wiring, test harness | `Generated/` here and in the test project | codegen |
| C# models | [`../Foundgine.SupplyChain.Simple.Yaml/Generated`](../Foundgine.SupplyChain.Simple.Yaml/Generated) | codegen |

## Run it

From the repository root (.NET 10, Python 3 with PyYAML):

```sh
python codegen/generate.py --only supply-chain-simple
dotnet test src/csharp/tests/Foundgine.SupplyChain.Hooks.Tests --logger "console;verbosity=detailed"
```

The `Story` test prints each step and what came back.

## What happens to a request

1. **Who is asking** comes from sign-in, never from the request.
2. **Words** are matched to the business definition: "Client" is Customer, "Purchase" is Order.
3. **Permissions** decide which objects, fields and company rows this caller may use.
4. **Rules** (the generated hooks) can refuse a change, with a code and a message.
5. **Execution** reads or writes. Conditions such as "only while Pending" are part of the write.

Change the generated code through `codegen/templates/hooks/`.

## Limits

- Requests are structured (JSON or YAML) in business words. This sample does not turn free text into requests.
- Storage is in memory and the callers are stand-ins for a real sign-in. For a PostgreSQL host, see
  [Supply Chain Simple](../Foundgine.SupplyChain.Simple.Yaml).
- The rule words are listed at the top of `rules.yaml`. A new kind of rule is added to `codegen/generate_hooks.py`.
- `rules.yaml` is read by codegen only. It is not part of the library's YAML schema.
- A hook can reject a change but cannot alter it, so this sample does not copy prices or work out totals.
- The order-line check reads first and writes second; with a real database, enforce it there too.
