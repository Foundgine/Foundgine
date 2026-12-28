#!/usr/bin/env python3
"""Keep the technical overview navigation in step with the overview pages.

The technical overview is a start page (docs-site/foundgine-overview.html) plus topic pages
(docs-site/topics/<slug>/index.html). The sections on those pages are the single source of truth;
tools/overview-topics.json holds the topic titles and the short navigation label of each section.

    python tools/build-overview-nav.py            # rewrite the generated parts in place
    python tools/build-overview-nav.py --check    # exit 1 if anything is stale or a link is broken

Generated parts:
  * the "Technical overview" dropdown (<div class="ovm-groups">) in the header of every docs-site page
  * the Contents sidebar, the mobile bar, the "Browse by topic" cards and the previous/next links
    on the overview pages
  * the table that sends old /foundgine-overview#<section> links to the topic page that now holds the section

Checks (--check also runs them, after the comparison):
  * every <section> on the overview pages has a label, and every label has a section
  * every link into an overview page, from any docs-site page, points at an id that exists there
  * no page links to /foundgine-overview#<id> for an id that moved to a topic page
"""

from __future__ import annotations

import argparse
import html
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SITE = ROOT / "docs-site"
MANIFEST = json.loads(
    (ROOT / "tools" / "overview-topics.json").read_text(encoding="utf-8")
)
TOPICS = MANIFEST["topics"]
LABELS = MANIFEST["labels"]
OVERVIEW_URL = MANIFEST["overview"]["url"]
OVERVIEW_PATH = SITE / "foundgine-overview.html"


def topic_path(slug: str) -> Path:
    return SITE / "topics" / slug / "index.html"


def topic_url(slug: str) -> str:
    return f"/topics/{slug}/"


def esc(text: str) -> str:
    return html.escape(text, quote=False).replace("\u2019", "&#8217;")


# ---------------------------------------------------------------- read the pages
def section_ids(text: str) -> list[str]:
    main = text[text.index('<main id="content">') : text.index("</main>")]
    return re.findall(r'<section id="([^"]+)"', main)


def page_ids(text: str) -> set[str]:
    return set(re.findall(r'\bid="([^"]+)"', text))


PAGES: dict[str | None, Path] = {
    None: OVERVIEW_PATH,
    **{t["slug"]: topic_path(t["slug"]) for t in TOPICS},
}
SECTIONS: dict[str | None, list[str]] = {}
for _slug, _path in PAGES.items():
    SECTIONS[_slug] = (
        section_ids(_path.read_text(encoding="utf-8")) if _path.exists() else []
    )


def url_of(slug: str | None) -> str:
    return OVERVIEW_URL if slug is None else topic_url(slug)


def label_of(section: str) -> str:
    return LABELS[section]


# ---------------------------------------------------------------- generated markup
def li(href: str, text: str, extra: str = "", current: bool = False) -> str:
    cur = ' aria-current="page"' if current else ""
    return f'<li{extra}><a href="{href}"{cur}>{esc(text)}</a></li>'


def groups():
    """(group id, title, url, section ids) for the start page and each topic."""
    yield "start", MANIFEST["overview"]["title"], OVERVIEW_URL, None, SECTIONS[None]
    for t in TOPICS:
        yield (
            t["slug"],
            t["title"],
            topic_url(t["slug"]),
            t["slug"],
            SECTIONS[t["slug"]],
        )


def dropdown(current: str | None, on_overview_pages: bool) -> str:
    """The Technical overview dropdown groups, shared by every page."""
    out = []
    for n, (gid, title, url, slug, ids) in enumerate(groups()):
        items = []
        if slug is not None:
            items.append(
                li(
                    url,
                    f"All {title} \u2192",
                    ' class="ovm-topic"',
                    current=on_overview_pages and current == slug,
                )
            )
        items += [
            li(f"{OVERVIEW_URL if slug is None else url}#{i}", label_of(i)) for i in ids
        ]
        out.append(
            f'<button class="ovm-tab" type="button" aria-expanded="false" aria-controls="ovm-{n}">'
            f"{esc(title)} <span>{len(ids)}</span></button>\n"
            f'                <ul class="ovm-list" id="ovm-{n}" hidden>{"".join(items)}</ul>'
        )
    return (
        '<div class="ovm-groups">\n                '
        + "\n                ".join(out)
        + "\n              </div>"
    )


