# Secure agent sample (WebAssembly)

A Node.js host example using the Rust/WebAssembly SDK. The WebAssembly module provides
the transport client; the Foundgine .NET/Java host remains responsible for semantic
resolution and authorization.

## Build and run

Build the SDK first from `src/wasm/` using the instructions in its README (Rust target,
`wasm-bindgen-cli` 0.2.92, then `npm run build`). Then from this directory:

```sh
npm install
npm install @foundgine/wasm
FOUNDGINE_BASE_URL=https://your-foundgine-host.example \
FOUNDGINE_TOKEN='your-user-token' \
FOUNDGINE_ROOT_ENTITY=Customer FOUNDGINE_SELECT_FIELD=Name \
node secure-agent.mjs
```

The entity and field are illustrative; use names exposed by your host. This sample is
read-only and does not treat capability discovery as an authorization decision.
