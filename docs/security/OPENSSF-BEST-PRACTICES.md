# OpenSSF Best Practices badge: evidence for the "passing" level

Project page: <https://www.bestpractices.dev/projects/17650>. This file maps the questionnaire's criteria to where the evidence lives in the repository, so the answers and justification URLs can be kept current. Criterion names are those used on the form; check the live form, which can change.

Status: **Met** is shown by a file in this repository. **Confirm** needs a person to check something outside the repository (settings, history, intent).

## Basics

| Criterion | Status | Evidence |
|---|---|---|
| description_good, interact, contribution | Met | [README.md](../../README.md), [CONTRIBUTING.md](../../CONTRIBUTING.md) ("Submitting a contribution") |
| contribution_requirements | Met | CONTRIBUTING.md ("Requirements for acceptable contributions") |
| floss_license, floss_license_osi, license_location | Met | [LICENSE](../../LICENSE) (Apache-2.0) at the repository root |
| documentation_basics, documentation_interface | Met | [README.md](../../README.md), [docs/](..), module READMEs |
| sites_https | Confirm | Project site is www.foundgine.io (`CNAME`); confirm it is served over HTTPS only. GitHub URLs are HTTPS |
| discussion, english | Met | GitHub issues and pull requests, in English |
| maintained | Confirm | Active commits and releases; confirm the intent to keep maintaining |

## Change control

| Criterion | Status | Evidence |
|---|---|---|
| repo_public, repo_track, repo_interim, repo_distributed | Met | Public Git repository on GitHub |
| version_unique, version_tags | Met | Unique versions (3.4.x) and `v*` tags that drive the publish jobs in `csharp-build.yml`, `java-build.yml`, `python-build.yml`, `typescript-build.yml`, `wasm-build.yml` |
| version_semver | Met (suggested) | Major.minor.patch versions; state the policy in release notes if you want a justification link |
| release_notes | Met | [CHANGELOG.md](../../CHANGELOG.md), one section per release |
| release_notes_vulns | Met | CHANGELOG entries name the CVE, GHSA or RUSTSEC id of each fixed vulnerability (rule in CONTRIBUTING.md; see the "Security: dependency advisories" entry); [vulnerability response](VULNERABILITY-RESPONSE.md) step 4 and 5 |

## Reporting

| Criterion | Status | Evidence |
|---|---|---|
| report_process, report_tracker | Met | `.github/ISSUE_TEMPLATE/` and GitHub issues |
| report_responses, enhancement_responses | Confirm | The form asks whether most reports in the last 2 to 12 months got a response; check the issue history |
| report_archive | Met | GitHub issues are public and searchable |
| vulnerability_report_process, vulnerability_report_private, vulnerability_report_response | Met | [SECURITY.md](../../SECURITY.md): private reporting, designated handler, 3 business day acknowledgement, 14-day status updates |

## Quality

| Criterion | Status | Evidence |
|---|---|---|
| build, build_common_tools, build_floss_tools | Met | `dotnet build`, `mvn verify`, `pip`, `npm`, `cargo`; commands in [README.md](../../README.md#development) |
| test, test_invocation | Met | [docs/TESTING.md](../TESTING.md), standard `dotnet test`, `mvn verify`, `pytest`, `npm test` |
| test_most | Confirm | Say which suites cover most branches; the form accepts a qualitative answer |
| test_continuous_integration | Met | `.github/workflows/` |
| test_policy, tests_are_added, tests_documented_added | Met | CONTRIBUTING.md ("Tests are required for new functionality"), [pull request template](../../.github/PULL_REQUEST_TEMPLATE.md) ("Tests added or updated") |
| warnings, warnings_fixed | Met | C# `TreatWarningsAsErrors` (`Directory.Build.props`), Python `ruff` and `mypy --strict`, CodeQL |
| warnings_strict | Met (suggested) | As above for C# and Python |

## Security

| Criterion | Status | Evidence |
|---|---|---|
| know_secure_design, know_common_errors | Confirm | You answer for a primary developer. Supporting material: [docs/SECURITY.md](../SECURITY.md), [security knowledge base](README.md), [docs/SECURITY-TESTING.md](../SECURITY-TESTING.md) |
| crypto_published, crypto_call, crypto_floss, crypto_working | Confirm | Production code uses platform libraries for HMAC-SHA256, SHA-256 and RS256/HS256 (warrant and approval tokens). Confirm none is hand-rolled |
| crypto_weaknesses | Met | SHA-1 appears in production code only as the Redis `EVALSHA` script identifier (`StackExchangeScriptBackend.cs`, `LettuceScriptBackend.java`), which the Redis protocol requires and which has no security role |
| crypto_keylength, crypto_pfs, crypto_password_storage, crypto_random | Confirm | Mark not applicable if Foundgine stores no passwords and does not terminate TLS; otherwise check key sizes and the random source |
| delivery_mitm | Met | Packages are delivered over HTTPS (NuGet, Maven Central, PyPI, npm, crates.io, GitHub) |
| vulnerabilities_fixed_60_days, vulnerabilities_critical_fixed | Confirm | No known unpatched medium-or-higher vulnerabilities older than 60 days in Foundgine's own code. Dependency advisories are handled by Dependabot and the CHANGELOG "Security" entries; check again after the next release |
| no_leaked_credentials | Confirm | A scan of the working tree found no real credentials. The only private-key matches are test fixtures (`McpPemKeys*Test`, `McpApprovalKeyRotationTest`, `FoundgineKeycloakTest`, `mcp-approval-token-golden.json`); confirm they are test-only keys and that git history has no real secrets |

## Analysis

| Criterion | Status | Evidence |
|---|---|---|
| static_analysis, static_analysis_common_vulnerabilities, static_analysis_often | Met | CodeQL on pull requests, pushes and a schedule (`.github/workflows/codeql.yml`; C# and Java) |
| static_analysis_fixed | Confirm | Check the Security tab for open medium-or-higher code-scanning alerts older than 60 days |
| dynamic_analysis | Met (suggested) | Live MCP protocol fuzz jobs (`csharp-build.yml`, `java-build.yml`), OWASP ZAP baseline scan (`security.yml`) |
| dynamic_analysis_unsafe, dynamic_analysis_enable_assertions, dynamic_analysis_fixed | Confirm | Mark not applicable for memory-safe languages (C#, Java, Rust, Python, TypeScript) as the form allows; confirm fuzz findings are fixed |

## Keeping it current

When a workflow, document or policy named above moves, update this file in the same pull request, and re-check the badge page after each release.
