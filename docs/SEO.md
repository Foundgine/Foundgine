# Search visibility for foundgine.io

On-page work lives in `docs-site/`. It makes the site easy to crawl and understand, but it cannot by
itself make a new domain rank. The steps below need account access and cannot be done from the repository.

## Do after the next deploy (in this order)

1. **Google Search Console** (https://search.google.com/search-console): add a *Domain* property for
   `foundgine.io` and verify it with the DNS TXT record in Cloudflare. Submit
   `https://foundgine.io/sitemap.xml`. Use *URL inspection* > *Request indexing* for `/`,
   `/what-is-foundgine`, `/ai-agents/`, `/security/` and `/getting-started/`. The inspection result also
   says why a page is not indexed.
2. **Bing Webmaster Tools** (https://www.bing.com/webmasters): import from Search Console, or add the
   site and submit the sitemap. Then run `python tools/submit-indexnow.py`.
3. **Cloudflare**: check that the bot settings (AI bot blocking, Bot Fight Mode, managed `robots.txt`,
   WAF rules) are not blocking or rewriting what crawlers get. Open `https://foundgine.io/robots.txt`
   and confirm it matches `docs-site/robots.txt`. Check that `http://` and `www.` redirect to
   `https://foundgine.io/`.
4. **GitHub**: in the repository *About* box set Website to `https://foundgine.io/`, add a description
   and topics (`ai-agents`, `mcp`, `model-context-protocol`, `authorization`, `semantic-layer`,
   `graphql`, `dotnet`, `java`). Set the same website on the organization profile. If GitHub Pages
   still serves a copy of the site, consider turning it off.
5. **Publish a release** so NuGet, npm, PyPI and Maven Central pages pick up the new website link.

## Earn links (this is usually what moves a new domain)

- Update your own existing posts so they link to `https://foundgine.io/`. Searching turned up a DEV
  Community article, and issues or discussions on Spring AI, Microsoft Agent Framework, the MCP Java SDK,
  Semantic Kernel and Temporal. Some older ones point to `github.com/CristianBarragan` or
  `cristianbarragan.github.io`. Edit only where it is on topic; do not post new promotional issues.
- Apply to curated lists that accept this kind of project (for example awesome-dotnet, awesome-java and
  MCP lists). Follow each list's rules.
- Write tutorials that answer one search question each, with working code, and link to the matching page.
  Ideas: "Authorize MCP tool calls in ASP.NET Core", "Multi-tenant row-level security for AI agents with
  EF Core", "Secure Spring Boot MCP server with JPA". Publish on your site first, then cross-post with a
  canonical link back.
- Share a real release or result on Show HN, r/dotnet or r/java, following each community's rules.

## Next on-site improvements

- Split the technical overview into one page per part. Separate pages can each rank for their own topic;
  one very long page mostly competes for one.
- Add each tutorial above as its own page, with a title that matches the question.
- Self-host fonts and measure Core Web Vitals with PageSpeed Insights.

## Keeping it healthy

- After adding or editing pages: `python tools/build-sitemap.py --touch <paths relative to docs-site>`.
- Give every page a unique title, description and canonical URL (no `.html`, matching what the server serves).
- Watch Search Console's *Pages* and *Performance* reports. Check weekly for the first two months.
  Indexing a new site can take days to weeks, and ranking for broad terms takes longer. Nothing
  guarantees a top position.
