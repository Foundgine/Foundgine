# Release signing and provenance

What each published package carries, and how a consumer can check it. Releases are built and published only by the tag-triggered jobs in `.github/workflows` (`v*` tags), after the test and security gates pass.

| Registry | Package | What is attached | How to check |
|---|---|---|---|
| Maven Central | `io.foundgine:*` (Java) | GPG signature (`.asc`) on every artifact, made in `java-build.yml` (`publish-maven`) with the project signing key | `gpg --verify <artifact>.jar.asc <artifact>.jar` with the project's public key. Central rejects unsigned artifacts |
| PyPI | `foundgine` | Sigstore attestation (PEP 740) from PyPI trusted publishing, `attestations: true` in `python-build.yml` | The file's page on PyPI shows the publisher and attestation; verify with the `pypi-attestations` tool against `Foundgine/Foundgine` |
| npm | `@foundgine/typescript`, `@foundgine/wasm` | npm provenance (Sigstore) from `npm publish --provenance` with OIDC trusted publishing | `npm audit signatures` in a project that installs the package |
| NuGet | `Foundgine.Core`, `.Runtime`, `.Providers`, `.Extensions` | nuget.org applies its repository signature. The packages carry no author signature and no build attestation yet | `dotnet nuget verify <package>.nupkg` shows the repository signature |

Publishing uses short-lived OIDC credentials (`id-token: write`) for PyPI, npm and NuGet. Maven Central uses a token and the GPG key from the `production` environment.

## Not done yet

- **NuGet author signing** needs a code-signing certificate from a CA that nuget.org trusts; a self-signed certificate is not accepted.
- **Build provenance for NuGet and Maven artifacts** (GitHub artifact attestations, `actions/attest-build-provenance`) is not set up. When adding it, pin the action by commit SHA like every other action here.
- **Publishing the Maven signing key's fingerprint** (here and in `SECURITY.md`) lets consumers check it against more than a keyserver.

## Fuzzing

- `src/python/tests/test_sse_properties.py` runs Hypothesis property tests against the SSE parser in CI: no exceptions on arbitrary text, identical events however a stream is chunked (text or UTF-8 bytes, down to one character at a time), and invariants on `retry_ms` and `last_event_id`.
- The live MCP protocol fuzz jobs (`security-live-mcp-fuzz`, `java-security-live-mcp-fuzz`) and the OWASP ZAP baseline scan (`security.yml`) exercise the servers.