def sidebar(current: str | None) -> str:
    total = sum(len(v) for v in SECTIONS.values())
    out = []
    for gid, title, url, slug, ids in groups():
        here = slug == current
        links = []
        for i in ids:
            href = f"#{i}" if here else f"{url}#{i}"
            links.append(f'        <li><a href="{href}">{esc(label_of(i))}</a></li>')
        out.append(
            f"      <details{' open' if here else ''}><summary>{esc(title)}</summary><ul>\n"
            + "\n".join(links)
            + "\n      </ul></details>"
        )
    return (
        '<aside class="ov-side" id="ov-side" aria-label="Contents">\n'
        '    <div class="ov-side-head"><strong>Contents</strong><button type="button" class="ov-close">Close \u2715</button></div>\n'
        f'    <input type="search" class="ov-filter" placeholder="Filter {total} topics\u2026" aria-label="Filter topics" autocomplete="off" />\n'
        '    <nav aria-label="On this page">\n' + "\n".join(out) + "\n"
        '      <p class="ov-empty" hidden>No matching topics.</p>\n'
        "    </nav>\n  </aside>"
    )


def bar(current: str | None) -> str:
    if current is None:
        where, top = "Technical overview", "overview"
    else:
        where, top = (
            next(t["title"] for t in TOPICS if t["slug"] == current),
            f"part-{current}",
        )
    return (
        '<div class="ov-bar"><button type="button" class="ov-open" aria-controls="ov-side" aria-expanded="false">'
        f'\u2630 Contents</button><span class="ov-where" aria-live="off">{esc(where)}</span><a href="#{top}">Top \u2191</a></div>'
    )


def cards() -> str:
    items = "".join(
        f'<a href="{topic_url(t["slug"])}"><strong>{esc(t["title"])}</strong><span>{esc(t["blurb"])}</span></a>'
        for t in TOPICS
    )
    return (
        '<nav class="ov-parts" aria-label="Parts of this reference"><h2 id="browse-by-topic">Browse by topic</h2>'
        f"<div>{items}</div></nav>"
    )


def pager(slug: str) -> str:
    n = next(i for i, t in enumerate(TOPICS) if t["slug"] == slug)
    prev = (
        (OVERVIEW_URL, "Technical overview")
        if n == 0
        else (topic_url(TOPICS[n - 1]["slug"]), TOPICS[n - 1]["title"])
    )
    parts = [
        f'<a rel="prev" href="{prev[0]}"><span>Previous</span><strong>{esc(prev[1])}</strong></a>'
    ]
    if n + 1 < len(TOPICS):
        nxt = TOPICS[n + 1]
        parts.append(
            f'<a rel="next" href="{topic_url(nxt["slug"])}"><span>Next</span><strong>{esc(nxt["title"])}</strong></a>'
        )
    return (
        '<!-- ov:pager -->\n      <nav class="ov-pager" aria-label="More topics">'
        + "".join(parts)
        + "</nav>\n      <!-- /ov:pager -->"
    )


def legacy_table() -> str:
    moved = {}
    for t in TOPICS:
        moved[t["slug"]] = " ".join([f"part-{t['slug']}"] + SECTIONS[t["slug"]])
    body = json.dumps(moved, indent=8, ensure_ascii=False).replace("\n}", "\n      }")
    return (
        "// <!-- ov:legacy -->\n"
        "    (function () {\n"
        f"      var moved = {body};\n"
        "      var id = location.hash.slice(1);\n"
        "      try { id = decodeURIComponent(id); } catch (e) { return; }\n"
        "      for (var slug in moved) {\n"
        '        if ((" " + moved[slug] + " ").indexOf(" " + id + " ") > -1) { location.replace("/topics/" + slug + "/" + location.hash); return; }\n'
        "      }\n"
        "    })();\n"
        "    // <!-- /ov:legacy -->"
    )


# ---------------------------------------------------------------- apply to one page
def sub1(pattern: str, repl: str, text: str, what: str, path: Path) -> str:
    out, n = re.subn(pattern, lambda _m: repl, text, count=1, flags=re.S)
    if n != 1:
        raise SystemExit(f"{path.relative_to(ROOT)}: cannot find {what}")
    return out


def current_of(path: Path) -> tuple[bool, str | None]:
    """(is an overview page, topic slug or None for the start page)."""
    for slug, p in PAGES.items():
        if p == path:
            return True, slug
    return False, None


