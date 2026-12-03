#!/usr/bin/env python3
"""Give every inner docs-site page the landing page's dark hero band.

Moves each page's title block (eyebrow, h1, lede, action buttons) out of <main> into a
<section class="pg-hero"> directly under the header, and links assets/unified.css on every
page. Idempotent: pages that already carry <!-- fx:hero --> are left alone.

    python tools/apply-page-hero.py            # rewrite pages in place
    python tools/apply-page-hero.py --check    # exit 1 if any page lacks the hero or stylesheet

Run it after tools/apply-site-template.py.
"""
from __future__ import annotations
import argparse, re, sys
from pathlib import Path

SITE = Path(__file__).resolve().parent.parent / "docs-site"
CSS = '<link href="/assets/unified.css" rel="stylesheet" />'
FONTS = ('<link href="https://fonts.googleapis.com/css2?family=Space+Grotesk:wght@500;600;700&amp;'
         'family=Source+Serif+4:opsz,wght@8..60,400;8..60,600&amp;family=IBM+Plex+Mono:wght@500;600&amp;display=swap" rel="stylesheet" />')
EYEBROWS = {"verified/index.html": "Evidence · Claims audit"}
SKIP = {"index.html"}


def balanced(html: str, start: int, tag: str) -> int:
    depth = 0
    for m in re.finditer(rf"<(/?){tag}\b[^>]*>", html[start:]):
        depth += -1 if m.group(1) else 1
        if depth == 0:
            return start + m.end()
    raise ValueError("unbalanced " + tag)


def take(html: str, pattern: str):
    m = re.search(pattern, html, re.S)
    if not m:
        return html, ""
    return html[: m.start()] + html[m.end():], m.group(0).strip()


def build(rel: str, html: str):
    wide = "page-wide" in html or rel in {"foundgine-overview.html"}
    m = re.search(r'<div class="run-page-hero">', html)
    if m:
        end = balanced(html, m.start(), "div")
        block = html[m.start():end]
        inner = block[len(m.group(0)):-len("</div>")]
        return html[: m.start()] + html[end:], inner.strip(), wide
    m = re.search(r'<div class="run-hero">', html)
    if m:
        end = balanced(html, m.start(), "div")
        block = html[m.start():end]
        parts = []
        for pat in (r'<span class="eyebrow">.*?</span>', r"<h1[^>]*>.*?</h1>", r'<p class="subtitle">.*?</p>'):
            block, got = take(block, pat)
            parts.append(got)
        rest = re.search(r'<div class="run-actions">', block)
        a_end = balanced(block, rest.start(), "div")
        parts.append(block[rest.start():a_end]); block = block[: rest.start()] + block[a_end:]
        return html[: m.start()] + block + html[end:], "\n".join(p for p in parts if p), True
    m = re.search(r'<section class="(?:report-hero|case-hero)">.*?</section>', html, re.S)
    if m:
        block = m.group(0)
        inner = re.sub(r'^<section[^>]*>|</section>$', "", block).strip()
        return html[: m.start()] + html[m.end():], inner, True
    if rel == "foundgine-overview.html":
        parts = []
        for pat in (r'<span class="eyebrow">.*?</span>', r"<h1[^>]*>.*?</h1>", r'<p class="lead">.*?</p>'):
            html, got = take(html, pat)
            parts.append(got)
        return html, "\n".join(parts).replace('class="lead"', 'class="lead subtitle"'), True
    m = re.search(r'<main[^>]*>\s*', html)
    head_end, tail = m.end(), html[m.end():]
    parts = []
    for pat in (r'^<(?:span|div) class="eyebrow">.*?</(?:span|div)>\s*', r"^<h1[^>]*>.*?</h1>\s*"):
        mm = re.match(pat, tail, re.S)
        if mm:
            parts.append(mm.group(0).strip()); tail = tail[mm.end():]
    if not any(p.startswith("<h1") for p in parts):
        raise ValueError("no h1 at top of main")
    mm = re.match(r'<p(?: class="subtitle")?>.*?</p>\s*', tail, re.S)
    if mm and ('class="subtitle"' in mm.group(0) or rel == "samples/semantic/authorization.html"):
        p = mm.group(0).strip()
        parts.append(p if "subtitle" in p else p.replace("<p>", '<p class="subtitle">', 1))
        tail = tail[mm.end():]
    if rel in EYEBROWS and not parts[0].startswith("<span"):
        parts.insert(0, f'<span class="eyebrow">{EYEBROWS[rel]}</span>')
    return html[:head_end] + tail, "\n".join(parts), wide


def ensure_css(html: str) -> str:
    if "/assets/unified.css" not in html:
        links = list(re.finditer(r'<link[^>]*href="/assets/[^"]*\.css"[^>]*/?>', html))
        pos = links[-1].end()
        html = html[:pos] + "\n    " + CSS + html[pos:]
    return html


def apply_page(path: Path) -> str:
    rel = path.relative_to(SITE).as_posix()
    html = ensure_css(path.read_text(encoding="utf-8"))
    if rel == "foundgine-overview.html" and "fonts.googleapis.com/css2" not in html:
        html = html.replace(CSS, FONTS + "\n    " + CSS, 1)
    if rel not in SKIP and "<!-- fx:hero -->" not in html:
        html, inner, wide = build(rel, html)
        hero = (f'<!-- fx:hero -->\n    <section class="pg-hero{" is-wide" if wide else ""}">\n'
                f'      <div class="pg-hero-inner">\n{inner}\n      </div>\n    </section>\n    <!-- /fx:hero -->')
        html = html.replace("</header>", "</header>\n    " + hero, 1)
    return html


def main() -> int:
    ap = argparse.ArgumentParser(); ap.add_argument("--check", action="store_true")
    args = ap.parse_args()
    stale = []
    for p in sorted(SITE.rglob("*.html")):
        if "repomix" in p.parts:
            continue
        new = apply_page(p)
        if new != p.read_text(encoding="utf-8"):
            stale.append(p.relative_to(SITE).as_posix())
            if not args.check:
                p.write_text(new, encoding="utf-8")
    if args.check:
        if stale: print("out of date:", *stale, sep="\n  "); return 1
        return 0
    print(f"updated {len(stale)} pages"); return 0

if __name__ == "__main__":
    sys.exit(main())
