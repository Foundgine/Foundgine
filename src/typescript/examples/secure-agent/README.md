# Secure agent sample (TypeScript)

Demonstrates MCP capability discovery and a server-authorized semantic read through
`@foundgine/typescript`.

## Run

From this directory:

```sh
npm install
npm install @foundgine/typescript
FOUNDGINE_BASE_URL=https://your-foundgine-host.example \
FOUNDGINE_TOKEN='your-user-token' \
FOUNDGINE_ROOT_ENTITY=Customer FOUNDGINE_SELECT_FIELD=Name \
node secure-agent.mjs
```

The entity and field are illustrative; use names exposed by your host. This sample is
read-only and does not treat capability discovery as an authorization decision.
