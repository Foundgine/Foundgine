# Security policy

## Supported versions

Security fixes are made against the latest released version (currently 3.4.x) in each language. Upgrade to the latest
release before reporting, and say which version you tested.

## Reporting a vulnerability

Please do not open a public issue. Use [GitHub private vulnerability reporting](https://github.com/Foundgine/Foundgine/security/advisories/new)
(Security tab, "Report a vulnerability").

Include:

- the affected package, version and language (.NET, Java, TypeScript, Python or WebAssembly);
- a reproduction or proof of concept using synthetic data;
- the impact, and the root cause if you know it.

Please do not share the report with third parties until an advisory is published or we agree a date with you.

## Designated handler

Cristian Barragan ([@cristianbarragan](https://github.com/cristianbarragan)) receives and triages reports.

## What to expect

These are targets from a small project, not a service level agreement.

| Step | Target |
|---|---|
| Acknowledge the report | 3 business days |
| First assessment and severity | 10 business days |
| Status updates while open | at least every 14 days |
| Fix and public advisory | within 90 days |

## Scope

In scope: the published Foundgine packages and the source in this repository. Examples of vulnerabilities:

- authorization or tenant-isolation bypass, including through filters, ordering or nested relationships;
- a caller raising its own authority;
- warrant forgery, replay or revocation bypass;
- injection into generated queries;
- an adapter (HTTP, GraphQL, MCP, agent tools) that skips the semantic boundary.

Out of scope: weaknesses that exist only because a host application ignores its documented responsibilities
([docs/SECURITY.md](docs/SECURITY.md)), intentionally minimal local sample settings, denial of service by traffic
volume, and unverified scanner output. Report problems in third-party dependencies upstream, and tell us if Foundgine
makes them exploitable.

## Good-faith research

We will not pursue or support action against research that follows this policy, uses only systems and data you own or
are allowed to test, avoids privacy violations and service disruption, and gives us reasonable time to fix. This does
not authorize testing third-party systems, including hosting providers.

There is no bug bounty. Reporters are credited in the advisory unless they prefer otherwise.

## How reports are handled

See the [vulnerability response process](docs/security/VULNERABILITY-RESPONSE.md).

## Testing

What is tested, how, and what is not covered is in [docs/SECURITY-TESTING.md](docs/SECURITY-TESTING.md).
Foundgine has not had an independent penetration test or audit.
