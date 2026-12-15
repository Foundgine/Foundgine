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
VERSION = "3.4.9"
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
HOME_HERO = f"""<section class="fx-hero fx-hero-simple fx-business-hero fx-hero-split" aria-labelledby="hero-title">
        <div class="fx-wrap fx-hero-grid">
          <div class="fx-hero-head">
            <h1 id="hero-title">Define your business once.<br><span>Reuse it everywhere.</span></h1>
            <p class="fx-lede">Most businesses already have the systems and data they need. The expensive part is repeatedly connecting them, copying their rules into new applications and keeping every integration secure. Foundgine provides a shared execution foundation so business capabilities can be reused instead of rebuilt.</p>
            <div class="fx-cta">
              <a class="fx-btn primary" href="/how-it-works/">Explore how it works <span aria-hidden="true">&rarr;</span></a>
              <a class="fx-btn ghost" href="/business-demo/">View live demos <span aria-hidden="true">&#9656;</span></a>
            </div>
            <p class="fx-hero-meta">Open source &middot; .NET &amp; Java &middot; Apache-2.0</p>
          </div>
          <figure class="fx-hero-visual">
            <svg class="fx-diagram" viewBox="0 0 640 540" role="img" aria-labelledby="fx-dg-title fx-dg-desc" xmlns="http://www.w3.org/2000/svg">
              <title id="fx-dg-title">How Foundgine reuses your business systems</title>
              <desc id="fx-dg-desc">CRM, ERP, support and other business systems feed Foundgine, a shared execution foundation. It produces reusable capabilities that applications, APIs, AI agents and workflows use, with access owned by your application.</desc>
              <defs>
                <marker id="fx-arrow" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse"><path d="M1 1.5 8.5 5 1 8.5" fill="none" stroke="#2de2e0" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/></marker>
              </defs>
              <g class="dg-line" fill="none" stroke="#2de2e0" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
                <path d="M125 66V92H320M515 66V92H320M320 66V130"/>
                <path d="M130 190H182" marker-end="url(#fx-arrow)"/>
                <path d="M458 190H510" marker-end="url(#fx-arrow)"/>
                <path d="M320 240V268M195 300V268H445V300"/>
                <path d="M165 495H120C62 495 44 440 54 352" marker-end="url(#fx-arrow)"/>
                <path d="M475 495H520C578 495 596 440 586 352" marker-end="url(#fx-arrow)"/>
              </g>
              <g class="dg-chip">
                <rect x="45" y="18" width="160" height="48" rx="10"/><rect x="240" y="18" width="160" height="48" rx="10"/><rect x="435" y="18" width="160" height="48" rx="10"/>
                <rect x="0" y="142" width="130" height="96" rx="12"/><rect x="510" y="142" width="130" height="96" rx="12"/>
                <rect x="105" y="300" width="180" height="104" rx="12"/><rect x="355" y="300" width="180" height="104" rx="12"/>
                <rect x="160" y="468" width="320" height="54" rx="27"/>
              </g>
              <g class="dg-icon" fill="none" stroke="#0a7585" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round">
                <circle cx="83" cy="36" r="4.5"/><path d="M75 52c0-5 3.5-8 8-8s8 3 8 8"/><circle cx="96" cy="39" r="3.5"/>
                <ellipse cx="278" cy="31" rx="10" ry="4.5"/><path d="M268 31v12c0 2.6 4.5 4.5 10 4.5s10-1.9 10-4.5V31"/>
                <g transform="translate(-16 0)"><path d="M470 42v-3a8.5 8.5 0 0 1 17 0v3"/><rect x="468" y="40" width="4.5" height="8" rx="2"/><rect x="484.5" y="40" width="4.5" height="8" rx="2"/></g>
                <ellipse cx="65" cy="165" rx="11" ry="4.5"/><path d="M54 165v14c0 2.5 5 4.5 11 4.5s11-2 11-4.5V165"/>
                <path d="M575 160l11 6v10l-11 6-11-6v-10z"/><path d="M564 166l11 6 11-6M575 172v10"/>
                <path d="M184 322l-9 4.5 9 4.5M196 322l9 4.5-9 4.5"/>
                <circle cx="446" cy="322" r="3"/><circle cx="437" cy="334" r="3"/><circle cx="455" cy="334" r="3"/><path d="M446 325v3M440 332l4-4M452 332l-4-4"/>
                <path d="M193 484l9 4v6c0 5-4 8-9 10-5-2-9-5-9-10v-6z"/><path d="M188.5 494l3.5 3.5 6-6.500"/>
              </g>
              <g class="dg-text" text-anchor="middle">
                <text x="125" y="48">CRM</text><text x="320" y="48">ERP</text><text x="515" y="48">Support</text>
                <text x="65" y="210">Business</text><text x="65" y="230">systems</text>
                <text x="575" y="210">Reusable</text><text x="575" y="230">capabilities</text>
                <text x="195" y="360">Applications</text><text x="195" y="380">&amp; APIs</text>
                <text x="445" y="360">AI agents</text><text x="445" y="380">&amp; workflows</text>
                <text x="340" y="501" class="dg-pill-text">Application-owned access</text>
              </g>
              <rect x="190" y="130" width="260" height="110" rx="20" class="dg-core"/>
              <g fill="none" stroke="#2de2e0" stroke-width="4.5" stroke-linecap="round"><path d="M230 160v30M230 160h9M230 190h9"/></g><circle cx="250" cy="175" r="4.5" fill="#2de2e0"/>
              <text x="338" y="184" text-anchor="middle" class="dg-core-name">Foundgine</text>
              <text x="320" y="218" text-anchor="middle" class="dg-core-sub">Shared execution foundation</text>
            </svg>
          </figure>
        </div>
      </section>
      <div class="fx-benefits" role="list" aria-label="What Foundgine gives you">
        <div class="fx-wrap fx-benefits-inner">
          <div role="listitem"><svg aria-hidden="true" viewBox="0 0 32 32" width="34" height="34" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round" stroke-linecap="round"><path d="m16 3 12 6-12 6L4 9z"/><path d="m4 15 12 6 12-6M4 21l12 6 12-6"/></svg><strong>Define once</strong></div>
          <div role="listitem"><svg aria-hidden="true" viewBox="0 0 32 32" width="34" height="34" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M27 12A11 11 0 0 0 7 9M5 20a11 11 0 0 0 20 3"/><path d="M7 3v6h6M25 29v-6h-6"/></svg><strong>Reuse across channels</strong></div>
          <div role="listitem"><svg aria-hidden="true" viewBox="0 0 32 32" width="34" height="34" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M16 3 5 7v8c0 7 4.5 11.500 11 14 6.500-2.500 11-7 11-14V7z"/><path d="m11 16 4 4 7-8"/></svg><strong>Keep control of access</strong></div>
        </div>
      </div>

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
    return html.replace("</title>", '</title>\n    <meta content="#061b2e" name="theme-color" />', 1)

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