def apply_page(path: Path) -> str:
    text = path.read_text(encoding="utf-8")
    is_ov, slug = current_of(path)
    if 'class="ovm-groups"' in text:
        text = sub1(
            r'<div class="ovm-groups">.*?</div>',
            dropdown(slug, is_ov),
            text,
            "the overview dropdown",
            path,
        )
        item = (
            '<div class="nav-item has-submenu ov-item'
            + (" has-current" if is_ov else "")
            + '">'
        )
        text = sub1(
            r'<div class="nav-item has-submenu ov-item(?: has-current)?">',
            item,
            text,
            "the overview nav item",
            path,
        )
        feat = (
            f'<a class="nav-feature" href="{OVERVIEW_URL}"'
            + (' aria-current="page"' if is_ov and slug is None else "")
            + ">"
        )
        text = sub1(
            r'<a class="nav-feature" href="/foundgine-overview"(?: aria-current="page")?>',
            feat,
            text,
            "the overview link",
            path,
        )
        text = sub1(
            r'<a class="ovm-all" href="/foundgine-overview">[^<]*</a>',
            f'<a class="ovm-all" href="{OVERVIEW_URL}">Open the technical overview \u2192</a>',
            text,
            "the dropdown heading link",
            path,
        )
    if is_ov:
        text = sub1(
            r'<div class="ov-bar">.*?</div>', bar(slug), text, "the mobile bar", path
        )
        text = sub1(
            r'<aside class="ov-side".*?</aside>',
            sidebar(slug),
            text,
            "the sidebar",
            path,
        )
        if slug is None:
            text = sub1(
                r'<nav class="ov-parts".*?</nav>',
                cards(),
                text,
                "the topic cards",
                path,
            )
            text = sub1(
                r"// <!-- ov:legacy -->.*?// <!-- /ov:legacy -->",
                legacy_table(),
                text,
                "the legacy anchor table",
                path,
            )
        else:
            block = pager(slug)
            if "<!-- ov:pager -->" in text:
                text = sub1(
                    r"<!-- ov:pager -->.*?<!-- /ov:pager -->",
                    block,
                    text,
                    "the pager",
                    path,
                )
            else:
                text = text.replace("</main>", block + "\n    </main>", 1)
    return text


# ---------------------------------------------------------------- checks
def check_links() -> list[str]:
    problems: list[str] = []
    for slug, secs in SECTIONS.items():
        missing = [i for i in secs if i not in LABELS]
        if missing:
            problems.append(
                f"{PAGES[slug].relative_to(ROOT)}: sections without a label in overview-topics.json: {missing}"
            )
    placed = {i for secs in SECTIONS.values() for i in secs}
    for i in LABELS:
        if i not in placed:
            problems.append(
                f"overview-topics.json: label for '{i}' but no such section on any overview page"
            )
    owner: dict[str, str | None] = {}
    ids_by_page: dict[str | None, set[str]] = {}
    for slug, path in PAGES.items():
        ids_by_page[slug] = page_ids(path.read_text(encoding="utf-8"))
        for sec in SECTIONS[slug]:
            owner[sec] = slug
    by_url = {OVERVIEW_URL: None, **{topic_url(t["slug"]): t["slug"] for t in TOPICS}}
    for page in sorted(SITE.rglob("*.html")):
        text = page.read_text(encoding="utf-8")
        rel = page.relative_to(SITE).as_posix()
        here = current_of(page)[1] if current_of(page)[0] else "-"
        for href in re.findall(r'href="([^"]*#[^"]*)"', text):
            base, _, frag = href.partition("#")
            base = re.sub(r"^https://foundgine\.io", "", base)
            if base == "":
                if here == "-" or not frag:
                    continue
                if frag not in ids_by_page[here]:
                    problems.append(f"{rel}: #{frag} is not on this page")
                continue
            if base in by_url:
                target = by_url[base]
            elif base.rstrip("/") + "/" in by_url:
                target = by_url[base.rstrip("/") + "/"]
            else:
                continue
            if frag not in ids_by_page[target]:
                hint = ""
                if frag in owner and owner[frag] != target:
                    hint = f" (it moved: {url_of(owner[frag])}#{frag})"
                problems.append(f"{rel}: {href} has no such id{hint}")
    return problems


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()
    for t in TOPICS:
        if not topic_path(t["slug"]).exists():
            raise SystemExit(f"missing page for topic {t['slug']}")
    stale = []
    for page in sorted(SITE.rglob("*.html")):
        old = page.read_text(encoding="utf-8")
        new = apply_page(page)
        if new != old:
            stale.append(page.relative_to(SITE).as_posix())
            if not args.check:
                page.write_text(new, encoding="utf-8", newline="\n")
    problems = [] if not args.check else check_links()
    if not args.check:
        problems = check_links()
    if args.check and stale:
        print("out of date (run tools/build-overview-nav.py):")
        for s in stale:
            print("  " + s)
    if problems:
        print(f"{len(problems)} problem(s):")
        for p in problems[:60]:
            print("  " + p)
    if not args.check:
        print(
            f"rewrote {len(stale)} page(s); {sum(len(v) for v in SECTIONS.values())} sections on {len(PAGES)} overview pages"
        )
    return 1 if problems or (args.check and stale) else 0


if __name__ == "__main__":
    sys.exit(main())
