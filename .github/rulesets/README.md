# Branch protection for `main`

`protect-main.json` is an importable GitHub ruleset: **Settings -> Rules -> Rulesets -> New ruleset -> Import a ruleset**.

What it enforces on the default branch:

- no deletion and no force pushes;
- changes only through a pull request with 1 approval, a code-owner review (`.github/CODEOWNERS`), approval of the last push, stale approvals dismissed on new commits, and all review threads resolved;
- the required checks below pass on an up-to-date branch;
- no bypass actors, so administrators are held to the same rules.

## Required checks

Only checks from workflows that run on **every** pull request to `main` (no `paths:` filter) are required. A required check from a path-filtered workflow never reports on an unrelated PR and would block it forever. The gate jobs (`security-penetration-gate`, `java-security-penetration-gate`) aggregate the heavier jobs, so those are required instead of each individual one.

| Check | Workflow |
| --- | --- |
| Build & Pack | csharp-build.yml |
| security-penetration-gate | csharp-build.yml |
| java-security-penetration-gate | java-build.yml |
| Generated files are current | generated-files-guard.yml |
| Python SDK (ruff, mypy) | python-build.yml |
| Analyze (csharp), Analyze (java-kotlin) | codeql.yml |

When you rename a job or add a matrix entry, update the ruleset in the same PR.

## Single-maintainer repositories

`.github/CODEOWNERS` currently lists one owner. GitHub never lets an author approve their own pull request, so with one approval and code-owner review required, **the only owner cannot merge their own PRs and no bypass actor is configured**. Before importing, do one of:

1. add a second maintainer or team to `CODEOWNERS` (preferred; this is also what OpenSSF Scorecard's Code-Review check rewards), or
2. set `required_approving_review_count` to `0` and `require_code_owner_review` / `require_last_push_approval` to `false` until a second reviewer exists. The pull-request and status-check rules still apply.
