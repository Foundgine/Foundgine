# Comparison.Performance

The `samples/Foundgine.Comparison` setup (same legacy schema, JWT, access rules and parity cases) turned into a benchmark
with realistic data: random, heavy-tailed relationship counts and at least 1000 rows per entity.

## Status (checkpointed)

| Checkpoint | Content | State |
|---|---|---|
| 1 | `db/schema.sql`, `tools/seed.py`, generated `db/seed.sql`, `docker-compose.yml` | done, loaded into PostgreSQL 16 and checked |
| 2 | `Foundgine.Shop` (fluent model, EF Core provider; GraphQL, REST, MCP) and `HotChocolate.Shop` (EF Core fluent configs; GraphQL, REST, MCP) | written, **not compiled** (no .NET SDK or NuGet access where it was written) |
| 3 | `tools/parity.py` (randomised, seeded, all three protocols); CoffeeBeanery moved to the fluent model with random seed; SupplyChain seed made random (1000+ rows per entity) | done as far as it can be without a build; see the notes in each benchmark README |

## Seed data

`python3 tools/seed.py [--seed N] [--customers 2000] [--products 1500] > db/seed.sql` is deterministic per seed.
Default seed: 2000 customers, 1500 products, 3225 orders, 8261 order lines. Customers have 0 to 12 orders
(737 have none) and orders have 1 to 8 lines. Products can sit on any number of lines. Order totals equal the sum of
their lines. `--seed` changes the whole shape, so a different seed gives a different random data set.

## Run

```bash
./run.sh            # seed, Postgres on :5434, Foundgine.Shop :5001, HotChocolate.Shop :5002, then the parity test
./run.sh 7 200      # parity seed 7, 200 random cases
```

REST routes (same contract in both apps): `GET /api/customers|products|orders|order-lines` with optional `id`, `customerId`, `status`, `orderId`, `limit`, `offset`; order lines are manager only. MCP: Foundgine exposes the generic `foundgine_query_semantic` tool, the baseline has one hand-written `query_*` tool per root.
