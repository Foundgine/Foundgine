#!/usr/bin/env python3
"""Apply the shared Foundgine page template to every page in docs-site/.

The site is static HTML with the header and footer copied into each page, so this
script is the single place that defines the shared parts. It is idempotent: run it
again after editing a template string below and every page is updated.

    python tools/apply-site-template.py            # rewrite pages in place
    python tools/apply-site-template.py --check    # exit 1 if any page is out of date

What it manages on every page:
  * <title> (and the matching og:title, twitter:title and JSON-LD headline)
  * <meta name="theme-color"> and a meta description where one is missing
  * the "same rules" band shown above the footer (not on the home page, which tells
    the same story in its hero)
  * the site footer
On the home page it also owns the hero and the "story" section.
"""
from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

SITE = Path(__file__).resolve().parent.parent / "docs-site"
VERSION = "3.4.8"
TAGLINE = "Connect your business. Keep control."
SUBTAG = "Build business capabilities faster. Connect systems. Govern every operation—including AI."

# ---------------------------------------------------------------- titles
# One pattern for every page: "<what this page is> — Foundgine".
TITLES = {
    "agent-benchmark/index.html": "Agent benchmark: five experiments, one checkpoint — Foundgine",
    "agent-benchmark/run-1/index.html": "Run 1: agent end-to-end baseline — Foundgine",
    "agent-benchmark/run-2/index.html": "Run 2: agent scalability by customer tier — Foundgine",
    "agent-benchmark/run-3/index.html": "Run 3: agent cost and efficiency — Foundgine",
    "agent-benchmark/run-4/index.html": "Run 4: graph execution and scalability — Foundgine",
    "agent-benchmark/run-5/index.html": "Run 5: high-assurance Postgres and TransferFunds — Foundgine",
    "agent-benchmark/run-5b/index.html": "Run 5b: individual calls vs semantic batch — Foundgine",
    "agent-benchmark/supply-chain/index.html": "Supply chain end to end: agent, MCP, Foundgine, PostgreSQL — Foundgine",
    "ai-agents/index.html": "Secure AI Agents and MCP Tools in .NET and Java | Foundgine",
    "architecture/index.html": "Semantic Execution Architecture | Foundgine",
    "case-studies/supply-chain/index.html": "Supply chain case study — Foundgine",
    "getting-started/index.html": "Getting Started with Foundgine for .NET and Java",
    "how-it-works/index.html": "How a Request Is Authorized and Executed | Foundgine",
    "packages/index.html": "Foundgine Packages: NuGet, Maven Central, npm and PyPI",
    "performance/index.html": "Foundgine Performance and Benchmarks",
    "samples/index.html": "Foundgine Samples: .NET and Java Examples",
    "samples/pentest/index.html": "MCP and GraphQL Security Tests for .NET | Foundgine",
    "samples/semantic/authorization.html": "Supply chain authorization cases — Foundgine",
    "samples/semantic/index.html": "Supply chain semantic sample — Foundgine",
    "security/index.html": "Authorization for AI Agents, APIs and GraphQL | Foundgine Security",
    "spec-form/index.html": "App generator — Foundgine",
    "walkthrough/index.html": "Natural Language to Authorized Database Query | Foundgine",
    "what-is-foundgine.html": "What Is Foundgine? A Semantic Layer for .NET and Java",
    "index.html": "Foundgine | Connect Business Systems, Govern AI and Build Faster",
    "404.html": "Page not found — Foundgine",
    "verified/index.html": "Verified claims: what Foundgine promises and where it is enforced — Foundgine",
}
HOME_DESC = "Foundgine is an open-source business capability platform for .NET and Java. Generate implementation artifacts, connect business systems, reuse business rules, govern APIs and AI agents, and coordinate workflows without replacing your existing stack."
FALLBACK_DESC = "Foundgine helps teams build connected, governed business systems across applications, APIs, workflows and AI agents."

