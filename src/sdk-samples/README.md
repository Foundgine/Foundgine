# Foundgine client SDK samples

Each sample is a small, read-only agent client showing the same integration pattern:

1. Resolve a caller-scoped bearer token.
2. Discover the MCP tools exposed to that caller.
3. Check that the semantic query tool is available.
4. Submit a structured read intent.
5. Treat a tool-level error as a result, separately from transport exceptions.

| SDK | Sample |
|---|---|
| Python | [`src/python/examples/secure-agent`](../python/examples/secure-agent/README.md) |
| TypeScript | [`src/typescript/examples/secure-agent`](../typescript/examples/secure-agent/README.md) |
| WebAssembly | [`src/wasm/examples/secure-agent`](../wasm/examples/secure-agent/README.md) |

The `Customer` / `Name` query is illustrative and must be changed to entity and field names
exposed by the target host. These SDKs are remote transport clients: they do not establish
identity, tenant scope or authorization. The server must independently authorize every call.
The examples intentionally do not include a mutation operation payload because operation
shapes are defined by the host's semantic model and must not be guessed.
