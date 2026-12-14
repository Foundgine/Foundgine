# OpenSSF Scorecard remediation plan

Baseline supplied for commit `a4d6683a2d958881568152349f6555e8a0155784`:

- Overall score: 8.2
- Critical/high checks: Dangerous-Workflow 10, Code-Review 5, Branch-Protection 6, Maintained 10, Dependency-Update-Tool 10, Token-Permissions 10, Binary-Artifacts 10, Vulnerabilities 10.
- Medium checks: Fuzzing 0, Pinned-Dependencies 6, SAST 9, Security-Policy 10, Packaging 10.
- Low checks: CII-Best-Practices 2, Contributors 6, License 10, CI-Tests 10.
- Signed-Releases was not evaluated because the report found no GitHub releases.

## Repository changes

- A manually dispatched signed source-release workflow now creates a source archive from a validated `vX.Y.Z` tag, requires all configured CI gates to pass, creates a keyless Sigstore/SLSA provenance bundle, and attaches the archive, checksum file, `.sigstore.json` bundle, and the bundle's extracted `.intoto.jsonl` DSSE envelope to a GitHub Release.
- The C# semantic authorization tests now use FsCheck.Xunit property-based generation (100 seeds × 25 hostile graphs per run), in addition to the deterministic 1,000-case regression harness. Python Hypothesis property tests and live MCP protocol fuzz jobs remain in place. Scorecard should recognise FsCheck, but do not claim the score has improved until the next scan confirms it.
- The OpenSSF Best Practices questionnaire evidence is maintained in `OPENSSF-BEST-PRACTICES.md`.

## GitHub administrator actions

These cannot be changed by committing files to the repository:

1. Import or verify `.github/rulesets/protect-main.json` under **Settings → Rules → Rulesets**. Confirm the ruleset is active and applies to the default branch. The current single-owner `CODEOWNERS` configuration makes a required independent approval impossible until a second maintainer is assigned.
2. Add a second trusted maintainer or team to `.github/CODEOWNERS`, then require at least one approval from someone other than the author. Do not add fictitious reviewers or weaken the rules merely to improve the score.
3. Enable the GitHub security features required by the project and review the CodeQL/Dependabot alerts regularly.
4. Complete the OpenSSF Best Practices questionnaire using current operational evidence, not assumptions. In particular, contributor diversity and response-time questions require review of actual GitHub history.
5. Run the signed-source-release workflow only after the normal build and security gates for that tag have passed. The Signed-Releases check cannot improve until actual GitHub Releases carrying the signature bundle exist and are visible to Scorecard.

## Scorecard follow-up

After the changes are merged and the relevant GitHub settings are active, run the OpenSSF Scorecard workflow and compare a fresh report. A low Fuzzing score is not proof that fuzzing is absent: Scorecard only recognises selected fuzzing integrations and language-level property-testing libraries. If the score remains zero, evaluate ClusterFuzzLite/OSS-Fuzz or a supported property-based test framework before adding another tool.