# ---------------------------------------------------------------- shared parts
BRAND_MARK = (
    '<svg aria-hidden="true" class="brand-mark" width="20" height="20" viewBox="0 0 32 32">'
    '<g fill="none" stroke="currentColor" stroke-width="4" stroke-linecap="round">'
    '<path d="M6 6v20M6 6h8M6 26h8"/></g><circle cx="24" cy="16" r="4.5" fill="currentColor"/></svg>'
)

RULES_BAND = f"""<!-- fx:rules -->
    <aside class="fx-rules" aria-labelledby="fx-rules-title">
      <div class="fx-rules-inner">
        <div class="fx-rules-copy">
          <h2 id="fx-rules-title">{TAGLINE}</h2>
          <p>You describe what things mean, what is valid and who may do what once. Foundgine checks every request against it, whether it comes from an app, an API, GraphQL, a workflow or an AI assistant.</p>
          <p class="fx-rules-actions"><a class="fx-rules-primary" href="/getting-started/">Get started</a><a href="/how-it-works/">See how a request is checked</a></p>
        </div>
        <div class="fx-rules-path">
          <div class="fx-rules-col">
            <h3>Clients ask</h3>
            <ul><li>Your apps</li><li>APIs and GraphQL</li><li>Workflows</li><li>AI assistants (MCP)</li></ul>
          </div>
          <div class="fx-rules-gate">
            <h3>One checkpoint</h3>
            <ul><li>Same meaning</li><li>Same validation</li><li>Same permissions</li></ul>
          </div>
          <div class="fx-rules-col">
            <h3>You keep your stack</h3>
            <ul><li>Your databases</li><li>EF Core or JPA</li><li>Your sign-in system</li><li>Your workflow tools</li></ul>
          </div>
        </div>
      </div>
    </aside>
    <!-- /fx:rules -->"""

FOOTER = f"""<!-- fx:footer -->
    <footer class="site-footer">
      <div class="footer-top">
        <div class="footer-brand">
          <a class="brand" href="/">{BRAND_MARK}Foundgine</a>
          <p class="footer-tag">{TAGLINE}</p>
          <p>{SUBTAG}</p>
        </div>
        <nav class="footer-grid" aria-label="Footer">
          <div><h2>Learn</h2><a href="/what-is-foundgine">What is Foundgine</a><a href="/getting-started/">Getting started</a><a href="/how-it-works/">How it works</a><a href="/walkthrough/">Walkthrough</a></div>
          <div><h2>Build</h2><a href="/ai-agents/">AI agents</a><a href="/security/">Security</a><a href="/samples/">Samples</a><a href="/spec-form/">App generator</a></div>
          <div><h2>Reference</h2><a href="/foundgine-overview">Technical overview</a><a href="/architecture/">Architecture</a><a href="/packages/">Packages</a><a href="/llms.txt">llms.txt</a><a href="/repomix/README.md">Code bundles</a></div>
          <div><h2>Evidence</h2><a href="/agent-benchmark/">Benchmarks</a><a href="/performance/">Performance</a><a href="/verified/">Verified claims</a><a href="https://github.com/Foundgine/Foundgine">GitHub ↗</a></div>
        </nav>
      </div>
      <div class="footer-meta">Foundgine {VERSION} · .NET 10 &amp; Java 27 · Apache-2.0</div>
    </footer>
    <!-- /fx:footer -->"""

# ---------------------------------------------------------------- home story
HOME_HERO = f"""<section class="fx-hero fx-hero-simple fx-business-hero" aria-labelledby="hero-title">
        <div class="fx-wrap">
          <div class="fx-hero-head">
            <p class="fx-eyebrow">THE BUSINESS CAPABILITY PLATFORM · .NET &amp; JAVA</p>
            <p class="fx-version">Open source · Built for enterprise systems</p>
            <h1 id="hero-title">Connect your business.<br><span>Keep control.</span></h1>
            <p class="fx-lede">Build business applications faster, connect information across existing systems, and give APIs, workflows and AI agents access to the same governed business capabilities. Foundgine brings business meaning, code generation, federation and execution governance together—without asking you to replace your technology stack.</p>
            <div class="fx-cta">
              <a class="fx-btn primary" href="/spec-form/">Generate a project</a>
              <a class="fx-btn ghost" href="/getting-started/">Get started</a>
              <a class="fx-btn ghost" href="#main-sample">See Customer 360</a>
            </div>
            <p class="fx-hero-proof">One business foundation for <b>applications</b>, <b>APIs</b>, <b>workflows</b> and <b>AI agents</b>.</p>
          </div>
          <div class="fx-value-strip" aria-label="Foundgine value propositions">
            <div><strong>Build faster</strong><span>Generate repeatable artifacts</span></div>
            <div><strong>Connect systems</strong><span>Federate owned capabilities</span></div>
            <div><strong>Reduce AI overhead</strong><span>Let APIs do the work</span></div>
            <div><strong>Stay in control</strong><span>Govern every execution path</span></div>
          </div>
        </div>
      </section>

      """

