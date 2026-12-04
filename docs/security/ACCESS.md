# Access and privileges

Derived from the workflows in `.github/workflows`. Account settings are not visible in the source: the maintainer must
confirm each "to confirm" item. Never record secret values here.

| Asset | How publishing authenticates | Workflow environment | Holder | 2FA |
|---|---|---|---|---|
| GitHub repository and organization | Account login | n/a | Cristian Barragan | to confirm |
| NuGet | OIDC (`NuGet/login`) | `production` in `csharp-build.yml` | to confirm | to confirm |
| Maven Central | `MAVEN_USERNAME`, `MAVEN_CENTRAL_TOKEN`, `MAVEN_GPG_PRIVATE_KEY`, `MAVEN_GPG_PASSPHRASE` secrets | `production` in `java-build.yml` | to confirm | to confirm |
| PyPI | OIDC trusted publishing | `pypi` | to confirm | to confirm |
| npm (TypeScript, WebAssembly) | `id-token: write` publishing | none declared | to confirm | to confirm |
| Cloudflare (foundgine.io) | `wrangler deploy` | n/a | to confirm | to confirm |

Backup maintainer for security reports and releases: none recorded.

Review this table every six months and whenever access changes.
