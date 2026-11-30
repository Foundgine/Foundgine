#!/usr/bin/env python3
"""Tell IndexNow search engines (Bing and others; not Google) about the sitemap URLs.

Run after a deploy: python tools/submit-indexnow.py
The key is public by design; it must match docs-site/<key>.txt.
"""
import json, re, urllib.request
from pathlib import Path

KEY = "7c1f4e9a2b8d4c6f9a3e5d1b0f8a2c64"
HOST = "foundgine.io"
sitemap = (Path(__file__).resolve().parent.parent / "docs-site/sitemap.xml").read_text(encoding="utf-8")
payload = {"host": HOST, "key": KEY, "keyLocation": f"https://{HOST}/{KEY}.txt",
           "urlList": re.findall(r"<loc>([^<]+)</loc>", sitemap)}
request = urllib.request.Request("https://api.indexnow.org/indexnow", json.dumps(payload).encode(),
                                 {"Content-Type": "application/json; charset=utf-8"})
with urllib.request.urlopen(request, timeout=30) as response:
    print(response.status, f"submitted {len(payload['urlList'])} URLs")