STORY = [
    ("One definition. Reused across your business.", "Define business concepts, relationships, validation and available operations once. Reuse them across applications, APIs, workflows and AI integrations instead of maintaining separate copies."),
    ("Connect systems without centralising everything.", "Coordinate information and operations across CRM, ERP, finance, support and other domains while each service keeps ownership of its data and its local controls."),
    ("Let AI use your APIs—not recreate your backend.", "Give agents compact business capabilities and let Foundgine resolve intent, plan bounded operations and call existing APIs. Return relevant results instead of moving large schemas and datasets through model context."),
    ("Generate the repetitive parts. Keep developers in charge.", "Use declarative business definitions and configuration to produce supported implementation artifacts and reduce repetitive mapping, registration and integration code. Generated output remains reviewable and maintainable."),
    ("Apply the same controls wherever work starts.", "Keep identity with the host application and apply configured validation and authorization across supported APIs, GraphQL, MCP and workflow execution paths."),
    ("Adopt incrementally. Keep your technology.", "Build on existing .NET and Java applications, databases, EF Core, JPA, identity providers and workflow infrastructure. Start with one capability and expand as the business needs it."),
]

def home_story() -> str:
    cards = "\n".join(
        f"            <section>\n              <h3>{h}</h3>\n              <p>{p}</p>\n            </section>"
        for h, p in STORY
    )
    return f"""<section class="fx-section alt" id="why-foundgine">
        <div class="fx-wrap">
          <h2 id="the-story">One business foundation. Every way of working.</h2>
          <p class="fx-intro">Foundgine helps teams reduce duplicated development and integration effort by making business capabilities reusable, connected and governed across the systems people and agents rely on.</p>
          <div class="fx-docs fx-story">
{cards}
          </div>
          <div class="fx-measure">
            <p><strong>Is it worth it for your business? Measure it.</strong> Try Foundgine on one small but realistic project. Compare before and after: work done more than once, effort needed to make changes, how well security is tested, and running costs. Foundgine does not promise a set percentage of savings for everyone.</p>
            <p><a href="/verified/">Every claim above, with its proof</a> &middot; <a href="https://github.com/Foundgine/Foundgine/blob/main/docs/wiki/why-foundgine.md">Business and architecture case</a> &middot; <a href="https://github.com/Foundgine/Foundgine/blob/main/docs/PRODUCT-POSITIONING-AND-COMMERCIAL-STRATEGY.md">Commercial strategy and measurement model</a></p>
          </div>
        </div>
      </section>

      """

