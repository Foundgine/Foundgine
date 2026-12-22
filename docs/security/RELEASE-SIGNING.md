# Release signing and provenance

What each published package carries, and how a consumer can check it. Releases are built and published only by the tag-triggered jobs in `.github/workflows` (`v*` tags), after the test and security gates pass.

| Registry | Package | What is attached | How to check |
|---|---|---|---|
| Maven Central | `io.foundgine:*` (Java) | GPG signature (`.asc`) on every artifact, made in `java-build.yml` (`publish-maven`) with the project signing key | `gpg --verify <artifact>.jar.asc <artifact>.jar` with the project's public key. Central rejects unsigned artifacts |
| PyPI | `foundgine` | Sigstore attestation (PEP 740) from PyPI trusted publishing, `attestations: true` in `python-build.yml` | The file's page on PyPI shows the publisher and attestation; verify with the `pypi-attestations` tool against `Foundgine/Foundgine` |
| npm | `@foundgine/typescript`, `@foundgine/wasm` | npm provenance (Sigstore) from `npm publish --provenance` with OIDC trusted publishing | `npm audit signatures` in a project that installs the package |
| NuGet | `Foundgine.Core`, `.Runtime`, `.Providers`, `.Extensions` | nuget.org applies its repository signature. The packages carry no author signature and no build attestation yet | `dotnet nuget verify <package>.nupkg` shows the repository signature |

Publishing uses short-lived OIDC credentials (`id-token: write`) for PyPI, npm and NuGet. Maven Central uses a token and the GPG key from the `production` environment.

## GitHub source releases

The manually dispatched workflow `.github/workflows/signed-source-release.yml` creates a source archive from an existing semantic-version tag, verifies that the tag is reachable from `main` and that every required build, security, generated-file, and CodeQL check has passed, generates a keyless Sigstore/SLSA provenance bundle with GitHub OIDC, and attaches the archive, the `.sigstore.json` verification bundle, and the extracted DSSE in-toto envelope (`.intoto.jsonl`) to the GitHub Release. The JSON Lines file is the actual envelope extracted from the signed bundle, not a renamed or fabricated provenance document.

Run it only after the build, test, and security workflows for the tag have passed: **Actions → Signed source release → Run workflow**, then enter the exact tag (for example `v3.4.10`). It does not publish NuGet, Maven, npm, PyPI, or container packages; those remain governed by their existing release pipelines.

Verify a downloaded source archive and bundle with the Sigstore Cosign CLI:

```bash
cosign verify-blob \
  --bundle Foundgine-v3.4.10.sigstore.json \
  --certificate-identity-regexp '^https://github.com/Foundgine/Foundgine/.github/workflows/signed-source-release.yml@refs/heads/.+$' \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com \
  Foundgine-v3.4.10-source.tar.gz
```

The identity policy above should be narrowed to the exact workflow ref used for the release if the release process is restricted to a fixed branch. The `.sigstore.json` file is the complete Sigstore verification bundle; `.intoto.jsonl` contains its actual DSSE envelope for tooling that consumes in-toto JSON Lines.

## Not done yet

- **NuGet author signing** needs a code-signing certificate from a CA that nuget.org trusts; a self-signed certificate is not accepted.
- **Build provenance for NuGet and Maven artifacts** (GitHub artifact attestations, `actions/attest-build-provenance`) is not set up. When adding it, pin the action by commit SHA like every other action here.
- **Publishing the Maven signing key's fingerprint** (here and in `SECURITY.md`) lets consumers check it against more than a keyserver.

## Fuzzing

- `src/python/tests/test_sse_properties.py` runs Hypothesis property tests against the SSE parser in CI: no exceptions on arbitrary text, identical events however a stream is chunked (text or UTF-8 bytes, down to one character at a time), and invariants on `retry_ms` and `last_event_id`.
- The live MCP protocol fuzz jobs (`security-live-mcp-fuzz`, `java-security-live-mcp-fuzz`) and the OWASP ZAP baseline scan (`security.yml`) exercise the servers.
- `Foundgine.Security.Tests` includes FsCheck.Xunit properties that generate hostile semantic graphs and verify denied entities and fields do not cross the authorization-to-planning boundary. The deterministic 1,000-case harness remains as a reproducible regression test.
