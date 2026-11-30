(function () {
  "use strict";
  var REPOMIX_SITE = "https://foundgine.io/repomix/";
  var REPOMIX_RAW = "https://raw.githubusercontent.com/Foundgine/Foundgine/main/docs-site/repomix/";
  var SAMPLE_BUNDLES = {
    dotnet: { file: "samples-csharp.xml", text: ".NET samples (SupplyChain, SupplyChain.Advanced, Comparison, Temporal, mapping benchmark, Providers Gateway.MinimalApi)" },
    java: { file: "samples-java.xml", text: "Java samples (foundgine-supply-chain, foundgine-supply-chain-advanced, foundgine-comparison, Providers gateway samples)" }
  };
  var SDK_BUNDLES = [
    { file: "sdk-python.xml", text: "Python client SDK" },
    { file: "sdk-typescript.xml", text: "TypeScript client SDK (@foundgine/typescript)" },
    { file: "sdk-webassembly.xml", text: "WebAssembly client SDK (@foundgine/wasm)" }
  ];
  function bundleLine(b) { return "- " + b.text + ": " + REPOMIX_SITE + b.file + " (raw: " + REPOMIX_RAW + b.file + ")"; }
  function repomixSection(stack) {
    var wantsDotnet = /\.NET/i.test(stack), wantsJava = /Java/i.test(stack), picked = [], note = "";
    if (wantsDotnet) picked.push(SAMPLE_BUNDLES.dotnet);
    if (wantsJava) picked.push(SAMPLE_BUNDLES.java);
    if (!picked.length) {
      picked.push(SAMPLE_BUNDLES.dotnet, SAMPLE_BUNDLES.java);
      note = "The server runtime is implemented for .NET and Java only. Choose one of them, state the choice and why, then use the matching bundle.\n";
    }
    return "## Reference code: packed Repomix bundles\n" +
      "Foundgine publishes single-file Repomix XML bundles of its working samples and client SDKs. Use them as read-only reference implementations. They are snapshots; the repository remains authoritative.\n\n" +
      "Sample bundle(s) for this application:\n" + picked.map(bundleLine).join("\n") + "\n" + note + "\n" +
      "Client SDK bundles, only if the application needs a client of that kind. The SDKs are thin clients of a running Foundgine server, not server runtimes:\n" + SDK_BUNDLES.map(bundleLine).join("\n") + "\n\n" +
      "Index: " + REPOMIX_SITE + "README.md. Current file counts and sizes: " + REPOMIX_SITE + "manifest.json.\n\n" +
      "How to use the bundles:\n" +
      "- Each sample bundle is about 1 MB (roughly 230k to 250k tokens), larger than most context windows. Do not load one whole. Read its `directory_structure` section first, then fetch only the files you need, such as the semantic model configuration, authorization, intent endpoint, mutations, persistence mapping and tests of the closest sample.\n" +
      "- Every file is wrapped in `<file path=\"...\">` with a repository-relative path. Use that path to find the same file in the repository.\n" +
      "- The bundles contain samples and SDKs only. They do not include the core, runtime, provider and extension libraries (for example Foundgine.Core in .NET or foundgine-core in Java) or the documentation. Take real API signatures from the repository source, the packages and https://foundgine.io/llms-full.md. Any repository file is available at https://raw.githubusercontent.com/Foundgine/Foundgine/main/<path>, and REPO-MAP.md lists every directory.\n" +
      "- If a bundle and the repository disagree, follow the repository.\n" +
      "- Learn the patterns from the samples (model configuration, claims-based authorization, intent handling, test layout). Do not copy their domain entities into this application.\n\n";
  }
  function init() {
    var root = document.getElementById("foundgine-spec-form");
    if (!root) return;
    root.innerHTML = `
      <style>
        #foundgine-spec-form{color:inherit}#foundgine-spec-form .fsf-card{border:1px solid var(--border,#d7dce2);border-radius:14px;padding:20px;margin:16px 0;background:var(--surface,#fff)}
        #foundgine-spec-form .fsf-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:14px}
        #foundgine-spec-form label{display:block;font-weight:600;margin:0 0 6px}
        #foundgine-spec-form input,#foundgine-spec-form select,#foundgine-spec-form textarea{box-sizing:border-box;width:100%;padding:10px 12px;border:1px solid var(--border,#cbd2d9);border-radius:8px;background:var(--background,#fff);color:inherit;font:inherit}
        #foundgine-spec-form textarea{min-height:92px;resize:vertical}#foundgine-spec-form .fsf-field{margin-bottom:14px}
        #foundgine-spec-form .fsf-actions{display:flex;gap:10px;flex-wrap:wrap;margin-top:14px}
        #foundgine-spec-form button{border:0;border-radius:8px;padding:11px 16px;font:inherit;font-weight:650;cursor:pointer;background:var(--accent,#2457a6);color:white}
        #foundgine-spec-form button.secondary{background:var(--surface-2,#e9edf2);color:inherit;border:1px solid var(--border,#cbd2d9)}
        #foundgine-spec-form .fsf-output{min-height:260px;font-family:ui-monospace,SFMono-Regular,Consolas,monospace;font-size:.9rem}
        #foundgine-spec-form .fsf-help{opacity:.78;font-size:.92rem}#foundgine-spec-form .fsf-status{min-height:1.5em;margin-top:8px;font-weight:600}
        @media(max-width:650px){#foundgine-spec-form .fsf-grid{grid-template-columns:1fr}}
      </style>
      <div class="fsf-card">
        <h2>Describe your application</h2>
        <p class="fsf-help">Fill in what you know. Generate a structured implementation brief you can give to an AI coding assistant together with the Foundgine repository. The brief also links the packed Repomix code bundles of the samples that match your stack. You can leave optional fields blank.</p>
        <form id="fsf-form">
          <div class="fsf-grid">
            <div class="fsf-field"><label for="fsf-name">Application name</label><input id="fsf-name" name="name" placeholder="e.g. Supply Chain ERP" required></div>
            <div class="fsf-field"><label for="fsf-stack">Technology stack</label><select id="fsf-stack" name="stack"><option>.NET 10</option><option>Java 27</option><option>Both .NET and Java</option><option>Other / decide for me</option></select></div>
            <div class="fsf-field"><label for="fsf-domain">Business domain</label><input id="fsf-domain" name="domain" placeholder="e.g. procurement, finance, CRM"></div>
            <div class="fsf-field"><label for="fsf-database">Database / persistence</label><input id="fsf-database" name="database" placeholder="e.g. PostgreSQL with EF Core"></div>
            <div class="fsf-field"><label for="fsf-entities">Main entities</label><textarea id="fsf-entities" name="entities" placeholder="Customer, Order, Product, Supplier..."></textarea></div>
            <div class="fsf-field"><label for="fsf-relationships">Relationships and important joins</label><textarea id="fsf-relationships" name="relationships" placeholder="Customer has many Orders; Order references Products..."></textarea></div>
            <div class="fsf-field"><label for="fsf-roles">Users, roles and access rules</label><textarea id="fsf-roles" name="roles" placeholder="Admin, sales manager, tenant-scoped customer..."></textarea></div>
            <div class="fsf-field"><label for="fsf-intents">Operations / business intents</label><textarea id="fsf-intents" name="intents" placeholder="Search orders, approve refunds, update shipment status..."></textarea></div>
            <div class="fsf-field"><label for="fsf-protocols">Protocols and interfaces</label><input id="fsf-protocols" name="protocols" placeholder="REST, GraphQL, MCP"></div>
            <div class="fsf-field"><label for="fsf-integrations">Integrations</label><input id="fsf-integrations" name="integrations" placeholder="Keycloak, Temporal, Redis, OpenTelemetry..."></div>
          </div>
          <div class="fsf-field"><label for="fsf-notes">Additional requirements</label><textarea id="fsf-notes" name="notes" placeholder="Performance, tenancy, audit, workflows, deployment, constraints..."></textarea></div>
          <div class="fsf-actions"><button type="submit">Generate implementation brief</button><button class="secondary" type="reset">Clear form</button></div>
        </form>
      </div>
      <div class="fsf-card" id="fsf-result-card" hidden>
        <h2>Your Foundgine implementation brief</h2>
        <p class="fsf-help">Review the generated brief, then copy it into your AI coding assistant. Include the Foundgine repository and ask it to implement and test the application. If the assistant cannot browse the web or clone the repository, download the bundle files listed in the brief and attach them.</p>
        <textarea class="fsf-output" id="fsf-output" aria-label="Generated implementation brief" spellcheck="false"></textarea>
        <div class="fsf-actions"><button type="button" id="fsf-copy">Copy brief</button><button type="button" class="secondary" id="fsf-download">Download .md</button></div>
        <div class="fsf-status" id="fsf-status" role="status" aria-live="polite"></div>
      </div>`;
    var form = root.querySelector("#fsf-form"), output = root.querySelector("#fsf-output"), result = root.querySelector("#fsf-result-card"), status = root.querySelector("#fsf-status");
    function value(name) { return (new FormData(form).get(name) || "").toString().trim() || "Not specified"; }
    form.addEventListener("submit", function (event) {
      event.preventDefault();
      if (!form.reportValidity()) return;
      var prompt = `# Foundgine application implementation brief\n\nBuild **${value("name")}** using Foundgine. Treat the repository's current source and documentation as authoritative; inspect the actual APIs before implementing. Do not invent APIs.\n\n## Application context\n- **Stack:** ${value("stack")}\n- **Business domain:** ${value("domain")}\n- **Persistence:** ${value("database")}\n\n## Domain model\n### Entities\n${value("entities")}\n\n### Relationships and joins\n${value("relationships")}\n\n## Identity and authorization\n${value("roles")}\n\n## Business intents and operations\n${value("intents")}\n\n## Protocols and interfaces\n${value("protocols")}\n\n## Integrations\n${value("integrations")}\n\n## Additional requirements\n${value("notes")}\n\n${repomixSection(value("stack"))}## Implementation expectations\n1. Start with a concise architecture and implementation plan based on the repository's real APIs. Name which sample files from the bundles you used as reference.\n2. Configure semantic entities, fields, aliases, dimensions, relationships and capabilities using Foundgine's fluent configuration where appropriate.\n3. Keep authentication and authorization decisions in the host application. Semantic discovery must never grant execution authority.\n4. Reuse the selected persistence technology; do not create a parallel data-access layer.\n5. Add only the requested protocol adapters and integrations.\n6. Implement validation, error handling, observability and audit evidence appropriate to the requirements.\n7. Add meaningful automated tests, including denied and cross-tenant operations where applicable.\n8. Build and run the tests; report exact commands, results, assumptions and any unsupported requirements.\n9. Prefer a simple direct API integration when a full semantic execution layer is not needed; explain the trade-offs.\n`;
      output.value = prompt; result.hidden = false; status.textContent = "Brief generated. Review it before copying or downloading."; result.scrollIntoView({ behavior: "smooth", block: "start" });
    });
    form.addEventListener("reset", function () { result.hidden = true; status.textContent = ""; });
    root.querySelector("#fsf-copy").addEventListener("click", function () {
      var text = output.value;
      if (navigator.clipboard && window.isSecureContext) navigator.clipboard.writeText(text).then(function(){status.textContent="Copied to clipboard.";}).catch(function(){output.select();status.textContent="Select and copy the brief manually.";});
      else { output.select(); try { document.execCommand("copy"); status.textContent="Copied to clipboard."; } catch (_) { status.textContent="Select and copy the brief manually."; } }
    });
    root.querySelector("#fsf-download").addEventListener("click", function () {
      var blob = new Blob([output.value], {type:"text/markdown;charset=utf-8"}), url = URL.createObjectURL(blob), a = document.createElement("a");
      a.href=url; a.download="foundgine-application-brief.md"; document.body.appendChild(a); a.click(); a.remove(); URL.revokeObjectURL(url); status.textContent="Markdown brief downloaded.";
    });
  }
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", init); else init();
})();
