# Agent token economics: work in the service versus work in the agent

## The principle

An AI agent is billed by the token for everything that passes through its context: the tool definitions it is given, every argument it writes, and every result it reads, repeated on each turn of the loop. Work that a service does *inside* a single call is different. Resolving relationships, filtering, checking authorization, validating a mutation and applying it use the service's compute. None of that work, and none of its intermediate rows, enters the model's context.

Foundgine is built around that split. The agent expresses one semantic intent (a capability call, a graph read or a mutation) and the service plans, authorizes and executes it. A conventional tool surface instead exposes several narrow tools, so the agent itself orchestrates the steps and reads each intermediate result.

!!! note "Design property, not measured"
    That the work moves into the service is how Foundgine is designed. What the benchmarks measure is the *effect on the agent*: how many tool calls it makes and how much estimated context passes through it. They do not price service-side compute.

## What the benchmarks measured

The table compares the conventional agent flow with the Foundgine flow in each run of the [agent benchmark](https://foundgine.io/agent-benchmark/#token-economics). Tool calls are per task. Context is the benchmark's estimated agent-facing tool payload per logical operation; a batch call that carries several operations is divided by the number of operations before it is compared.

| Run | Scenario | Tool calls per task | Context @ 10 customers | @ 100 | @ 1,000 | @ 10,000 |
| --- | --- | --- | --- | --- | --- | --- |
| Run 1 | Customer exposure review, graph read + mutation | 7 → 4 (43% fewer) | 46% less | 47% less | 8% less | 9% less |
| Run 2 | Stateful remediation scenario | 9 → 6 (33% fewer) | 51% less | 34% less | 4% less | 4% less |
| Run 3 | Customer exposure review, repeat harness | 7 → 4 (43% fewer) | 46% less | 47% less | 8% less | 9% less |
| Run 4 | MCP + Foundgine vs GraphQL + Hot Chocolate + EF Core | 6 → 1 (83% fewer) | 87% less | 87% less | 51% less | 49% less |
| Run 5 | High-assurance TransferFunds, single transfer vs UNNEST batch | 1 → 1 | 125% more | 132% more | 133% more | 131% more |
| Run 5b | Same client: 8 individual calls vs 1 batch call | 8 → 1 (88% fewer) | 117% more | 126% more | 124% more | 125% more |

Source: `docs-site/assets/agent-benchmark/token-summary.json`, produced by `src/csharp/benchmarks/AgentEndToEnd/scripts/build-token-summary.py` from the published run aggregates (5 December 2026 artifacts). Re-run the script after publishing new aggregates.

## How to read it

- **Tool calls fall in every run that has a multi-step conventional flow:** 43% fewer in Runs 1 and 3, 33% in Run 2, 83% in Run 4 and 88% in Run 5b. In Run 5 both sides make one call per transfer, so there is no reduction.
- **Context falls most when the conventional agent reads many intermediate rows.** Run 4 (one `foundgine_query` call against six GraphQL calls) shows 87% less estimated context at the 10- and 100-customer tiers.
- **The saving narrows at the larger tiers of Runs 1–3** (4–9% less at 1,000 and 10,000 customers) because both flows return similarly sized results there. Do not quote the small-tier figures as typical.
- **Runs 5 and 5b show more estimated context per operation for Foundgine, not less.** The Foundgine batch call carries a richer semantic payload than a single hand-written transfer call. The benefit in those runs is throughput and, in Run 5b, 8 calls reduced to 1. They are not evidence of token savings.

## Limits you must keep when quoting these numbers

1. **Estimated, not billed.** The context figures use a chars/4 heuristic over tool payloads in replay mode. They exclude model reasoning and response tokens and are not provider-reported usage. Real token counts need a live-mode run with provider usage reporting (see the [benchmark README](https://github.com/Foundgine/Foundgine/blob/main/src/csharp/benchmarks/AgentEndToEnd/README.md)).
2. **No dollar figure is measured.** Fewer agent tokens does not by itself prove a lower total cost, because the service does the work on infrastructure you pay for. `Run1/scripts/estimate_cost_savings.py` gives a *modeled* conversion at a price you supply; label any result from it as modeled.
3. **Compare within a run.** Absolute numbers differ between benchmark sessions and machines.
4. **Replay mode does not call a model.** Model-side behaviour, such as how many extra turns an agent takes to recover from a failed call, is not captured.

## Estimating your own saving

Measure your own workload rather than reusing these figures:

1. Run the conventional and the Foundgine flow against the same fixture in live mode so the provider reports input and output tokens.
2. Take `(conventional total tokens − Foundgine total tokens) / conventional total tokens` for the whole interaction.
3. Multiply the token difference by your provider's current price per million tokens and your expected call volume.
4. Subtract the extra service compute and operating cost, using your own measurements.

## Related pages

- [Why Foundgine?](why-foundgine.md)
- [AI agents, tool governance and MCP](agents-mcp.md)
- [Agent benchmark evidence](https://foundgine.io/agent-benchmark/)