HOME_SOLUTIONS = """<section class="fx-section fx-solutions" id="business-solutions" aria-labelledby="business-solutions-title">
        <div class="fx-wrap">
          <p class="fx-yaml-kicker">WHAT FOUNDGINE ENABLES</p>
          <h2 id="business-solutions-title">Six ways to make your business systems work harder.</h2>
          <p class="fx-intro">A practical platform for the pressure points that grow as applications, integrations and AI adoption expand.</p>
          <div class="fx-solution-grid">
            <article class="fx-solution-card"><span class="fx-solution-number">01</span><h3>Build applications faster</h3><p>Describe business models and configuration once. Generate supported artifacts and reduce repetitive mapping, wiring and registration work across .NET and Java.</p><a href="/spec-form/">Try the app generator →</a></article>
            <article class="fx-solution-card"><span class="fx-solution-number">02</span><h3>Federate business systems</h3><p>Coordinate business information across CRM, ERP, finance and support while each domain retains its own data, services and ownership.</p><a href="#main-sample">See Customer 360 →</a></article>
            <article class="fx-solution-card"><span class="fx-solution-number">03</span><h3>Reuse business capabilities</h3><p>Share business meaning, relationships, validation and operations instead of duplicating the same rules in every application and integration.</p><a href="#why-foundgine">See the shared foundation →</a></article>
            <article class="fx-solution-card fx-solution-featured"><span class="fx-solution-number">04</span><h3>Reduce AI agent overhead</h3><p>Let agents express business intent and leverage existing APIs. Foundgine handles grounding, bounded planning, server-side coordination and focused responses—reducing unnecessary schema and data tokens.</p><a href="#ai-agents">Explore governed AI →</a></article>
            <article class="fx-solution-card"><span class="fx-solution-number">05</span><h3>Govern every operation</h3><p>Keep identity and authorization under application control. Apply consistent validation and access policies across supported execution channels.</p><a href="/security/">Explore security →</a></article>
            <article class="fx-solution-card"><span class="fx-solution-number">06</span><h3>Coordinate workflows</h3><p>Compose multi-step business operations across services, with workflow orchestration, retries and traceable execution evidence.</p><a href="#main-sample">Explore federation →</a></article>
          </div>
          <p class="fx-claim-note">Capabilities depend on configured providers and integrations. Code generation and AI cost improvements should be evaluated against the specific artifacts, models and workloads in use.</p>
        </div>
      </section>

      """

# ---------------------------------------------------------------- helpers
def esc_attr(text: str) -> str:
    return text.replace("&", "&amp;").replace('"', "&quot;")

def set_title(html: str, rel: str) -> str:
    m = re.search(r"<title>(.*?)</title>", html, re.S)
    new = TITLES.get(rel)
    if not m or not new:
        return html
    old = m.group(1).strip()
    new_html = new.replace("&", "&amp;")
    if old != new_html:
        # Replace the old text wherever it is repeated (og:title, twitter:title, JSON-LD).
        html = html.replace(old, new_html)
        old_json = old.replace("&amp;", "&")
        if old_json != old:
            html = html.replace(old_json, new)
    return html

def set_description(html: str, rel: str) -> str:
    if rel == "index.html":
        pat = re.compile(r'(content=")[^"]*("\s+(?:name="description"|property="og:description"|name="twitter:description"))', re.S)
        html = pat.sub(lambda m: m.group(1) + esc_attr(HOME_DESC) + m.group(2), html)
        html = re.sub(r'("description":\s*")Foundgine gives \.NET[^"]*(")', lambda m: m.group(1) + HOME_DESC + m.group(2), html)
        return html
    if 'name="description"' not in html:
        tag = f'<meta content="{esc_attr(FALLBACK_DESC)}" name="description" />\n    '
        html = html.replace("</title>", "</title>\n    " + tag.rstrip(), 1)
    return html

ICONS = (
    '<link href="/assets/favicon.svg" rel="icon" type="image/svg+xml" />\n'
    '    <link href="/favicon.ico" rel="icon" sizes="48x48" />\n'
    '    <link href="/assets/favicon-32.png" rel="icon" sizes="32x32" type="image/png" />\n'
    '    <link href="/apple-touch-icon.png" rel="apple-touch-icon" />'
)

def set_icons(html: str) -> str:
    html = re.sub(r'\s*<link[^>]*rel="(?:icon|apple-touch-icon)"[^>]*/?>', "", html)
    return html.replace("</head>", "    " + ICONS + "\n  </head>", 1)

def set_theme_color(html: str) -> str:
    if 'name="theme-color"' in html:
        return html
    return html.replace("</title>", '</title>\n    <meta content="#0a1020" name="theme-color" />', 1)

