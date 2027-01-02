# Versioning rule

**Status: in force from 28 December 2026.** It applies to every release after 3.4.11.

This rule covers the published packages: NuGet, Maven, npm and PyPI. All packages share one version number, `MAJOR.MINOR.PATCH`.

## What counts as a break

A break is a change that can make a working host fail to compile, fail to start, or behave differently. This includes public API signatures, defaults, wire formats, stored data and configuration.

Samples, tests and CI are not covered. A breaking change in a sample is still listed in the changelog.

## Which number changes

| Change | Version | Notice |
|---|---|---|
| Deliberate break | Next major | Deprecated in a minor release at least 90 days earlier |
| Break needed to fix a security flaw | At least the next minor | None required |
| New backward-compatible feature | Next minor | None |
| Backward-compatible fix | Next patch | None |

A security break may ship without notice, but it must:

- appear under **Breaking** in the changelog, with migration steps;
- have a published security advisory;
- change no more than the fix requires.

If a deprecation cannot be expressed in code, for example a changed default, announce it in the changelog of the earlier release.

## Before a release

- Before you create the tag, check that **Federation conformance (Customer360)** passed on the exact commit you are tagging. It runs the grounding-500 suite in C# and Java on every commit to `main`.
- Pick the number from the largest change listed under **Unreleased** in the changelog.
- For each entry under **Breaking** that touches a published package, check that the table above allows it in that number.

## History

3.4.11 shipped deliberate breaking changes in a patch release, before this rule. Those changes stay.
