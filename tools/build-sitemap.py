#!/usr/bin/env python3
"""Write sitemap.xml (docs-site and repository root) from each page's canonical URL.

    python tools/build-sitemap.py                    # keep existing lastmod dates
    python tools/build-sitemap.py --touch a.html ... # set today's date on edited pages
    python tools/build-sitemap.py --check            # exit 1 if the sitemap is stale

Pages marked noindex are left out. The packed bundles in docs-site/repomix/ are listed too.
"""

import argparse, datetime, re, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SITE = ROOT / "docs-site"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--touch", nargs="*", default=[])
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()
    today = datetime.date.today().isoformat()
    current = (SITE / "sitemap.xml").read_text(encoding="utf-8")
    dates = dict(
        re.findall(r"<loc>([^<]+)</loc>\s*<lastmod>([^<]+)</lastmod>", current)
    )
    urls = {}
    for page in sorted(SITE.rglob("*.html")):
        text = page.read_text(encoding="utf-8")
        if re.search(r"<meta[^>]*noindex", text):
            continue
        tag = next(
            (t for t in re.findall(r"<link\b[^>]*>", text) if 'rel="canonical"' in t),
            None,
        )
        if tag is None:
            sys.exit(f"{page}: no canonical link")
        url = re.search(r'href="([^"]+)"', tag).group(1)
        if url in urls:
            sys.exit(f"{page}: canonical {url} is already used by another page")
        rel = page.relative_to(SITE).as_posix()
        urls[url] = today if rel in args.touch else dates.get(url, today)
    for f in sorted((SITE / "repomix").glob("*")):
        if f.suffix in {".xml", ".md", ".json"}:
            url = f"https://foundgine.io/repomix/{f.name}"
            urls[url] = (
                today if f"repomix/{f.name}" in args.touch else dates.get(url, today)
            )
    body = "".join(
        f"  <url><loc>{u}</loc><lastmod>{d}</lastmod></url>\n"
        for u, d in sorted(urls.items())
    )
    xml = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n'
        + body
        + "</urlset>\n"
    )
    targets = [SITE / "sitemap.xml", ROOT / "sitemap.xml"]
    if args.check:
        return 1 if any(t.read_text(encoding="utf-8") != xml for t in targets) else 0
    for t in targets:
        t.write_text(xml, encoding="utf-8", newline="\n")
    print(f"{len(urls)} URLs")
    return 0


if __name__ == "__main__":
    sys.exit(main())
