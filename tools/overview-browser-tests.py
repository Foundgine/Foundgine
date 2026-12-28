#!/usr/bin/env python3
"""Browser checks for the technical overview (start page + nine topic pages).

    pip install playwright && playwright install chromium
    python tools/overview-browser-tests.py

Serves docs-site/ from a local thread (clean URLs like the host: /x -> x.html, /x/ -> x/index.html)
and drives Chromium. Expectations come from the pages and tools/overview-topics.json, so adding or
moving a section does not need a test edit. Exit status 1 if any check fails.
"""

from __future__ import annotations

import functools
import http.server
import json
import re
import sys
import threading
from pathlib import Path

from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parent.parent
SITE = ROOT / "docs-site"
MAN = json.loads((ROOT / "tools" / "overview-topics.json").read_text(encoding="utf-8"))
TOPICS = MAN["topics"]
LABELS = MAN["labels"]
OVERVIEW = MAN["overview"]["url"]


class Handler(http.server.SimpleHTTPRequestHandler):
    def translate_path(self, path):
        path = path.split("?")[0].split("#")[0]
        p = SITE / path.lstrip("/")
        if p.is_dir() and (p / "index.html").exists():
            return str(p / "index.html")
        if not p.exists() and p.with_suffix(".html").exists():
            return str(p.with_suffix(".html"))
        return str(p)

    def log_message(self, *a):
        pass


def serve():
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, f"http://127.0.0.1:{srv.server_address[1]}"


def sections_of(path: Path) -> list[str]:
    t = path.read_text(encoding="utf-8")
    main = t[t.index('<main id="content">') : t.index("</main>")]
    return re.findall(r'<section id="([^"]+)"', main)


# Ground truth from the files on disk.
PAGES = {"": sections_of(SITE / "foundgine-overview.html")}
for t in TOPICS:
    PAGES[t["slug"]] = sections_of(SITE / "topics" / t["slug"] / "index.html")
HOME = {sid: slug for slug, ids in PAGES.items() for sid in ids}
TOTAL = len(HOME)

results: list[tuple[bool, str, str]] = []


def ok(name, cond, info=""):
    results.append((bool(cond), name, str(info)))
    print(("PASS " if cond else "FAIL ") + name + (f"  [{info}]" if info != "" else ""))


def url_of(slug):
    return OVERVIEW if slug == "" else f"/topics/{slug}/"


def lands(page, path, frag, timeout=4000):
    """True once the page is at path#frag. Polls page.url, which survives a redirect replacing the document."""
    waited = 0
    while waited <= timeout:
        u = page.url
        if u.split("#")[0].endswith(path) and u.endswith("#" + frag):
            return True
        page.wait_for_timeout(100)
        waited += 100
    return False


def ensure_open(page, sid):
    btn = page.locator(f"#{sid} .ov-toggle").first
    if btn.count() and btn.get_attribute("aria-expanded") != "true":
        btn.click()