def swap_block(html: str, marker: str, block: str, fallback_regex: str | None, anchor: str | None) -> str:
    """Replace <!-- marker -->...<!-- /marker --> or, on first run, the legacy block."""
    pat = re.compile(rf"<!-- {marker} -->.*?<!-- /{marker} -->", re.S)
    if pat.search(html):
        return pat.sub(lambda _m: block, html, count=1)
    if fallback_regex and re.search(fallback_regex, html, re.S):
        return re.sub(fallback_regex, lambda _m: block, html, count=1, flags=re.S)
    if anchor and anchor in html:
        return html.replace(anchor, block + "\n    " + anchor, 1)
    raise SystemExit(f"cannot place {marker}")

def apply_page(path: Path) -> str:
    rel = path.relative_to(SITE).as_posix()
    html = path.read_text(encoding="utf-8")
    html = set_title(html, rel)
    html = set_description(html, rel)
    html = set_theme_color(html)
    html = set_icons(html)
    link = '<a href="/verified/">Verified claims</a>'
    if link not in html.split("</header>")[0]:
        html = html.replace('<a href="/performance/">Performance reports</a>', link + '\n              <a href="/performance/">Performance reports</a>', 1)

    if 'class="nav-direct"' not in html:
        html = html.replace('<nav class="site-nav" id="site-nav" aria-label="Primary navigation">', '<nav class="site-nav" id="site-nav" aria-label="Primary navigation">\n          <a class="nav-direct" href="/">Product</a>\n          <a class="nav-direct" href="/#business-solutions">Solutions</a>\n          <a class="nav-direct" href="/samples/">Examples</a>', 1)

    if rel == "index.html":
        # Replace the hero and place the business story directly below it. Preserve
        # the YAML walkthrough, Customer 360 federation demo and technical sections.
        hero_start = html.index('<section class="fx-hero')
        hero_end = html.index('</section>', hero_start) + len('</section>')
        html = html[:hero_start] + HOME_HERO.rstrip() + "\n\n" + html[hero_end:].lstrip()
        yaml_start = html.index('id="yaml-to-system"')
        story_start = html.find('<section class="fx-section alt" id="why-foundgine">')
        if story_start >= 0 and story_start < yaml_start:
            # Remove a previously generated business story + solutions block.
            yaml_section_start = html.rfind('<section', 0, yaml_start)
            html = html[:story_start] + html[yaml_section_start:]
        else:
            # Remove the legacy story section from its former location below YAML.
            yaml_anchor = html.index('id="yaml-architecture"')
            legacy_story = html.find('<section class="fx-section alt" id="why-foundgine">', yaml_anchor)
            if legacy_story >= 0:
                legacy_end = html.index('<section class="fx-section dark" id="model-once"', legacy_story)
                html = html[:legacy_story] + html[legacy_end:]
        hero_end = html.index('</section>', hero_start) + len('</section>')
        html = html[:hero_end] + "\n\n" + home_story() + HOME_SOLUTIONS + html[hero_end:]

    # Footer first, so the band can be placed in front of it.
    legacy_footer = r'<footer class="site-footer">.*?</footer>'
    html = swap_block(html, "fx:footer", FOOTER, legacy_footer, '<script src="/assets/site-nav.js"')

    band_pat = re.compile(r"\s*<!-- fx:rules -->.*?<!-- /fx:rules -->", re.S)
    html = band_pat.sub("", html)
    if rel != "index.html":
        html = html.replace("<!-- fx:footer -->", RULES_BAND + "\n    <!-- fx:footer -->", 1)
    return html

def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()
    stale = []
    for path in sorted(SITE.rglob("*.html")):
        old = path.read_text(encoding="utf-8")
        new = apply_page(path)
        if new != old:
            stale.append(path.relative_to(SITE).as_posix())
            if not args.check:
                path.write_text(new, encoding="utf-8")
    if args.check:
        if stale:
            print("out of date:", *stale, sep="\n  ")
            return 1
        print("all pages match the template")
        return 0
    print(f"updated {len(stale)} pages")
    return 0

if __name__ == "__main__":
    sys.exit(main())