def run(base):
    with sync_playwright() as p:
        br = p.chromium.launch()
        ctx = br.new_context(viewport={"width": 1280, "height": 900})
        pg = ctx.new_page()
        errors = []
        pg.on("pageerror", lambda e: errors.append(str(e)))

        # ---- every page loads, has its sections, no script errors
        for slug in PAGES:
            r = pg.goto(base + url_of(slug))
            ids = pg.eval_on_selector_all(
                "main#content > section[id]", "e=>e.map(x=>x.id)"
            )
            ok(
                f"loads {url_of(slug)}",
                r.status == 200 and ids == PAGES[slug],
                f"{len(ids)} sections",
            )
        ok("no script errors on any page", not errors, errors[:2])

        # ---- the manifest, the pages and the sidebar agree
        ok(
            "every section has a label and every label a section",
            set(LABELS) == set(HOME),
            f"{TOTAL} sections",
        )
        pg.goto(base + OVERVIEW)
        ok(
            f"overview sidebar lists all {TOTAL} sections",
            pg.locator("#ov-side li a").count() == TOTAL,
            pg.locator("#ov-side li a").count(),
        )
        ph = pg.get_attribute(".ov-filter", "placeholder")
        ok("filter placeholder count matches", str(TOTAL) in ph, ph)

        # ---- legacy links: /foundgine-overview#<moved id> lands on the topic page
        moved = [(sid, slug) for sid, slug in HOME.items() if slug]
        bad = []
        for sid, slug in moved:
            pg.goto("about:blank")
            pg.goto(base + OVERVIEW + "#" + sid)
            if not lands(pg, f"/topics/{slug}/", sid):
                bad.append(sid)
        ok("legacy overview#id links redirect to the topic page", not bad, bad[:3])
        kept = PAGES[""][0]
        pg.goto("about:blank")
        pg.goto(base + OVERVIEW + "#" + kept)
        ok(
            "intro section hash stays on the overview",
            pg.evaluate("location.pathname") == OVERVIEW,
        )
        pg.goto(base + OVERVIEW)
        ok(
            "overview with no hash stays put",
            pg.evaluate("location.pathname") == OVERVIEW,
        )

        # ---- collapsed sections: hash opens them, expand/collapse all, tabs, tree filter
        slug = "modeling-queries"
        target = next(
            i
            for i in PAGES[slug]
            if pg.goto(base + f"/topics/{slug}/#{i}")
            or True
            and pg.locator(f"#{i} .ov-toggle").count()
            and pg.locator(f"#{i} .ov-toggle").first.get_attribute("aria-expanded")
            == "true"
        )
        ok("topic page: hash opens its collapsed section", bool(target), target)
        pg.goto(base + f"/topics/{slug}/")
        pg.get_by_role("button", name="Expand all").first.click()
        opened = pg.locator("main .ov-toggle[aria-expanded=true]").count()
        pg.get_by_role("button", name="Collapse all").first.click()
        closed = pg.locator("main .ov-toggle[aria-expanded=true]").count()
        ok(
            "expand all / collapse all",
            opened > 0 and closed == 0,
            f"{opened} -> {closed}",
        )
        ok(
            "copyCode is a global function",
            pg.evaluate("typeof window.copyCode") == "function",
        )

        tabs_page = None
        for sl in PAGES:
            pg.goto(base + url_of(sl))
            if pg.locator(".tab-bar").count():
                tabs_page = sl
                break
        ok("a page with tabs exists", tabs_page is not None, tabs_page)
        if tabs_page is not None:
            sec = pg.locator(".tab-bar").first.evaluate("e=>e.closest('section').id")
            ensure_open(pg, sec)
            btns = pg.locator(f"#{sec} .tab-btn")
            btns.nth(1).click()
            panel = btns.nth(1).get_attribute("data-tab")
            ok(
                "tabs switch panels",
                "active" in (btns.nth(1).get_attribute("class") or "")
                and "active" not in (btns.nth(0).get_attribute("class") or "")
                and pg.locator(f"#{sec} .tab-panel.active").count() >= 1,
                panel,
            )
        pg.goto(base + "/topics/reference/")
        ok("repo tree section present", pg.locator("#repo-tree").count() == 1)
        ensure_open(pg, "repo-tree")
        shown = "[...document.querySelectorAll('#repoTreeContainer .class-item')].filter(e=>e.style.display!=='none').length"
        before = pg.evaluate(shown)
        pg.fill("#treeFilterInput", "ExecutionIR")
        after = pg.evaluate(shown)
        ok(
            "repo tree filter narrows results",
            0 < after < before,
            f"{after} of {before}",
        )
        pg.fill("#treeFilterInput", "")
        ok(
            "clearing the repo tree filter restores every row",
            pg.evaluate(shown) == before,
        )

        # ---- sidebar filter, data-driven from the labels
        pg.goto(base + OVERVIEW)
        for term in ("internals", "matrix", "temporal", "kms"):
            want = [i for i, l in LABELS.items() if term in l.lower()]
            if not want:
                continue
            pg.fill(".ov-filter", term)
            vis = pg.locator("#ov-side li:not([hidden])").count()
            ok(
                f'sidebar filter "{term}" shows exactly the matching labels',
                vis == len(want),
                f"{vis} shown, {len(want)} expected",
            )
        # a term common to labels in several topics must reach into several groups
        words = {}
        for sid, lab in LABELS.items():
            for w in set(re.findall(r"[a-z]{5,}", lab.lower())):
                words.setdefault(w, set()).add(HOME[sid] or "start")
        broad = max(words, key=lambda w: len(words[w]))
        pg.fill(".ov-filter", broad)
        hit = pg.locator("#ov-side details:not([hidden])").count()
        ok(
            f'filter "{broad}" spans every topic group that has a match',
            hit == len(words[broad]) and hit >= 2,
            f"{hit} groups, {len(words[broad])} expected",
        )
        pg.fill(".ov-filter", "zzzz-no-such-topic")
        ok(
            "filter shows empty message when nothing matches",
            pg.locator(".ov-empty").is_visible(),
        )
        pg.fill(".ov-filter", "")
        ok(
            "clearing the filter restores all links",
            pg.locator("#ov-side li:not([hidden])").count() == TOTAL,
        )

        # ---- sidebar navigation and scroll-spy on a topic page
        pg.goto(base + OVERVIEW)
        far = PAGES["security-identity"][-1]
        pg.locator(f'#ov-side a[href$="#{far}"]').first.evaluate(
            "e=>e.closest('details').open=true"
        )
        pg.locator(f'#ov-side a[href$="#{far}"]').first.click()
        ok(
            "sidebar link navigates to the topic page and section",
            lands(pg, "/topics/security-identity/", far),
            far,
        )
        top = None
        for _ in range(20):
            pg.wait_for_timeout(100)
            top = pg.evaluate(
                f"document.getElementById('{far}').getBoundingClientRect().top"
            )
            if -50 < top < 900:
                break
        ok("target section in view", -50 < top < 900, round(top))
        ok(
            "target section opened",
            pg.locator(f"#{far} .ov-toggle").count() == 0
            or pg.locator(f"#{far} .ov-toggle").first.get_attribute("aria-expanded")
            == "true",
        )
        pg.wait_for_timeout(300)
        act = pg.locator("#ov-side a.is-active").first
        ok(
            "sidebar highlights current section",
            act.count() and LABELS[far] in act.inner_text(),
            act.inner_text(),
        )
        openg = pg.locator("#ov-side details[open]").count()
        ok(
            "current topic group is open",
            pg.locator("#ov-side a.is-active").first.evaluate(
                "e=>e.closest('details').open"
            ),
            openg,
        )

        # ---- header dropdown: a group per topic, counts match the pages
        pg.goto(base + OVERVIEW)
        tabs = pg.locator(".ovm-tab")
        ok(
            f"dropdown has {len(TOPICS) + 1} groups",
            tabs.count() == len(TOPICS) + 1,
            tabs.count(),
        )
        counts = [
            int(t)
            for t in pg.eval_on_selector_all(
                ".ovm-tab span", "e=>e.map(x=>x.textContent)"
            )
        ]
        want = [len(PAGES[""])] + [len(PAGES[t["slug"]]) for t in TOPICS]
        ok("dropdown counts match page contents", counts == want, counts)
        total_links = pg.locator(".ovm-list a").count()
        ok(
            "dropdown carries a link for every section (plus one per topic page)",
            total_links >= TOTAL,
            total_links,
        )
        dead = pg.eval_on_selector_all(
            ".ovm-list a", "e=>e.map(a=>a.getAttribute('href'))"
        )
        stale = [
            h
            for h in dead
            if h.startswith(OVERVIEW + "#") and HOME.get(h.split("#")[1], "") != ""
        ]
        ok(
            "no dropdown link points at a moved section on the overview",
            not stale,
            stale[:3],
        )
        pg.goto(base + "/security/")
        ok(
            "non-overview page dropdown carries the same links",
            pg.locator(".ovm-list a").count() == total_links,
            pg.locator(".ovm-list a").count(),
        )
        pg.goto(base + "/topics/reference/")
        ok(
            "overview nav item marked current on a topic page",
            pg.locator(".ov-item.has-current").count() == 1,
        )

        # ---- previous / next pager
        order = [t["slug"] for t in TOPICS]
        for i, s in enumerate(order):
            pg.goto(base + f"/topics/{s}/")
            prev = (
                pg.locator(".ov-pager a[rel=prev]").get_attribute("href")
                if pg.locator(".ov-pager a[rel=prev]").count()
                else None
            )
            nxt = (
                pg.locator(".ov-pager a[rel=next]").get_attribute("href")
                if pg.locator(".ov-pager a[rel=next]").count()
                else None
            )
            want_prev = f"/topics/{order[i - 1]}/" if i else OVERVIEW
            want_next = f"/topics/{order[i + 1]}/" if i < len(order) - 1 else None
            if prev != want_prev or nxt != want_next:
                ok(f"pager neighbours for {s}", False, f"{prev} {nxt}")
                break
        else:
            ok("pager links to neighbours on all topic pages", True)

        pg.goto(base + "/topics/reference/")
        ok(
            "mobile-bar Top link target exists",
            pg.evaluate(
                "(()=>{var a=document.querySelector('.ov-bar a');return !!document.getElementById(a.hash.slice(1))})()"
            ),
        )

        # ---- mobile
        m = br.new_context(
            viewport={"width": 390, "height": 844}, is_mobile=True, has_touch=True
        )
        mp = m.new_page()
        for path in (
            OVERVIEW,
            "/topics/security-identity/",
            "/topics/reference/",
            "/topics/operations-scale/",
        ):
            mp.goto(base + path)
            w = mp.evaluate("document.documentElement.scrollWidth")
            ok(f"mobile no sideways scroll {path}", w <= 391, f"scrollWidth={w}")
        mp.goto(base + "/topics/security-identity/")
        title = next(t["title"] for t in TOPICS if t["slug"] == "security-identity")
        ok(
            "mobile bar shows a current section name",
            mp.locator(".ov-where").inner_text().strip() != "",
            mp.locator(".ov-where").inner_text(),
        )
        mp.locator(".ov-open").click()
        ok("mobile drawer opens", mp.locator("#ov-side.is-open").count() == 1)
        mp.keyboard.press("Escape")
        ok("Escape closes the drawer", mp.locator("#ov-side.is-open").count() == 0)
        mp.locator(".ov-open").click()
        other = PAGES["reference"][0]
        mp.locator(f'#ov-side a[href$="#{other}"]').first.evaluate(
            "e=>e.closest('details').open=true"
        )
        mp.locator(f'#ov-side a[href$="#{other}"]').first.click()
        ok(
            "mobile drawer link navigates across topics",
            lands(mp, "/topics/reference/", other),
            other,
        )
        br.close()


if __name__ == "__main__":
    srv, base = serve()
    try:
        run(base)
    finally:
        srv.shutdown()
    bad = [r for r in results if not r[0]]
    print(f"\n{len(results) - len(bad)}/{len(results)} checks passed")
    for _, name, info in bad:
        print("FAILED:", name, info)
    sys.exit(1 if bad else 0)
